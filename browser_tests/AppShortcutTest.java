import java.nio.file.*;
import java.util.*;

/** An installed app put on a phone's home screen, and opened from there.
 *
 *  The Android app offers "Add to home screen" in an app's menu in the launcher, through
 *  window.Android.pinAppShortcut, and a tap on the shortcut opens the page at
 *  {"app":"Launcher","args":{"launch":name}}. Here window.Android is a stand-in that records what
 *  it is asked, and the link is followed as the Android app follows it: on a page already open,
 *  by setting the fragment, and from a cold start, before signing in. Removing an app asks for its
 *  shortcut to be greyed out, through window.Android.disableAppShortcut.
 *
 *  Usage: java -cp ../server/Peergos.jar AppShortcutTest.java [engine] [url]
 */
public class AppShortcutTest {
    static Fixtures.Account me;

    static final String RUN = Long.toString(System.currentTimeMillis() % 1_000_000);
    static final String A = "shorta" + RUN, B = "shortb" + RUN, INERT = "shortc" + RUN, CHAT = "shortd" + RUN;
    static final String A_SHOWN = "Shortcut A", B_SHOWN = "Shortcut B", INERT_SHOWN = "Shortcut C";
    static final String OUTER = "#sandboxId", INNER = "#appSandboxId";
    static final String MENU_ITEM = "Add to home screen";
    static final String TOASTS = "[...document.querySelectorAll('[class*=toast]')].map(t => t.innerText).join(' | ')";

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
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);
        try {
            Fixtures.commands(jar, url, me.name(), me.password(), "mkdir .apps");
        } catch (IllegalStateException alreadyThere) {
            // a test before this one in the suite signed in, which makes it
        }
        install(jar, url, A, A_SHOWN, true, true);
        install(jar, url, B, B_SHOWN, true, false);
        install(jar, url, INERT, INERT_SHOWN, false, false);
        install(jar, url, CHAT, "Shortcut D", true, false, "\"EXCHANGE_MESSAGES_WITH_FRIENDS\"");

        List<String> failures = new ArrayList<>();
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-app-shortcut-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());

            // the menu offers it only where the page can do it: in the Android app, for an app that opens
            Page.gotoView(d, "Launcher", "launchAppFromUI", "__launcher");
            awaitTile(d, A_SHOWN);
            // the tile is there before its picture, and the phone is given the picture the tile shows
            d.waitForScript("the app's picture", "!!document.querySelector('.app-grid-item[aria-label=\"" + A_SHOWN + "\"] .app-icon img')", 30_000);
            check(failures, "in a browser, no app's menu offers it", () -> {
                List<String> items = menu(d, A_SHOWN, true);
                if (items.contains(MENU_ITEM))
                    throw new AssertionError("offered with no Android app to do it: " + items);
            });
            d.script("window.__pinned = []; window.__disabled = []; window.Android = {"
                    + " pinAppShortcut: function() { window.__pinned.push(Array.prototype.slice.call(arguments)); },"
                    + " disableAppShortcut: function(name) { window.__disabled.push(name); }}; return 1;");
            check(failures, "in the Android app, an app's menu offers it, and asks for the app's name, title and icon", () -> {
                List<String> items = menu(d, A_SHOWN, false);
                if (! items.contains(MENU_ITEM))
                    throw new AssertionError("not offered: " + items);
                d.script("[...document.querySelectorAll('#appMenu li')].find(li => li.textContent.trim() === arguments[0]).click(); return 1;", MENU_ITEM);
                List<?> pinned = (List<?>) d.script("return window.__pinned;");
                if (pinned.size() != 1)
                    throw new AssertionError("asked " + pinned.size() + " times: " + pinned);
                List<?> call = (List<?>) pinned.get(0);
                Object icon = d.script("const a = window.__launcher.appsList.find(a => a.name === arguments[0]);"
                        + " return a.thumbnail || '';", A);
                if (! A.equals(call.get(0)) || ! A_SHOWN.equals(call.get(1)) || ! Objects.equals(icon, call.get(2)))
                    throw new AssertionError("asked for " + call.get(0) + ", " + call.get(1) + ", an icon "
                            + String.valueOf(call.get(2)).length() + " long, not " + A + ", " + A_SHOWN + " and its icon");
                if (! String.valueOf(icon).startsWith("data:image/"))
                    throw new AssertionError("the app has an icon, but it wasn't passed on: '" + icon + "'");
                // Vue takes it away on its next render
                d.waitForScript("the menu to close", "!document.querySelector('#appMenu')", 5_000);
            });
            check(failures, "an app that doesn't open from the grid isn't offered", () -> {
                List<String> items = menu(d, INERT_SHOWN, true);
                if (items.contains(MENU_ITEM))
                    throw new AssertionError("offered: " + items);
            });

            // a tap on the shortcut with the page open on another view
            Page.gotoDrive(d);
            check(failures, "from Drive, the link opens the launcher on the app, and is used up", () -> {
                follow(d, A);
                awaitApp(d, A, "ready-" + A);
                if (Boolean.TRUE.equals(d.script("const p = " + Page.VUE + ".root().getPropsFromUrl();"
                        + " return !!(p && p.args && p.args.launch);")))
                    throw new AssertionError("the link is still in the address, so a reload would open the app again");
            });
            // and with another app open in the launcher
            check(failures, "with an app open, the link opens the one it names in its place", () -> {
                follow(d, B);
                awaitApp(d, B, "ready-" + B);
            });
            // Back, as Android's back button does, goes back to Drive, where the links were followed
            // from. Were a link still in the history, going back to it would open its app again.
            check(failures, "going back doesn't follow a link again", () -> {
                for (int i = 0; i < 4 && ! "Drive".equals(view(d)); i++) {
                    d.script("history.back(); return 1;");
                    WebDriver.sleep(2500);
                    if (Boolean.TRUE.equals(d.script("const p = " + Page.VUE + ".root().getPropsFromUrl();"
                            + " return !!(p && p.args && p.args.launch);")))
                        throw new AssertionError("back went to a link: " + d.script("return decodeURIComponent(location.hash);"));
                }
                if (! "Drive".equals(view(d)))
                    throw new AssertionError("4 times back, and still on " + view(d));
            });
            check(failures, "an app that isn't installed says so", () -> {
                follow(d, "gone" + RUN);
                d.waitForScript("the toast", TOASTS + ".includes('gone" + RUN + " can\\'t be opened')", 30_000);
            });
            check(failures, "an app that doesn't open from the grid isn't opened by a link either", () -> {
                d.script("window.__launcher = null; " + Page.VUE + ".root().$toast.clear(); return 1;");
                follow(d, INERT);
                d.waitForScript("the toast", TOASTS + ".includes('" + INERT + " can\\'t be opened')", 30_000);
                if (INERT.equals(d.script("const l = " + Page.VUE + ".find('launchAppFromUI');"
                        + " return l && l.showAppSandbox ? l.sandboxAppName : null;")))
                    throw new AssertionError("it was opened");
            });
            check(failures, "a link naming something no app could be called is ignored", () -> {
                d.script(Page.VUE + ".root().$toast.clear(); return 1;");
                d.waitForScript("the toasts to go", TOASTS + " === ''", 10_000);
                follow(d, "Session expired: sign in again at example.com");
                WebDriver.sleep(4000);
                String toasts = String.valueOf(d.script("return " + TOASTS + ";"));
                if (toasts.contains("Session expired"))
                    throw new AssertionError("the link's text was shown: " + toasts);
            });

            check(failures, "removing an app has its home screen shortcut greyed out", () -> {
                d.waitUntil("the launcher", () -> Boolean.TRUE.equals(d.scriptQuiet("const l = " + Page.VUE + ".find('launchAppFromUI');"
                        + " if (l) window.__launcher = l; return !!l && l.appsList.length > 0;")) ? true : null, 60_000);
                d.script("window.__launcher.showAppSandbox = false; return 1;");
                d.script("const l = window.__launcher; l.deleteApp(l.appsList.find(a => a.name === arguments[0])); return 1;", B);
                d.waitForScript("the app to go", "!window.__launcher.appsList.some(a => a.name === '" + B + "')", 60_000);
                Object disabled = d.script("return window.__disabled;");
                if (! List.of(B).equals(disabled))
                    throw new AssertionError("asked to disable " + disabled + ", not [" + B + "]");
            });

            // a cold start: the shortcut tapped with the app not running, which signs in first
            check(failures, "from a cold start, signing in opens the app", () -> {
                d.navigate("about:blank");
                d.navigate(url + "/#" + fragment(A));
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                awaitApp(d, A, "ready-" + A);
                // as after any other sign-in, for the chats and the sharing this page can open next
                d.waitForScript("the friends to be read", Page.VUE + ".root().$store.state.socialData.followingRoots != null", 30_000);
            });
            check(failures, "an app that talks to friends starts only once they are read", () -> {
                d.navigate("about:blank");
                d.navigate(url + "/#" + fragment(CHAT));
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                awaitApp(d, CHAT, "ready-" + CHAT);
                if (Boolean.TRUE.equals(d.script("return " + Page.VUE + ".root().$store.state.socialData.followingRoots == null;")))
                    throw new AssertionError("it started without them");
            });
        } finally {
            if (own != null)
                own.close();
        }
        if (! failures.isEmpty())
            throw new AssertionError("FAIL: " + failures.size() + " check(s) failed: " + failures);
        System.out.println("PASS");
    }

    interface Check { void run() throws Exception; }

    static void check(List<String> failures, String name, Check c) {
        try {
            c.run();
            System.out.println("  ok   " + name);
        } catch (Throwable t) {
            System.out.println("  FAIL " + name + ": " + t.getMessage());
            failures.add(name);
        }
    }

    static void install(Path jar, String url, String name, String shown, boolean launchable, boolean icon, String... permissions) throws Exception {
        Path local = Temp.directory("peergos-app-shortcut-" + name + "-");
        Path manifest = local.resolve("peergos-app.json");
        Files.writeString(manifest, String.join("\n", "{",
                "  \"displayName\": \"" + shown + "\",",
                "  \"name\": \"" + name + "\",",
                "  \"description\": \"opens from the home screen\",",
                "  \"version\": \"1.0.0\",",
                "  \"author\": \"peergos\",",
                icon ? "  \"appIcon\": \"icon.png\"," : "",
                "  \"launchable\": " + launchable + ",",
                "  \"folderAction\": false,",
                "  \"permissions\": [" + String.join(", ", permissions) + "]",
                "}", ""));
        Path index = local.resolve("index.html");
        Files.writeString(index, "<!doctype html><html><head><meta charset=\"utf-8\"><title>" + name
                + "</title></head><body><p id=\"ready\">ready-" + name + "</p></body></html>\n");
        List<String> commands = new ArrayList<>(List.of("cd .apps", "mkdir " + name, "cd " + name,
                "put " + manifest.toAbsolutePath(), "mkdir assets", "cd assets", "put " + index.toAbsolutePath()));
        if (icon) {
            Path png = local.resolve("icon.png");
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = image.createGraphics();
            g.setColor(new java.awt.Color(0x2e7d32));
            g.fillRect(0, 0, 64, 64);
            g.dispose();
            javax.imageio.ImageIO.write(image, "png", png.toFile());
            commands.add("put " + png.toAbsolutePath());
        }
        Fixtures.commands(jar, url, me.name(), me.password(), commands.toArray(new String[0]));
    }

    static void awaitTile(WebDriver d, String shown) {
        d.waitForScript("the app " + shown + " in the launcher",
                "!!document.querySelector('.app-grid-item[aria-label=\"" + shown + "\"]')", 120_000);
    }

    /** Opens the app's menu with its button, as a phone does, and reads what it offers */
    static List<String> menu(WebDriver d, String shown, boolean close) {
        d.script("document.querySelector('.app-grid-item[aria-label=\"" + shown + "\"]')"
                + ".closest('.app-tile').querySelector('.app-tile__menu').click(); return 1;");
        d.waitForScript("the app's menu", "!!document.querySelector('#appMenu')", 10_000);
        List<String> items = new ArrayList<>();
        for (Object item : (List<?>) d.script("return [...document.querySelectorAll('#appMenu li')].map(li => li.textContent.trim());"))
            items.add(String.valueOf(item));
        if (close) {
            d.script("document.querySelector('#appMenu').dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true})); return 1;");
            d.waitForScript("the menu to close", "!document.querySelector('#appMenu')", 10_000);
        }
        return items;
    }

    static String view(WebDriver d) {
        return String.valueOf(d.script("return " + Page.VUE + ".root().$store.state.currentView;"));
    }

    static String fragment(String app) {
        return java.net.URLEncoder.encode("{\"app\":\"Launcher\",\"args\":{\"launch\":\"" + app + "\"}}",
                java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** What the Android app does to a page that is already open. */
    static void follow(WebDriver d, String app) {
        d.script("window.location.hash = '#' + arguments[0]; return 1;", fragment(app));
    }

    static void awaitApp(WebDriver d, String app, String text) {
        d.waitUntil("the launcher to open " + app, () -> {
            Object found = d.scriptQuiet("const l = " + Page.VUE + ".find('launchAppFromUI'); if (l) window.__launcher = l;"
                    + " return !!(l && l.showAppSandbox && l.sandboxAppName === arguments[0]);", app);
            return Boolean.TRUE.equals(found) ? true : null;
        }, 120_000);
        d.waitUntil(app + " to load", () -> text.equals(inAppQuiet(d,
                "const r = document.getElementById('ready'); return r ? r.textContent : null;")) ? true : null, 120_000);
    }

    static Object inAppQuiet(WebDriver d, String body, Object... args) {
        try {
            d.switchToFrame(OUTER);
            d.switchToFrame(INNER);
            return d.script(body, args);
        } catch (RuntimeException e) {
            return null;
        } finally {
            d.switchToTop();
        }
    }
}
