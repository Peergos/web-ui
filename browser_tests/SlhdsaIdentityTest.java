import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.corenode.UserPublicKeyLink;
import peergos.shared.crypto.SigningKeyPair;
import peergos.shared.crypto.asymmetric.PublicSigningKey;
import peergos.shared.crypto.hash.PublicKeyHash;
import peergos.shared.user.UserContext;
import peergos.shared.user.fs.*;
import peergos.shared.util.*;

import java.net.URI;
import java.nio.file.*;
import java.util.*;

/** SLH-DSA identities in the browser: a sign up makes one, and a sign in replaces an Ed25519 identity with one, along
 *  with moving its writers to hybrid Ed25519 + ML-DSA keys, as a release turning both on would. SLH-DSA
 *  signing is slow, so it runs in a worker, and the page must keep responding meanwhile: the longest the page's
 *  thread is held is measured, with an Ed25519 sign up for comparison.
 *
 *  Usage: java -cp ../server/Peergos.jar SlhdsaIdentityTest.java [engine] [url]
 */
public class SlhdsaIdentityTest {
    static final String PASSWORD = "slhdsa-test-password";
    // a page held this long misses clicks and keys, rather than only drawing late. Signing on the page holds it for
    // about 600ms or more, and a busy macOS runner alone for up to 300ms
    static final long MAX_STALL_MILLIS = 400;

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Server own = given == null ? Server.start(Paths.get("..", "server").toAbsolutePath().normalize()) : null;
        String url = own != null ? own.url() : given;
        Crypto crypto = Builder.initCrypto();
        NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
        String suffix = Long.toString(System.currentTimeMillis() % 100_000_000, 36);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-slhdsa-"), headless)) {
            d.setWindowRect(1280, 900);

            String ed = "ed" + suffix;
            Stalls edSignup = signUp(d, url, ed, false);
            expectIdentity(network, ed, PublicSigningKey.Type.Ed25519, 1);
            System.out.println("  ok   an Ed25519 sign up, for comparison: " + edSignup);

            String slh = "slh" + suffix;
            Stalls slhSignup = signUp(d, url, slh, true);
            expectIdentity(network, slh, PublicSigningKey.Type.SlhdsaSha2_128f, 1);
            System.out.println("  ok   a sign up makes an SLH-DSA identity: " + slhSignup);
            slhSignup.assertResponsive("the SLH-DSA sign up");
            Page.gotoDrive(d);
            System.out.println("  ok   its drive opens");
            Page.logout(d);
            Stalls slhLogin = signIn(d, url, slh, true);
            expectIdentity(network, slh, PublicSigningKey.Type.SlhdsaSha2_128f, 1);
            slhLogin.assertResponsive("signing in with an SLH-DSA identity");
            System.out.println("  ok   it signs in again: " + slhLogin);
            Page.logout(d);

            String old = "old" + suffix;
            byte[] data = new byte[5000];
            new Random(7).nextBytes(data);
            PublicKeyHash before;
            // made by an older client, so without SLH-DSA identities and hybrid writers, which are on by default. They
            // are set for the whole jvm, so are put back at once for the tests running alongside
            boolean slhdsaIdentities = SigningKeyPair.SLHDSA_IDENTITIES, hybridWriters = SigningKeyPair.HYBRID_WRITERS;
            SigningKeyPair.SLHDSA_IDENTITIES = false;
            SigningKeyPair.HYBRID_WRITERS = false;
            try {
                UserContext made = UserContext.signUp(old, PASSWORD, "", network.clear(), crypto).join();
                made.getByPath(PathUtil.get(old)).join().get()
                        .uploadOrReplaceFile("a.bin", AsyncReader.build(data), data.length, made.network, crypto, () -> false, x -> {}).join();
                before = expectIdentity(network, old, PublicSigningKey.Type.Ed25519, 1);
                expectHomeWriter(old, crypto, network, PublicSigningKey.Type.Ed25519);
            } finally {
                SigningKeyPair.SLHDSA_IDENTITIES = slhdsaIdentities;
                SigningKeyPair.HYBRID_WRITERS = hybridWriters;
            }
            Stalls migration = signIn(d, url, old, true, true);
            PublicKeyHash after = expectIdentity(network, old, PublicSigningKey.Type.SlhdsaSha2_128f, 2);
            if (after.equals(before))
                throw new AssertionError("FAIL the migrated identity should be a new key");
            UserContext moved = expectHomeWriter(old, crypto, network, PublicSigningKey.Type.HybridEd25519MLDSA);
            FileWrapper file = moved.getByPath(PathUtil.get(old, "a.bin")).join().get();
            byte[] read = Serialize.readFully(file.getInputStream(moved.network, crypto, x -> {}).join(), data.length).join();
            if (! Arrays.equals(data, read))
                throw new AssertionError("FAIL the file made before the upgrade should read back after it");
            migration.assertResponsive("the sign in that replaced the identity and moved to hybrid writers");
            System.out.println("  ok   signing in replaces an Ed25519 identity with an SLH-DSA one, and moves its writers to hybrid keys: " + migration);
            Page.gotoDrive(d);
            System.out.println("  ok   its drive opens");
            Page.logout(d);

