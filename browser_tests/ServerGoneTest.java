import java.nio.file.*;

/** The page saying that the server can't be reached, and that it is back, without being asked.
 *
 *  The browser only knows about its own connection. With that up and the server down the page said nothing,
 *  and showed what it had as if it were current. Now it asks the server: on coming back to the page, as here,
 *  and every so often. One question that fails is asked again first. The bar leaves room for itself, and what
 *  needs the server says so without trying. Once the server is back, which the bar's button finds out without
 *  waiting for the next question, the open folder shows what was put in it meanwhile.
 *
 *  Usage: java -cp ../server/Peergos.jar ServerGoneTest.java [engine] [url]
 */
public class ServerGoneTest {
    static final String BAR = "document.querySelector('.pg-offline')", ROOT = Page.VUE + ".root()";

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
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-gone-"), headless)) {
            Fixtures.Account me = Fixtures.account(url);
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            // how many requests go to a port nothing listens on, which fail as with an unreachable server
            d.script("const open = XMLHttpRequest.prototype.open; window.__failing = 0; window.__asked = 0;"
                    + " XMLHttpRequest.prototype.open = function(method, u, ...rest) {"
                    + "   if (String(u).includes('id?origin=true')) window.__asked++;"
                    + "   if (window.__failing > 0) { window.__failing--; u = 'http://127.0.0.1:1/'; }"
                    + "   return open.call(this, method, u, ...rest); }; return 1;");

            comeBack(d, 1);
            d.waitForScript("the question asked again", "window.__asked >= 2 && ! " + ROOT + ".offlineProbeInFlight", 20_000);
            if (Boolean.TRUE.equals(d.script("return " + BAR + " != null")))
                throw new AssertionError("One question that failed is not a server that is gone");
            System.out.println("  ok   one question that fails is asked again, and nothing is said");

            comeBack(d, Integer.MAX_VALUE);
            d.waitForScript("the page to say the server is gone", BAR + " && " + BAR + ".innerText.includes(\"Can't reach the server\")", 30_000);
            d.waitForScript("the sidebar to start under the bar",
                    "Math.abs(document.querySelector('.app-navigation').getBoundingClientRect().top - " + BAR + ".getBoundingClientRect().bottom) < 1", 10_000);
            if (! Boolean.TRUE.equals(d.script("return document.documentElement.scrollHeight <= innerHeight")))
                throw new AssertionError("The bar makes an empty drive scroll");
            System.out.println("  ok   a server that is gone is said so, in a bar that nothing is under");

            d.script("window.__drive.askMkdir(); return 1;");
            d.waitForScript("a new folder to be refused",
                    "[...document.querySelectorAll('.Vue-Toastification__toast-body')].some(t => t.innerText.includes('This needs a connection to the server'))", 5_000);
            if (Boolean.TRUE.equals(d.script("return window.__drive.showPrompt")))
                throw new AssertionError("A new folder's name is asked for with no server to make it");
            System.out.println("  ok   a new folder says at once that it needs the server");

            Path file = Fixtures.localFile("meanwhile.txt", 1000);
            Fixtures.upload(serverDir.resolve("Peergos.jar"), url, me.name(), me.password(), file);
            WebDriver.sleep(7_500); // for as long as the page goes by the listing it last read
            d.script("window.__failing = 0; return 1;");
            d.waitForScript("a button that can be pressed", "! " + BAR + ".querySelector('button').disabled", 10_000);
            d.script(BAR + ".querySelector('button').click(); return 1;");
            d.waitForScript("the page to say the server is back", BAR + " && " + BAR + ".innerText.includes('Back online')", 30_000);
            Page.waitForInDrive(d, "meanwhile.txt", 30_000);
            d.waitForScript("the bar to go", "! " + BAR, 30_000);
            System.out.println("  ok   once it is back that is said, and the folder shows what was put in it meanwhile");

            d.script("window.__failing = arguments[0]; window.__drive.showSpinner = true; return 1;", Integer.MAX_VALUE);
            d.waitForScript("the page to ask while somebody waits, not when it is next due", BAR, 10_000);
            System.out.println("  ok   with somebody waiting it is asked, and said, within seconds");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** The next requests fail, and somebody comes back to the page. */
    static void comeBack(WebDriver d, int failing) {
        d.script("window.__failing = arguments[0]; document.dispatchEvent(new Event('visibilitychange')); return 1;", failing);
    }
}
