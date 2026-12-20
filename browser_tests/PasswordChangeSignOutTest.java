import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.user.UserContext;

import java.net.URI;
import java.nio.file.*;
import java.util.*;

/** A sign-in kept on one device ends when the password is changed on another: the app asks to sign in again and
 *  forgets the saved keys. One saved before the salt was kept with it opens as before, and takes the salt then.
 *
 *  Usage: java -cp ../server/Peergos.jar PasswordChangeSignOutTest.java [engine] [peergos url]
 */
public class PasswordChangeSignOutTest {

    static final String PASSWORD = "testpassword";

    public static void main(String[] args) throws Exception {
        run(args);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Server own = given == null ? Server.start(Paths.get("..", "server").toAbsolutePath().normalize()) : null;
        String url = own != null ? own.url() : given;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-password-sign-out-"), headless)) {
            String me = "petra" + (System.currentTimeMillis() % 100000);
            Crypto crypto = Builder.initCrypto();
            NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
            UserContext.signUp(me, PASSWORD, "", network.clear(), crypto).join();
            d.setWindowRect(1280, 900);

            keepSignIn(d, url, me, PASSWORD);
            expectSignedIn(d, url);
            System.out.println("  ok   a kept sign-in opens again while the password is the same");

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
            if (own != null)
                own.close();
        }
    }

    static void keepSignIn(WebDriver d, String url, String username, String password) {
        d.navigate(url + "/");
        d.waitForScript("the sign in form", "!!document.querySelector('input[name=stayLoggedIn]')", 60_000);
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
        d.waitForScript("the sign in form", "!!document.querySelector('input[name=username]')", 30_000);
        d.script("window.__saved = null; getRootKeyEntryFromCacheProm()"
                + ".thenApply(k => window.__saved = k == null ? 'gone' : 'kept'); return 1;");
        d.waitForScript("the saved keys to be forgotten", "window.__saved === 'gone'", 30_000);
    }

    static void expectSignedIn(WebDriver d, String url) {
        d.navigate(url + "/");
        d.waitForScript("the kept sign-in to open", "/upgrade/i.test(document.body.innerText)", 300_000);
    }

    static void changePassword(NetworkAccess network, Crypto crypto, String username, String from, String to) {
        UserContext.signIn(username, from, mfa -> null, network.clear(), crypto).join()
                .changePassword(from, to, mfa -> null).join();
    }
}