            Stalls migrated = signIn(d, url, old, true, true);
            expectIdentity(network, old, PublicSigningKey.Type.SlhdsaSha2_128f, 2);
            Page.gotoDrive(d);
            System.out.println("  ok   the migrated account signs in again, without another rotation: " + migrated);
            UserContext api = UserContext.signIn(old, PASSWORD, mfa -> null, network.clear(), crypto).join();
            if (! api.signer.publicKeyHash.equals(after))
                throw new AssertionError("FAIL the java client should sign in with the new identity");
            System.out.println("  ok   and the java client signs in with its new identity");

            // kept signed in here, with the identity it has then, which another device then replaces
            Page.logout(d);
            open(d, url, false);
            d.script("document.querySelector('input[name=stayLoggedIn]').click(); return 1;");
            Page.login(d, ed, PASSWORD);
            UserContext.signIn(ed, PASSWORD, mfa -> null, network.clear(), crypto).join();
            expectIdentity(network, ed, PublicSigningKey.Type.SlhdsaSha2_128f, 2);
            d.navigate(url + "/");
            d.waitForScript("being asked to sign in again", "[...document.querySelectorAll('.Vue-Toastification__toast')]"
                    + ".some(t => t.textContent.includes('please sign in again'))", 60_000);
            d.script("window.__saved = null; getRootKeyEntryFromCacheProm()"
                    + ".thenApply(k => window.__saved = k == null ? 'gone' : 'kept'); return 1;");
            d.waitForScript("the saved keys to be forgotten", "window.__saved === 'gone'", 30_000);
            System.out.println("  ok   kept signed in from before its identity was replaced, it asks to sign in again and forgets the saved keys");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** The newest identity the pki names for username, checked to be of the given type, as link `links` of its chain */
    static PublicKeyHash expectIdentity(NetworkAccess network, String username, PublicSigningKey.Type type, int links) {
        List<UserPublicKeyLink> chain = network.coreNode.getChain(username).join();
        if (chain.size() != links)
            throw new AssertionError("FAIL " + username + "'s chain should have " + links + " links: " + chain.size());
        PublicKeyHash owner = chain.get(chain.size() - 1).owner;
        PublicSigningKey.Type actual = network.dhtClient.getSigningKey(owner, owner).join().get().type();
        if (actual != type)
            throw new AssertionError("FAIL " + username + "'s identity should be " + type + ": " + actual);
        return owner;
    }

    /** The account's home writer, checked to be of the given type, signed in through the java client */
    static UserContext expectHomeWriter(String username, Crypto crypto, NetworkAccess network, PublicSigningKey.Type type) {
        UserContext user = UserContext.signIn(username, PASSWORD, mfa -> null, network.clear(), crypto).join();
        FileWrapper home = user.getUserRoot().join();
        PublicSigningKey.Type actual = network.dhtClient.getSigningKey(home.owner(), home.writer()).join().get().type();
        if (actual != type)
            throw new AssertionError("FAIL " + username + "'s home writer should be " + type + ": " + actual);
        return user;
    }

    static void open(WebDriver d, String url, boolean slhdsa) {
        open(d, url, slhdsa, false);
    }

