import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.user.UserContext;
import peergos.shared.user.fs.*;
import peergos.shared.util.Futures;

import java.net.URI;
import java.net.URL;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Counting what a folder holds, which Properties, zipping, pasting a copy and installing an app
 *  from a folder all do first, by walking the folder's whole tree.
 *
 *  Properties raised the full-screen spinner and opened only once the walk was over: minutes,
 *  on a big tree on a phone. A folder that failed to list, as every one does while the
 *  connection drops, left the walk waiting for good, and the spinner up over everything, with
 *  nothing but a force quit to get out. Zipping, pasting and installing waited on the same walk.
 *
 *  Each check runs on its own and says ok or FAIL, so that a run against the old code shows
 *  every way it hung, not just the first.
 *
 *  Usage: java -cp ../server/Peergos.jar FolderSizeTest.java [engine] [url]
 */
public class FolderSizeTest {
    static final String RUN = Long.toString(System.currentTimeMillis() % 1_000_000);
    static final String TOP = "count-" + RUN, OTHER = "other-" + RUN, DEST = "dest-" + RUN, APP = "countapp" + RUN;
    /** The same tree again, which no check reads before the connection is dropped under it, so
     *  that its folders come from the server rather than from what the page has kept. */
    static final String DROP = "drop-" + RUN;
    static final int TOPS = 4, SUBS = 5, FILES = 8, SIZE = 1000;
    /** What TOP holds: TOPS folders of two files and SUBS subfolders, each of FILES files. */
    static final int FOLDERS = TOPS + TOPS * SUBS, FILE_COUNT = TOPS * 2 + TOPS * SUBS * FILES;
    static final long BYTES = (long) FILE_COUNT * SIZE;
    /** A failed future holding a Java exception, as a failed read gives: an Error thrown in a Java
     *  future's step becomes one. A plain object handed to completeExceptionally would not do, as
     *  thenCompose never passes one on. */
    static final String FAILURE = "peergos.shared.util.Futures.of(1).thenApply(x => { throw new Error('refused for the test'); })";
    static final String DIALOG = "document.querySelector('[role=dialog][aria-label=\"Folder: " + TOP + "\"]')";
    static final String INSTALL = "document.querySelector('[role=dialog][aria-label=\"App Installation\"]')";
    static final String TOASTS = "[...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.innerText.trim()).join(' | ')";

    static Proxy proxy;
    static URI upstream;
    static int port;
    static Fixtures.Account me;

