import java.nio.file.*;
import java.util.*;

/** Drops a folder onto the drive in which one file and one sub-folder can't be read - a folder the
 *  browser may not list, or a file gone since the drop - and checks the rest is still uploaded and
 *  the drive says what was left out.
 *
 *  A browser hands over a dropped folder as entries that are read through callbacks. One that
 *  can't be read calls its error callback, which nothing answered: the walk stopped there, so
 *  nothing was uploaded and nothing said why. A test can't drop files from the disk, so the drop
 *  handler is given entries that behave as the browser's do, around real File objects.
 *
 *  Usage: java -cp ../server/Peergos.jar DroppedUnreadableEntryTest.java [engine] [url]
 */
public class DroppedUnreadableEntryTest {

    // A file entry with null text, and a folder entry with null children, fail as a browser's do.
    private static final String DROP = """
            const failure = name => new DOMException('the browser could not read it', name);
            const leaf = path => path.substring(path.lastIndexOf('/') + 1);
            const file = (path, text) => ({isFile: true, isDirectory: false, name: leaf(path), fullPath: path,
                file: (ok, fail) => setTimeout(() => text == null ? fail(failure('NotFoundError'))
                    : ok(new File([text], leaf(path), {type: 'text/plain'})))});
            const folder = (path, children) => ({isFile: false, isDirectory: true, name: leaf(path), fullPath: path,
                createReader: () => { let given = false; return {readEntries: (ok, fail) => setTimeout(() => {
                    if (children == null) return fail(failure('NotReadableError'));
                    ok(given ? [] : children); given = true; })}; }});
            const dropped = folder('/dropped', [file('/dropped/ok.txt', 'readable'), file('/dropped/gone.txt', null),
                folder('/dropped/locked', null), folder('/dropped/sub', [file('/dropped/sub/inner.txt', 'inner')])]);
            window.__drive.dndDrop({preventDefault: () => {},
                dataTransfer: {items: [{webkitGetAsEntry: () => dropped}], files: []}});
            """;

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
        Fixtures.Account me = Fixtures.account(url);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-dropped-dl-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);

            d.script(DROP);

            try {
                Fixtures.awaitListing(jar, url, me.name(), me.password(), "dropped", 120_000, "ok.txt", "sub");
                Fixtures.awaitListing(jar, url, me.name(), me.password(), "dropped/sub", 60_000, "inner.txt");
            } catch (Exception | AssertionError e) {
                throw new AssertionError("What could be read of the dropped folder was not uploaded within two minutes; "
                        + state(d));
            }
            System.out.println("  ok   what could be read of the dropped folder was uploaded");
            d.waitForScript("word of what could not be read",
                    "[...document.querySelectorAll('.Vue-Toastification__toast--error')].some(t =>"
                    + " t.innerText.includes('dropped/gone.txt') && t.innerText.includes('dropped/locked/'))", 30_000);
            System.out.println("  ok   the drive says what it could not read: " + toasts(d));
            List<String> listed = Fixtures.listing(jar, url, me.name(), me.password(), "dropped");
            if (listed.contains("gone.txt") || listed.contains("locked"))
                throw new AssertionError("What could not be read was uploaded anyway: " + listed);
            System.out.println("  ok   nothing was made of what could not be read: " + listed);
            System.out.println("PASS");
        } catch (IllegalStateException e) {
            throw new AssertionError(e.getMessage());
        } finally {
            if (own != null)
                own.close();
        }
    }

    private static String toasts(WebDriver d) {
        return String.valueOf(d.scriptQuiet("return JSON.stringify([...document.querySelectorAll('.Vue-Toastification__toast')]"
                + ".map(t => t.innerText.replace(/\\s+/g, ' ').trim()).filter(t => t.length > 0 && t.length < 200));"));
    }

    private static String state(WebDriver d) {
        return "toasts=" + toasts(d) + " error=" + d.scriptQuiet("const vm = window.__drive;"
                + "return vm.showError ? vm.errorTitle + ' / ' + vm.errorBody : 'none';");
    }
}
