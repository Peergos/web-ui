import java.nio.file.*;

/** The sync page's note that Android is holding background sync back to save battery.
 *
 *  While Peergos is battery optimised, Android runs background passes only now and then and can cut
 *  the network part way through one, so with a folder to sync the page says so, with a button that
 *  asks Android to lift it. Only the Android app can answer, over its page bridge: a desktop or a
 *  browser has none, and never shows the note. Once it is lifted the next answer takes the note away.
 *
 *  The bridge here is a stand-in built as the app builds its own: window.Android posts each call to
 *  window.PeergosBridge, and the answer comes back as a message on that bridge.
 *
 *  Usage: java -cp ../server/Peergos.jar SyncBatteryTest.java [engine] [url]
 */
public class SyncBatteryTest {
    static Fixtures.Account me;

    static final String CALLOUT = "document.querySelector('article.pg-view .pg-callout')";

    static final String NOTE = "const n = " + CALLOUT + ";"
            + "return n && n.getClientRects().length > 0 ? n.textContent.trim() : ''";

    static final String PAIR = "window.__sync.syncPairs = [{localpath: '/storage/Music', remotepath: '/USER/Music',"
            + " label: '1', syncLocalDeletes: false, syncRemoteDeletes: false, allowOnMobile: false,"
            + " state: 'SYNCED', msg: '', error: null}]; return 1;";

    /** The app's bridge, as MainActivity.exposeBridge makes it, with the shim's METHODS, answering whether Peergos is
     *  battery optimised */
    static final String BRIDGE = "window.__optimised = true; window.__calls = []; const listeners = [];"
            + "window.PeergosBridge = {"
            + "  addEventListener: (type, l) => listeners.push(l),"
            + "  removeEventListener: (type, l) => { const i = listeners.indexOf(l); if (i >= 0) listeners.splice(i, 1); },"
            + "  postMessage: (data) => {"
            + "    const call = JSON.parse(data); window.__calls.push(call.method);"
            + "    if (call.method === 'batteryOptimized')"
            + "      setTimeout(() => listeners.slice().forEach(l => l({data: JSON.stringify({batteryOptimized: window.__optimised})})), 0);"
            + "  },"
            + "};"
            + "window.__listeners = listeners;"
            + "const android = {};"
            + "[METHODS].forEach(method => {"
            + "  android[method] = function () { PeergosBridge.postMessage(JSON.stringify({method: method, args: [...arguments]})); };"
            + "});"
            + "window.Android = android; return 1;";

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
        me = Fixtures.account(url);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-syncbattery-"), headless)) {
            d.setWindowRect(1280, 900);
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            String pair = PAIR.replace("USER", me.name());

            // a desktop or a browser: no bridge, so nothing to ask and no note, folder or not
            Page.gotoView(d, "Sync", "addSyncPair", "__sync");
            d.script(pair);
            WebDriver.sleep(2500);
            if (! String.valueOf(d.script(NOTE)).isEmpty())
                throw new AssertionError("Without the Android app there should be no battery note: " + d.script(NOTE));
            System.out.println("  ok   a desktop or a browser shows no battery note");

            // an app from before the note: a bridge whose shim can't answer, so it is asked nothing and shows nothing
            Page.gotoView(d, "Drive", "downloadFile", "__drive");
            d.script(BRIDGE.replace("METHODS", "'downloadSyncLog'"));
            Page.gotoView(d, "Sync", "addSyncPair", "__sync");
            d.script(pair);
            WebDriver.sleep(2500);
            if (! String.valueOf(d.script(NOTE)).isEmpty() || ! String.valueOf(d.script("return window.__calls.join(',')")).isEmpty())
                throw new AssertionError("An app that can't answer should be asked nothing and show no note: "
                        + d.script(NOTE) + " / " + d.script("return window.__calls.join(',')"));
            System.out.println("  ok   an app from before the note is asked nothing and shows none");

            // the Android app, battery optimised: the view built with the bridge in place, as it is in the app
            Page.gotoView(d, "Drive", "downloadFile", "__drive");
            d.script("delete window.Android; return 1;");
            d.script(BRIDGE.replace("METHODS", "'batteryOptimized', 'askToIgnoreBatteryOptimizations'"));
            Page.gotoView(d, "Sync", "addSyncPair", "__sync");
            d.script("window.__sync.syncPairs = []; window.__calls.length = 0; return 1;");
            WebDriver.sleep(2500);
            if (! String.valueOf(d.script(NOTE)).isEmpty())
                throw new AssertionError("With no folder to sync there should be no battery note: " + d.script(NOTE));
            if (! String.valueOf(d.script("return window.__calls.join(',')")).isEmpty())
                throw new AssertionError("With no folder to sync the app should not be asked anything: " + d.script("return window.__calls.join(',')"));
            System.out.println("  ok   with no folder to sync, no note, and nothing asked");

            d.script(pair);
            d.waitForScript("the battery note", CALLOUT + " != null", 5_000);
            String note = String.valueOf(d.script(NOTE));
            for (String says : new String[] {"Battery optimisation is on for Peergos", "only runs now and then", "may stop part way", "Allow background sync"})
                if (! note.contains(says))
                    throw new AssertionError("The battery note should say " + says + ": " + note);
            System.out.println("  ok   battery optimised, with a folder to sync, the note says what that means");

            d.script(CALLOUT + ".querySelector('button').click(); return 1;");
            WebDriver.sleep(300);
            String calls = String.valueOf(d.script("return window.__calls.join(',')"));
            if (! calls.contains("askToIgnoreBatteryOptimizations"))
                throw new AssertionError("The button should ask the app to lift battery optimisation: " + calls);
            System.out.println("  ok   its button asks the app to lift it");

            // allowed in the system's dialog: the next poll's answer takes the note away
            d.script("window.__optimised = false; return 1;");
            d.waitForScript("the battery note to go", CALLOUT + " == null", 5_000);
            System.out.println("  ok   once lifted, the note goes on the next poll");

            Page.gotoView(d, "Drive", "downloadFile", "__drive");
            if (! "0".equals(String.valueOf(d.script("return window.__listeners.length"))))
                throw new AssertionError("Leaving the sync page should stop listening on the bridge");
            System.out.println("  ok   leaving the page stops listening on the bridge");
        } finally {
            if (own != null)
                own.close();
        }
        System.out.println("PASS");
    }
}