    /** Opens the page fresh, which sets SLH-DSA identities and hybrid writers to the given choices, as a release would */
    static void open(WebDriver d, String url, boolean slhdsa, boolean hybrid) {
        d.navigate(url + "/");
        // its form comes once it is known that no sign-in is kept, and the card shows only then
        d.waitForScript("the sign-in form", "!!document.querySelector('[role=tabpanel] input[name=username]')", 60_000);
        d.waitForScript("peergos to load", "!!(window.peergos && peergos.shared.crypto.SigningKeyPair)", 60_000);
        d.script("peergos.shared.crypto.SigningKeyPair.setSlhdsaIdentities(arguments[0]);"
                + "peergos.shared.crypto.SigningKeyPair.setHybridWriters(arguments[1]); return 1;", slhdsa, hybrid);
    }

    static Stalls signUp(WebDriver d, String url, String username, boolean slhdsa) {
        open(d, url, slhdsa);
        d.script("document.querySelectorAll('.tabs__header button')[2].click(); return 1;");
        d.waitForScript("the sign up form", "!!document.querySelector('[role=tabpanel] button.signup')"
                + " && document.querySelectorAll('[role=tabpanel] input[type=password]').length === 2", 30_000);
        d.script(
                "const set = (el, v) => {" +
                "  const s = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;" +
                "  s.call(el, v); el.dispatchEvent(new Event('input', {bubbles: true}));" +
                "};" +
                "const p = document.querySelector('[role=tabpanel]');" +
                "set(p.querySelector('input[name=username]'), arguments[0]);" +
                "p.querySelectorAll('input[type=password]').forEach(i => set(i, arguments[1]));" +
                "p.querySelectorAll('.pg-check input[type=checkbox]').forEach(b => { if (! b.checked) b.click(); });" +
                "return 1;", username, PASSWORD);
        Stalls.start(d);
        d.script("document.querySelector('[role=tabpanel] button.signup').click(); return 1;");
        d.waitForScript("the password saved prompt", "!!document.querySelector('.app-signup .pg-dialog--prompt')", 30_000);
        d.script("document.querySelector('.app-signup .pg-dialog--prompt .pg-btn--primary').click(); return 1;");
        awaitSignedIn(d, "sign up");
        return Stalls.stop(d);
    }

    static Stalls signIn(WebDriver d, String url, String username, boolean slhdsa) {
        return signIn(d, url, username, slhdsa, false);
    }

    static Stalls signIn(WebDriver d, String url, String username, boolean slhdsa, boolean hybrid) {
        open(d, url, slhdsa, hybrid);
        Stalls.start(d);
        Page.login(d, username, PASSWORD);
        return Stalls.stop(d);
    }

    static void awaitSignedIn(WebDriver d, String what) {
        try {
            d.waitForScript(what + " to complete", "/upgrade/i.test(document.body.innerText)", 300_000);
        } catch (RuntimeException e) {
            System.out.println("  " + what + " never completed, the page showing: " + d.scriptQuiet(
                    "return JSON.stringify([...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.textContent.trim()))"));
            throw e;
        }
    }

    /** How long the page's thread was held at a time: the gaps between timer ticks asked for every 5ms */
    record Stalls(long millis, long longest, List<Long> over100) {
        static void start(WebDriver d) {
            d.script("const s = window.__stalls = {longest: 0, over: [], start: performance.now(), last: performance.now(), on: true};"
                    + "const tick = () => { if (! s.on) return; const now = performance.now(), gap = now - s.last;"
                    + "  if (gap > s.longest) s.longest = gap; if (gap > 100) s.over.push(Math.round(gap)); s.last = now; setTimeout(tick, 5); };"
                    + "setTimeout(tick, 5); return 1;");
        }

        @SuppressWarnings("unchecked")
        static Stalls stop(WebDriver d) {
            Map<String, Object> r = (Map<String, Object>) d.script("const s = window.__stalls; s.on = false;"
                    + " return {millis: Math.round(performance.now() - s.start), longest: Math.round(s.longest), over: s.over};");
            List<Long> over = new ArrayList<>();
            for (Object o : (List<Object>) r.get("over"))
                over.add(((Number) o).longValue());
            return new Stalls(((Number) r.get("millis")).longValue(), ((Number) r.get("longest")).longValue(), over);
        }

        void assertResponsive(String what) {
            if (longest > MAX_STALL_MILLIS)
                throw new AssertionError("FAIL " + what + " held the page for " + longest + "ms at once, over "
                        + MAX_STALL_MILLIS + "ms: " + this);
        }

        @Override
        public String toString() {
            return millis + "ms, the page held at most " + longest + "ms at once"
                    + (over100.isEmpty() ? "" : ", over 100ms " + over100.size() + " times: " + over100);
        }
    }
}