    interface Check {
        void run() throws Exception;
    }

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
        upstream = URI.create(own != null ? own.url() : given);
        List<String> failed = new ArrayList<>();
        try {
            me = Fixtures.account(upstream.toString());
            seed(upstream.toString(), TOP);
            seed(upstream.toString(), DROP);
            Path local = Temp.directory("peergos-count-");
            Path manifest = local.resolve("peergos-app.json");
            Files.writeString(manifest, String.join("\n", "{",
                    "  \"displayName\": \"Count check\",",
                    "  \"name\": \"" + APP + "\",",
                    "  \"description\": \"installed from a folder\",",
                    "  \"version\": \"1.0.0\",",
                    "  \"author\": \"peergos\",",
                    "  \"launchable\": true,",
                    "  \"folderAction\": false,",
                    "  \"permissions\": []",
                    "}", ""));
            Path index = local.resolve("index.html");
            Files.writeString(index, "<!doctype html><html><body><p>count check</p></body></html>\n");
            Fixtures.commands(serverDir.resolve("Peergos.jar"), upstream.toString(), me.name(), me.password(),
                    "mkdir " + OTHER, "cd " + OTHER, "put " + Fixtures.patternFile("one.bin", SIZE).toAbsolutePath(), "cd ..",
                    "mkdir " + DEST, "mkdir " + APP, "cd " + APP, "put " + manifest.toAbsolutePath(), "put " + index.toAbsolutePath());

            proxy = new Proxy(0, upstream);
            proxy.start();
            port = proxy.port();
            String url = "http://localhost:" + port;
            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-count-browser-"), headless)) {
                d.navigate(url + "/");
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                Page.gotoDrive(d);
                home(d);
                // Every listing the page asks for goes through here, so a check can refuse a folder's,
                // and count how many are asked for.
                // and how many of the trees' listings are open at once
                d.script("const top = arguments[0], drop = arguments[1]; const P = Object.getPrototypeOf(window.__drive.currentDir); const list = P.getChildren;"
                        + "const g = window.__gc = {calls: 0, fail: [], open: 0, maxOpen: 0, done: 0};"
                        + "P.getChildren = function() { const name = String(this.getName());"
                        + "  const tree = name === top || name === drop || /^[ts]\\d\\d$/.test(name);"
                        + "  if (tree) g.calls++;"
                        + "  if (g.fail.indexOf(name) >= 0)"
                        + "    return " + FAILURE + ";"
                        + "  const r = list.apply(this, arguments);"
                        + "  if (tree) { g.open++; if (g.open > g.maxOpen) g.maxOpen = g.open;"
                        + "    r.thenApply(x => { g.open--; g.done++; return x; }); r.exceptionally(t => { g.open--; return null; }); }"
                        + "  return r; };"
                        + "const s = window.__xhr = {inflight: 0, max: 0};"
                        + "const send = XMLHttpRequest.prototype.send;"
                        + "XMLHttpRequest.prototype.send = function(b) { s.inflight++; if (s.inflight > s.max) s.max = s.inflight;"
                        + "  this.addEventListener('loadend', () => s.inflight--); return send.call(this, b); };"
                        + "return 1;", TOP, DROP);

                check(d, failed, "Properties opens at once, and counts while it is open", () -> opensAtOnce(d));
                check(d, failed, "closing Properties stops the count", () -> closingStops(d));
                check(d, failed, "the connection drops while Properties counts", () -> connectionDrops(d));
                check(d, failed, "zipping a folder with a subfolder that can't be listed", () -> zipFolderFails(d));
                check(d, failed, "zipping a selection with a subfolder that can't be listed", () -> zipSelectionFails(d));
                check(d, failed, "zipping a folder that can't be listed once it is agreed to", () -> zipFolderCollectFails(d));
                check(d, failed, "zipping a selection that can't be listed once it is agreed to", () -> zipSelectionCollectFails(d));
                check(d, failed, "pasting a copied folder with a subfolder that can't be listed", () -> pasteFails(d, false));
                check(d, failed, "pasting a copied selection with a subfolder that can't be listed", () -> pasteFails(d, true));
                check(d, failed, "installing an app from a folder that can't be listed", () -> installFails(d));
                check(d, failed, "Properties and zipping on a row still filling in", () -> standIn(d));
                check(d, failed, "Properties and zipping on a row whose folder has gone since it was listed", () -> standInGone(d));
            }
        } finally {
            if (proxy != null)
                proxy.stop();
            if (own != null)
                own.close();
        }
        if (! failed.isEmpty())
            throw new AssertionError("FAILED " + failed.size() + ": " + String.join("; ", failed));
        System.out.println("PASS");
    }

    static void check(WebDriver d, List<String> failed, String name, Check c) {
        System.out.println("== " + name);
        try {
            c.run();
        } catch (Throwable t) {
            System.out.println("  FAIL " + t.getMessage());
            failed.add(name);
        } finally {
            recover(d);
        }
    }

    // --- the checks -----------------------------------------------------------------------------

    static void opensAtOnce(WebDriver d) {
        proxy.configure(250, 0, 0);
        try {
            d.script("window.__xhr.max = window.__xhr.inflight; window.__gc.maxOpen = window.__gc.open; return 1;");
            ask(d, "vm.viewFolderProperties()");
            awaitOpen(d, 2_000, "Properties");
            try {
                d.waitForScript("Properties to show it is counting", "window.__seen.counting", 2_000);
            } catch (RuntimeException e) {
                throw new AssertionError("Properties opened with its count already over: nothing shows it opens before; " + state(d));
            }
            System.out.println("  ok   it opened while counting, with no spinner over the page");
            awaitCounted(d, 120_000);
            List<?> shown = (List<?>) d.script("return [..." + DIALOG + ".querySelectorAll('.pg-facts__item dd')].map(e => e.textContent.trim());");
            long size = ((Number) d.script("return window.__drive.folder_properties.actualSize;")).longValue();
            if (! String.valueOf(FILE_COUNT).equals(shown.get(0)) || ! String.valueOf(FOLDERS).equals(shown.get(1)) || size != BYTES)
                throw new AssertionError("It counted " + shown + " and " + size + " bytes, not " + FILE_COUNT + " files, "
                        + FOLDERS + " folders and " + BYTES + " bytes");
            if (Boolean.TRUE.equals(d.script("return window.__seen.spinner;")))
                throw new AssertionError("The spinner came up while it counted");
            long reads = ((Number) d.script("return window.__gc.maxOpen;")).longValue();
            if (reads > 8)
                throw new AssertionError("It had " + reads + " folders' listings open at once, not 8 at most");
            System.out.println("  ok   it counted " + shown + ", " + size + " bytes, with never a spinner;"
                    + " most folders read at once: " + reads + ", most requests open at once: " + d.script("return window.__xhr.max;"));
        } finally {
            proxy.configure(0, 0, 0);
        }
    }

    static void closingStops(WebDriver d) {
        proxy.configure(400, 0, 0);
        try {
            ask(d, "vm.viewFolderProperties()");
            awaitOpen(d, 2_000, "Properties");
            d.waitForScript("something counted", "window.__drive.folder_properties.fileCount > 0", 30_000);
            if (! Boolean.TRUE.equals(d.script("return window.__drive.folder_properties.counted === false;")))
                throw new AssertionError("The count was over before it could be closed");
            d.script(DIALOG + ".querySelector('.pg-dialog__close').click(); return 1;");
            d.waitForScript("Properties to close", "!(" + DIALOG + ")", 5_000);
            // reads already asked for finish, and nothing more is asked
            WebDriver.sleep(2_000);
            long before = ((Number) d.script("return window.__gc.calls;")).longValue();
            WebDriver.sleep(4_000);
            long after = ((Number) d.script("return window.__gc.calls;")).longValue();
            if (after != before)
                throw new AssertionError((after - before) + " more folders were listed in the 4 s from 2 s after closing");
            System.out.println("  ok   closed part way through, no folder was listed from 2 s after");
        } finally {
            proxy.configure(0, 0, 0);
        }
    }

    static void connectionDrops(WebDriver d) throws Exception {
        String dialog = "document.querySelector('[role=dialog][aria-label=\"Folder: " + DROP + "\"]')";
        proxy.configure(200, 0, 0);
        boolean down = false;
        try {
            d.script("window.__gc.done = 0; return 1;");
            ask(d, "vm.viewFolderProperties()", DROP);
            // dropped once a few folders are listed, whether or not Properties is open by then
            try {
                d.waitForScript("a few folders to be listed", "window.__gc.done >= 2", 30_000);
            } catch (RuntimeException e) {
                throw new AssertionError("The page never listed a folder of " + DROP + "; " + state(d));
            }
            // the network drops, as a phone's does going between cells or wifi, with folders still to read
            proxy.stop();
            down = true;
            System.out.println("  the connection dropped with " + d.script("return window.__gc.done;") + " folders listed");
            long end = System.currentTimeMillis() + 90_000;
            String outcome = null;
            while (outcome == null && System.currentTimeMillis() < end) {
                outcome = (String) d.scriptQuiet("const x = " + dialog + "; if (! x) return null;"
                        + " const e = x.querySelector('.pg-errorbox'); if (e) return 'failed: ' + e.textContent.trim();"
                        + " return x.querySelector('.pg-note') ? null : 'counted';");
                if (outcome == null)
                    WebDriver.sleep(500);
            }
            if (outcome == null)
                throw new AssertionError("90 s after the connection dropped, the count had neither finished nor failed; " + state(d));
            List<?> shown = (List<?>) d.script("return [..." + dialog + ".querySelectorAll('.pg-facts__item dd')].map(e => e.textContent.trim());");
            if (! outcome.startsWith("failed"))
                throw new AssertionError("The count finished, " + shown + ", with the connection down part way through it");
            if (String.valueOf(FILE_COUNT).equals(shown.get(0)))
                throw new AssertionError("It says it couldn't read every folder, but counted every file: " + shown);
            System.out.println("  ok   Properties " + outcome + ", showing " + shown);
            proxy = new Proxy(port, upstream);
            proxy.start();
            down = false;
            d.script(dialog + ".querySelector('.pg-dialog__close').click(); return 1;");
            d.waitForScript("Properties to close", "!(" + dialog + ")", 5_000);
            System.out.println("  ok   and it closes");
        } finally {
            if (down) {
                proxy = new Proxy(port, upstream);
                proxy.start();
            }
            proxy.configure(0, 0, 0);
        }
    }

    static void zipFolderFails(WebDriver d) {
        refuse(d, "t01");
        ask(d, "vm.zipAndDownloadFolder()");
        awaitError(d, 30_000, "the zip was asked for");
        if (Boolean.TRUE.equals(d.script("return window.__drive.showConfirm;")))
            throw new AssertionError("It asked to zip a folder it could not count");
        System.out.println("  ok   the spinner came down with the error: " + d.script("return " + TOASTS));
    }

    static void zipSelectionFails(WebDriver d) {
        refuse(d, "t01");
        ask(d, "vm.zipAndDownloadFolders()", TOP, OTHER);
        awaitError(d, 30_000, "the zip was asked for");
        if (Boolean.TRUE.equals(d.script("return window.__drive.showConfirm;")))
            throw new AssertionError("It asked to zip folders it could not count");
        System.out.println("  ok   the spinner came down with the error: " + d.script("return " + TOASTS));
    }

    static void zipFolderCollectFails(WebDriver d) {
        ask(d, "vm.zipAndDownloadFolder()");
        d.waitForScript("the question to zip", "window.__drive.showConfirm", 60_000);
        refuse(d, "t02");
        d.script("window.__drive.confirm_consumer_func(); return 1;");
        awaitError(d, 30_000, "the zip was agreed to");
        System.out.println("  ok   the error is shown: " + d.script("return " + TOASTS));
    }

    static void zipSelectionCollectFails(WebDriver d) {
        ask(d, "vm.zipAndDownloadFolders()", TOP, OTHER);
        d.waitForScript("the question to zip", "window.__drive.showConfirm", 60_000);
        refuse(d, "t02");
        d.script("window.__drive.confirm_consumer_func(); return 1;");
        awaitError(d, 30_000, "the zip was agreed to");
        d.waitForScript("the zip's progress to go", "!document.querySelector('.app-progressbar')", 10_000);
        System.out.println("  ok   the error is shown, and no progress is left behind: " + d.script("return " + TOASTS));
    }

    static void pasteFails(WebDriver d, boolean several) {
        if (several)
            ask(d, "vm.copyMultiSelect()", TOP, OTHER);
        else
            ask(d, "vm.copy()", TOP);
        Page.openPath(d, "/" + me.name() + "/" + DEST, DEST);
        d.waitForScript("the listing to fill in", "window.__drive.files.every(f => !f.isWrapper)", 60_000);
        refuse(d, "t01");
        d.script("const vm = window.__drive; vm.selectedFiles = [];"
                + (several ? "vm.pasteMultiSelect(null, null, vm.currentDir);" : "vm.paste();") + " return 1;");
        awaitError(d, 30_000, "the paste was asked for");
        System.out.println("  ok   the spinner came down with the error: " + d.script("return " + TOASTS));
    }

    static void installFails(WebDriver d) {
        Page.openPath(d, "/" + me.name() + "/" + APP, APP);
        Page.waitForInDrive(d, "peergos-app.json", 60_000);
        d.waitForScript("the listing to fill in", "window.__drive.files.every(f => !f.isWrapper)", 60_000);
        ask(d, "vm.installApp()", "peergos-app.json");
        d.waitForScript("the installation dialog", "(() => { const x = " + INSTALL + "; return !!x && x.textContent.includes('Count check'); })()", 60_000);
        refuse(d, APP);
        d.script("[...(" + INSTALL + ").querySelectorAll('button')].find(b => b.textContent.trim() === 'Install').click(); return 1;");
        long end = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < end) {
            if (Boolean.TRUE.equals(d.scriptQuiet("const x = " + INSTALL + "; return !x || !x.querySelector('.pg-dialog__loading');"))
                    && String.valueOf(d.scriptQuiet("return " + TOASTS)).contains("Unable to install")) {
                System.out.println("  ok   the install stopped and says so: " + d.script("return " + TOASTS));
                return;
            }
            WebDriver.sleep(500);
        }
        throw new AssertionError("30 s after Install: " + d.scriptQuiet("const x = " + INSTALL + "; return x ? 'the dialog shows '"
                + " + (x.querySelector('.pg-dialog__loading') ? 'its spinner: ' + x.querySelector('.pg-dialog__loading').innerText.trim() : 'no spinner')"
                + " : 'no dialog';") + "; toasts: " + d.scriptQuiet("return " + TOASTS));
    }

    /** A listing hands out stand-ins for its rows, filled in as each file is read. */
    static void standIn(WebDriver d) {
        String standIn = "const real = vm.sortedFiles.find(f => f.getName() === arguments[0]);"
                + "vm.selectedFiles = [{isWrapper: true, getName: () => real.getName(), isDirectory: () => true, getBase64Thumbnail: () => '',"
                + "  getFileProperties: () => ({name: real.getName(), isDirectory: true}),"
                + "  getFile: () => peergos.shared.util.Futures.of(real)}];";
        d.script("const vm = window.__drive;" + standIn + "vm.viewFolderProperties(); return 1;", TOP);
        awaitOpen(d, 5_000, "Properties of a stand-in");
        awaitCounted(d, 60_000);
        long files = ((Number) d.script("return window.__drive.folder_properties.fileCount;")).longValue();
        if (files != FILE_COUNT)
            throw new AssertionError("Properties of a stand-in counted " + files + " files, not " + FILE_COUNT);
        System.out.println("  ok   Properties of a stand-in counted " + files + " files");
        d.script(DIALOG + ".querySelector('.pg-dialog__close').click(); return 1;");
        d.waitForScript("Properties to close", "!(" + DIALOG + ")", 5_000);
        d.script("const vm = window.__drive;" + standIn + "vm.zipAndDownloadFolder(); return 1;", TOP);
        try {
            d.waitForScript("the question to zip", "window.__drive.showConfirm", 30_000);
        } catch (RuntimeException e) {
            throw new AssertionError("Zipping a stand-in never asked; " + state(d));
        }
        String body = String.valueOf(d.script("return window.__drive.confirm_body;"));
        if (! body.contains(String.valueOf(FILE_COUNT)))
            throw new AssertionError("Zipping a stand-in asks about the wrong count: " + body);
        System.out.println("  ok   zipping a stand-in asks: " + body);
        d.script("window.__drive.confirm_consumer_cancel_func(); return 1;");
    }

    /** A row still filling in whose folder was moved or deleted since the listing: looking it up
     *  finds nothing, which fails with an exception that has no message. */
    static void standInGone(WebDriver d) {
        String standIn = "const real = vm.sortedFiles.find(f => f.getName() === arguments[0]);"
                + "vm.selectedFiles = [{isWrapper: true, getName: () => real.getName(), isDirectory: () => true, getBase64Thumbnail: () => '',"
                + "  getFileProperties: () => ({name: real.getName(), isDirectory: true}),"
                + "  getFile: () => peergos.shared.util.Futures.of(java.util.Optional.empty()).thenApply(o => o.get())}];";
        d.script("const vm = window.__drive;" + standIn + "vm.viewFolderProperties(); return 1;", TOP);
        awaitOpen(d, 5_000, "Properties of a stand-in that has gone");
        try {
            d.waitForScript("Properties to say it couldn't count", "!!" + DIALOG + ".querySelector('.pg-errorbox')", 10_000);
        } catch (RuntimeException e) {
            throw new AssertionError("Properties of a row that has gone shows no error 10 s on: " + d.scriptQuiet("return " + DIALOG + ".innerText"));
        }
        System.out.println("  ok   Properties says: " + d.script("return " + DIALOG + ".querySelector('.pg-errorbox').innerText.trim()"));
        d.script(DIALOG + ".querySelector('.pg-dialog__close').click(); return 1;");
        d.waitForScript("Properties to close", "!(" + DIALOG + ")", 5_000);
        d.script("const vm = window.__drive;" + standIn + "vm.zipAndDownloadFolder(); return 1;", TOP);
        try {
            d.waitForScript("zipping to say which and why", "!window.__drive.showSpinner && (" + TOASTS + ").includes('" + TOP + ": Not found')", 10_000);
        } catch (RuntimeException e) {
            throw new AssertionError("10 s after zipping a row that has gone, " + state(d));
        }
        String toasts = String.valueOf(d.script("return " + TOASTS));
        System.out.println("  ok   zipping it says: " + toasts);
    }

    // --- helpers --------------------------------------------------------------------------------

    /** Selects the names, in the drive's current folder, and calls a drive method on them,
     *  watching whether the spinner comes up and whether Properties is ever open while counting. */
    static void ask(WebDriver d, String call, String... names) {
        if (names.length == 0)
            names = new String[]{TOP};
        Object picked = d.script("const vm = window.__drive;"
                + "vm.selectedFiles = arguments[0].split('\\n').map(n => vm.sortedFiles.find(f => f.getName() === n));"
                + "if (vm.selectedFiles.some(f => !f)) return 'listed: ' + vm.sortedFiles.map(f => f.getName()).join(', ');"
                + "window.__seen = {spinner: false, counting: false};"
                + "clearInterval(window.__watch); window.__watch = setInterval(() => {"
                + "  if (vm.showSpinner) window.__seen.spinner = true;"
                + "  const x = " + DIALOG + "; if (x && x.querySelector('.pg-note')) window.__seen.counting = true; }, 50);"
                + call + "; return 'asked';", String.join("\n", names));
        if (! "asked".equals(picked))
            throw new IllegalStateException("Not all of " + String.join(", ", names) + " are in the drive; " + picked);
    }

    static void awaitOpen(WebDriver d, long millis, String what) {
        try {
            d.waitForScript(what + " to open", "!!(" + DIALOG + ")", millis);
        } catch (RuntimeException e) {
            throw new AssertionError(what + " was not open " + millis + " ms after it was asked for; " + state(d));
        }
    }

    static void awaitCounted(WebDriver d, long millis) {
        try {
            d.waitForScript("the count to finish", "(() => { const x = " + DIALOG + ";"
                    + " return !!x && !x.querySelector('.pg-note') && !x.querySelector('.pg-errorbox'); })()", millis);
        } catch (RuntimeException e) {
            throw new AssertionError("The count did not finish in " + millis + " ms; " + state(d));
        }
    }

    /** Waits for the spinner to be down with an error toast up, which is how the drive refuses. */
    static void awaitError(WebDriver d, long millis, String since) {
        long end = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < end) {
            if (Boolean.FALSE.equals(d.scriptQuiet("return !!window.__drive.showSpinner"))
                    && String.valueOf(d.scriptQuiet("return " + TOASTS)).contains("refused for the test"))
                return;
            WebDriver.sleep(250);
        }
        throw new AssertionError(millis / 1000 + " s after " + since + ", " + state(d));
    }

    static void refuse(WebDriver d, String name) {
        d.script("window.__gc.fail = [arguments[0]]; return 1;", name);
    }

    static String state(WebDriver d) {
        return String.valueOf(d.scriptQuiet("const vm = window.__drive;"
                + "return 'the spinner is ' + (vm.showSpinner ? 'up' : 'down')"
                + " + (" + DIALOG + " ? ', Properties is open' : ', Properties is not open')"
                + " + (vm.showConfirm ? ', a question is up: ' + vm.confirm_message : '')"
                + " + ', toasts: [' + " + TOASTS + " + ']'"
                + " + ', a zip progress toast ' + (document.querySelector('.app-progressbar') ? 'is up' : 'is not up');"));
    }

    /** Back to a page anyone could use: what an old build leaves up is taken down. */
    static void recover(WebDriver d) {
        try {
            proxy.configure(0, 0, 0);
            d.scriptQuiet("window.__gc.fail = []; clearInterval(window.__watch); return 1;");
            // an old build's walk can still finish and take its spinner down by itself
            long end = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < end && Boolean.TRUE.equals(d.scriptQuiet("return !!window.__drive.showSpinner")))
                WebDriver.sleep(500);
            d.scriptQuiet("const vm = window.__drive; vm.showSpinner = false; vm.showFolderProperties = false;"
                    + " vm.showConfirm = false; vm.showAppInstallation = false; vm.closeMenu(); vm.selectedFiles = [];"
                    + " vm.$toast.clear(); return 1;");
            // a toast cleared still shows while it leaves, and the next check's error mustn't be it
            d.waitForScript("the toasts to go", "document.querySelectorAll('.Vue-Toastification__toast').length == 0", 10_000);
            home(d);
        } catch (RuntimeException e) {
            System.out.println("  (could not tidy up: " + e.getMessage() + ")");
        }
    }

    static void home(WebDriver d) {
        Page.openPath(d, "/" + me.name(), me.name());
        Page.waitForInDrive(d, TOP, 60_000);
        // rows are stand-ins until the listing fills them in, and these checks are about the real ones
        d.waitForScript("the listing to fill in", "window.__drive.files.every(f => !f.isWrapper)", 60_000);
    }

    /** TOP's tree, written over the api: TOPS folders of two files and SUBS subfolders of FILES files. */
    static void seed(String url, String top) throws Exception {
        Crypto crypto = Builder.initCrypto();
        NetworkAccess net = Builder.buildJavaNetworkAccess(new URL(url), false, Optional.empty(), Optional.empty()).join();
        UserContext ctx = UserContext.signIn(me.name(), me.password(),
                req -> CompletableFuture.failedFuture(new IllegalStateException("no mfa")), net, crypto).join();
        List<FileWrapper.FolderUploadProperties> folders = new ArrayList<>();
        Random r = new Random(1);
        String root = top;
        for (int t = 0; t < TOPS; t++) {
            String sub = "t" + String.format("%02d", t);
            folders.add(new FileWrapper.FolderUploadProperties(List.of(root, sub), files(r, 2)));
            for (int s = 0; s < SUBS; s++)
                folders.add(new FileWrapper.FolderUploadProperties(List.of(root, sub, "s" + String.format("%02d", s)), files(r, FILES)));
        }
        ctx.getUserRoot().join().uploadSubtree(folders.stream(), ctx.mirrorBatId(), ctx.network, crypto, ctx.getTransactionService(),
                f -> Futures.of(true), f -> Futures.of(true), () -> true).join();
    }

    static List<FileWrapper.FileUploadProperties> files(Random r, int count) {
        List<FileWrapper.FileUploadProperties> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            byte[] data = new byte[SIZE];
            r.nextBytes(data);
            out.add(new FileWrapper.FileUploadProperties("f" + i + ".txt", () -> AsyncReader.build(data),
                    0, data.length, Optional.empty(), Optional.empty(), false, false, x -> {}));
        }
        return out;
    }
}
