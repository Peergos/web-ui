import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.user.UserContext;

import java.net.URI;
import java.nio.file.*;
import java.util.*;

/** A sign-in kept on one device ends when the password is changed on another: the app asks to sign in again and
 *  forgets the saved keys. One saved before the salt was kept with it opens as before, and takes the salt then.
 *  While one opens the page says so, with no form on it at any moment: a password manager would act on it. When it
 *  can't open, the form is back.
 *
 *  Usage: java -cp ../server/Peergos.jar PasswordChangeSignOutTest.java [engine] [peergos url]
 */
public class PasswordChangeSignOutTest {

    static final String PASSWORD = "testpassword";
    // to be seen: the card stays in the page while a kept sign-in opens
    static final String FORM = "document.querySelector('.app-tabs input[name=username]')?.getClientRects().length > 0";

    public static void main(String[] args) throws Exception {
        run(args);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Server own = given == null ? Server.start(Paths.get("..", "server").toAbsolutePath().normalize()) : null;
        Proxy proxy = new Proxy(0, URI.create(own != null ? own.url() : given));
        proxy.start();
        String url = "http://localhost:" + proxy.port();
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-password-sign-out-"), headless)) {
            String me = "petra" + (System.currentTimeMillis() % 100000);
            Crypto crypto = Builder.initCrypto();
            NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
            UserContext.signUp(me, PASSWORD, "", network.clear(), crypto).join();
            d.setWindowRect(1280, 900);

            // as in firefox on a slow disk: the page's test of the browser's database answers only after the sign-in
            openForm(d, url);
            d.waitForScript("the page's account cache", "!!accountStoreCache", 60_000);
            d.script("const real = isIndexedDBAvailable; window.__answer = peergos.shared.util.Futures.incomplete();"
                    + " window.isIndexedDBAvailable = () => window.__answer; accountStoreCache.isCachingEnabled = false;"
                    + " accountStoreCache.init(); window.isIndexedDBAvailable = real; return 1;");
            keep(d, me, PASSWORD);
            // read back, which waits for what the sign-in saves now
            d.script("window.__answer.complete(true); window.__read = false;"
                    + " directGetEntryDataFromCacheProm(arguments[0]).thenApply(x => window.__read = true); return 1;", me);
            d.waitForScript("the account's data to be read back", "window.__read", 30_000);
            expectSignedIn(d, url);
            System.out.println("  ok   a kept sign-in opens again while the password is the same, also one done before the browser's database was ready");
            expectNoForm(d, url, proxy);
            System.out.println("  ok   it says it is signing in, and shows no form meanwhile");
            expectFormWhenItFails(d, url, proxy);
            System.out.println("  ok   when the server fails meanwhile the form is back, and the sign-in is kept for the next start");
            d.navigate(url + "/?signup=true");
            d.waitForScript("a link to sign up to show its form, though a sign-in is kept", "document.querySelector('.tabs__header li.active')?.textContent.trim() === 'Signup'"
                    + " && document.querySelector('.app-tabs input[type=password]')?.getClientRects().length > 0", 60_000);
            System.out.println("  ok   a link to sign up shows its form, though a sign-in is kept");

            String second = "a-second-test-password";
            changePassword(network, crypto, me, PASSWORD, second);
            expectEnded(d, url);
            System.out.println("  ok   after the password is changed on another device, it asks to sign in again and forgets the saved keys");

            keepSignIn(d, url, me, second);
            // saved as before salts were kept
            d.script("window.__saved = null; getRootKeyEntryFromCacheProm().thenApply(k => {"
                    + "  const v = encodeRootKey(k.username, k.rootKey);"
                    + "  (rootKeyCache ? setIDBKV('rootKey', v, rootKeyCache) : Promise.resolve(localStorage.setItem('logindata-rootKey', v)))"
                    + "    .then(() => window.__saved = 'without a salt');"
                    + "}); return 1;");
            d.waitForScript("the saved keys without a salt", "window.__saved === 'without a salt'", 30_000);
            String third = "a-third-test-password";
            changePassword(network, crypto, me, second, third);
            expectSignedIn(d, url);
            System.out.println("  ok   a sign-in kept without a salt, as before this change, opens as before");
            d.waitForScript("the account's salt to be taken", "(getRootKeyEntryFromCacheProm()"
                    + ".thenApply(k => window.__saved = k != null && !!k.salt), window.__saved === true)", 30_000);
            changePassword(network, crypto, me, third, "a-fourth-test-password");
            expectEnded(d, url);
            System.out.println("  ok   it takes the account's salt when it opens, so the next change ends it");
            System.out.println("PASS");
        } finally {
            proxy.stop();
            if (own != null)
                own.close();
        }
    }

    static void keepSignIn(WebDriver d, String url, String username, String password) {
        openForm(d, url);
        keep(d, username, password);
    }

    static void openForm(WebDriver d, String url) {
        d.navigate(url + "/");
        d.waitForScript("the sign in form", "!!document.querySelector('input[name=stayLoggedIn]')", 60_000);
    }

    static void keep(WebDriver d, String username, String password) {
        d.script("const box = document.querySelector('input[name=stayLoggedIn]'); if (! box.checked) box.click(); return 1;");
        Page.login(d, username, password);
        d.script("window.__saved = null; return 1;");
        // saved after the sign-in completes, so read again on each try
        d.waitForScript("the sign-in to be kept with its salt", "(getRootKeyEntryFromCacheProm()"
                + ".thenApply(k => window.__saved = k != null && !!k.salt), window.__saved === true)", 30_000);
    }

    static void expectEnded(WebDriver d, String url) {
        d.navigate(url + "/");
        d.waitForScript("being asked to sign in again", "[...document.querySelectorAll('.Vue-Toastification__toast')]"
                + ".some(t => t.textContent.includes('Your password was changed - please sign in again'))", 60_000);
        d.waitForScript("the sign in form", FORM, 30_000);
        d.script("window.__saved = null; getRootKeyEntryFromCacheProm()"
                + ".thenApply(k => window.__saved = k == null ? 'gone' : 'kept'); return 1;");
        d.waitForScript("the saved keys to be forgotten", "window.__saved === 'gone'", 30_000);
    }

    static void expectSignedIn(WebDriver d, String url) {
        d.navigate(url + "/");
        d.waitForScript("the kept sign-in to open", "/upgrade/i.test(document.body.innerText)", 300_000);
    }

    /** On a slow connection, which leaves time to see what the page shows before the server has answered. */
    static void expectNoForm(WebDriver d, String url, Proxy proxy) {
        proxy.configure(300, 0, 0);
        d.navigate(url + "/");
        boolean said = false;
        int forms = 0;
        for (long end = System.currentTimeMillis() + 120_000; ; WebDriver.sleep(20)) {
            Object shown = d.scriptQuiet("const page = document.querySelector('.login-register'); if (! page) return document.querySelector('.content') ? 'signed in' : '';"
                    + " return page.querySelector('input[type=password]') || page.querySelector('.app-tabs').getClientRects().length > 0 ? 'a form'"
                    + " : page.innerText.trim();");
            if ("signed in".equals(shown))
                break;
            // the page gives the browser's database a second, which on a windows runner isn't always enough
            if ("a form".equals(shown) && ++forms < 3) {
                d.navigate(url + "/");
                continue;
            }
            if ("a form".equals(shown))
                throw new AssertionError("A sign-in that is kept should open with no form on the page");
            said |= "Signing in...".equals(shown);
            if (System.currentTimeMillis() > end)
                throw new AssertionError("The kept sign-in should open, and there is '" + shown + "'");
        }
        if (! said)
            throw new AssertionError("The page should say that it is signing in");
        proxy.configure(0, 0, 0);
    }

    static void expectFormWhenItFails(WebDriver d, String url, Proxy proxy) {
        // slow enough for the server to fail before its first answer: reads after that are tried again for over a minute
        proxy.configure(3000, 0, 0);
        d.navigate(url + "/");
        d.waitForScript("a kept sign-in on its way", "[...document.querySelectorAll('.Vue-Toastification__toast')]"
                + ".some(t => t.textContent.includes('Logging in'))", 60_000);
        proxy.configure(0, 1, 0);
        d.waitForScript("the sign in form to be back", FORM, 60_000);
        proxy.configure(0, 0, 0);
        expectSignedIn(d, url);
    }

    static void changePassword(NetworkAccess network, Crypto crypto, String username, String from, String to) {
        UserContext.signIn(username, from, mfa -> null, network.clear(), crypto).join()
                .changePassword(from, to, mfa -> null).join();
    }
}
