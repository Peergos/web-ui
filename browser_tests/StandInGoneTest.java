import peergos.server.Builder;
import peergos.shared.storage.PointerCasException;
import peergos.shared.user.UserContext;
import peergos.shared.user.fs.FileWrapper;
import peergos.shared.util.Exceptions;
import peergos.shared.util.PathUtil;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletionException;

/** A folder's rows are stand-ins until its listing fills them in, and acting on one first looks
 *  its file up, by the path it was listed at. When that finds nothing - the file was deleted or
 *  renamed from another device since the folder was listed - the action says so. Before, open,
 *  open with, download, zip, share and delete did nothing at all, and deleting a selection put up
 *  an error with nothing in it.
 *
 *  The rows are kept as stand-ins by holding back the step that fills them in, and the files
 *  are deleted from another session, over the api. The command line's rm and mv fail on
 *  Windows, where they turn the path into a local one with a drive letter.
 *
 *  Also: a folder opened with a trailing slash, as the browser tests' Page.openPath does, gave
 *  the path an empty last name, so its stand-ins looked their files up under a path with an
 *  extra slash, and found nothing, right after sign-in, in about two rounds of three.
 *
 *  Each check says ok or FAIL, so a run against the old code shows all that did nothing.
 *
 *  Usage: java -cp ../server/Peergos.jar StandInGoneTest.java [engine] [url]
 */
public class StandInGoneTest {
    static final String RUN = Long.toString(System.currentTimeMillis() % 1_000_000);
    static final String ROWS = "rows-" + RUN, SLASH = "slash-" + RUN;
    static final String TOASTS = "[...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.innerText.trim()).join(' | ')";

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
        Path jar = serverDir.resolve("Peergos.jar");
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        List<String> failed = new ArrayList<>();
        try {
            Fixtures.Account me = Fixtures.account(url);
            List<String> commands = new ArrayList<>(List.of("mkdir " + ROWS, "cd " + ROWS));
            for (int i = 1; i <= 9; i++)
                commands.add("put " + text("g" + i + ".txt").toAbsolutePath());
            commands.addAll(List.of("mkdir gdir", "cd gdir", "put " + text("inside.txt").toAbsolutePath(), "cd ..",
                    "put " + text("keep.txt").toAbsolutePath(), "cd ..", "mkdir " + SLASH, "cd " + SLASH));
            for (int i = 0; i < 12; i++)
                commands.add("put " + text("s" + i + ".txt").toAbsolutePath());
            Fixtures.commands(jar, url, me.name(), me.password(), commands.toArray(new String[0]));

            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-standin-gone-"), headless)) {
                d.navigate(url + "/");
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                Page.gotoDrive(d);
                Page.waitForInDrive(d, ROWS, 60_000);
                d.waitForScript("the listing to fill in", "window.__drive.files.every(f => !f.isWrapper)", 60_000);
                // while __hold is set, a listing's rows stay stand-ins: the step that fills them in waits
                d.script("const P = Object.getPrototypeOf(window.__drive.currentDir); const fill = P.getChildrenFromCaps;"
                        + "window.__hold = false; window.__held = [];"
                        + "P.getChildrenFromCaps = function() { if (!window.__hold) return fill.apply(this, arguments);"
                        + "  const self = this, a = arguments; window.__held.push(() => fill.apply(self, a));"
                        + "  return peergos.shared.util.Futures.incomplete(); };"
                        + "return 1;");

                check(d, failed, "a folder opened with a trailing slash", () -> trailingSlash(d, me));

                // the rows of ROWS, as stand-ins, then their files deleted from another session
                d.script("window.__hold = true; window.__drive.changePath(arguments[0]); return 1;", "/" + me.name() + "/" + ROWS);
                d.waitForScript("the rows as stand-ins", "(() => { const vm = window.__drive;"
                        + " return vm.currentDir && vm.currentDir.getName() === '" + ROWS + "' && vm.files.length == 11"
                        + " && vm.files.every(f => f.isWrapper); })()", 60_000);
                d.script("window.__rows = {}; window.__drive.files.forEach(f => window.__rows[f.getName()] = f); return 1;");
                String dir = "/" + me.name() + "/" + ROWS;
                // on its first sign-in the page sets up .apps, a few commits in a row; a write from here
                // that loses the race twice is refused, so it is taken again from a fresh sign-in, past
                // what is done
                for (int attempt = 1; ; attempt++) {
                    UserContext api = MediaMarkTest.signIn(url, me, Builder.initCrypto());
                    try {
                        for (int i = 1; i <= 9; i++) {
                            Optional<FileWrapper> f = api.getByPath(dir + "/g" + i + ".txt").join();
                            if (f.isPresent())
                                f.get().remove(api.getByPath(dir).join().get(), PathUtil.get(dir, "g" + i + ".txt"), api).join();
                        }
                        // and a folder renamed, which leaves its row looking under the old name
                        Optional<FileWrapper> g = api.getByPath(dir + "/gdir").join();
                        if (g.isPresent())
                            g.get().rename("gdir-renamed", api.getByPath(dir).join().get(), PathUtil.get(dir, "gdir"), api).join();
                        break;
                    } catch (CompletionException e) {
                        if (attempt == 3 || ! (Exceptions.getRootCause(e) instanceof PointerCasException))
                            throw e;
                        System.out.println("  a write lost a race with the page's, taking it again");
                    }
                }
                // the page reads the folder through what it has cached, so it sees the change a little later
                d.script("window.__gone = {}; return 1;");
                long seen = System.currentTimeMillis() + 180_000;
                while (System.currentTimeMillis() < seen) {
                    d.script("const ctx = window.__drive.context; const dir = arguments[0];"
                            + "['g1.txt','g2.txt','g3.txt','g4.txt','g5.txt','g6.txt','g7.txt','g8.txt','g9.txt','gdir'].forEach(n =>"
                            + "  ctx.getByPath(dir + '/' + n).thenApply(o => { window.__gone[n] = !o.isPresent(); }));"
                            + "return 1;", "/" + me.name() + "/" + ROWS);
                    WebDriver.sleep(2000);
                    if (Boolean.TRUE.equals(d.script("const g = window.__gone; return Object.keys(g).length == 10 && Object.values(g).every(x => x);")))
                        break;
                }
                System.out.println("the page sees them gone: " + d.script("return JSON.stringify(window.__gone);"));
                System.out.println("deleted g1.txt to g9.txt and renamed gdir from another session; their rows are still stand-ins: "
                        + d.script("return Object.values(window.__rows).filter(f => f.isWrapper).length;"));

                check(d, failed, "Share on a row whose file has gone",
                        () -> expectSaid(d, "vm.selectedFiles = [rows['g1.txt']]; vm.showShareWith();", "g1.txt"));
                check(d, failed, "opening a row whose file has gone",
                        () -> expectSaid(d, "vm.selectedFiles = [rows['g2.txt']]; vm.openFile();", "g2.txt"));
                check(d, failed, "opening with an app a row whose file has gone",
                        () -> expectSaid(d, "vm.selectedFiles = [rows['g3.txt']]; vm.openInApp({filename: 'g3.txt'}, 'editor');", "g3.txt"));
                check(d, failed, "downloading a row whose file has gone",
                        () -> expectSaid(d, "vm.navigateOrDownload(rows['g4.txt']);", "g4.txt"));
                check(d, failed, "downloading two rows whose files have gone",
                        () -> expectSaid(d, "vm.selectedFiles = [rows['g5.txt'], rows['g6.txt']]; vm.downloadAllMultiSelect();", "g5.txt", "g6.txt"));
                check(d, failed, "zipping a selection with a folder that has gone",
                        () -> expectSaid(d, "vm.selectedFiles = [rows['gdir'], rows['g7.txt']]; vm.zipAndDownloadMultiSelect();", "gdir"));
                check(d, failed, "deleting a row whose file has gone",
                        () -> expectSaid(d, "vm.deleteOne(rows['g8.txt'], vm.currentDir, vm.context);", "g8.txt"));
                check(d, failed, "deleting a selection with a row whose file has gone", () -> {
                    d.script("const vm = window.__drive; const rows = window.__rows; vm.showError = false; vm.errorBody = '';"
                            + "vm.deleteSelection([rows['g9.txt'], rows['keep.txt']]); return 1;");
                    // what the dialog shows, as it decodes what it's given
                    String shown = "(() => { const b = document.getElementById('error-body-id'); return b ? b.textContent : null; })()";
                    try {
                        d.waitForScript("the delete error to say why", "window.__drive.showError && !window.__drive.showSpinner"
                                + " && String(" + shown + ").includes('g9.txt: Not found')", 20_000);
                    } catch (RuntimeException e) {
                        throw new AssertionError("20 s on, the error dialog is " + (Boolean.TRUE.equals(d.scriptQuiet("return window.__drive.showError")) ? "up" : "not up")
                                + ", saying [" + d.scriptQuiet("return " + shown) + "]");
                    }
                    System.out.println("  ok   the delete error says: " + d.script("return " + shown + ";"));
                    d.script("window.__drive.showError = false; return 1;");
                    // the dialog decodes its text, and a name may hold a % or a +
                    String odd = "50% off + more.txt";
                    d.script("window.__want = arguments[1];"
                            + "window.__drive.deleteFailed({getMessage: () => null, toString: () => 'java.util.NoSuchElementException'}, arguments[0]); return 1;",
                            odd, odd + ": Not found: it may have been moved or deleted");
                    try {
                        d.waitForScript("the name as it is", "window.__drive.showError && String(" + shown + ") === window.__want", 10_000);
                    } catch (RuntimeException e) {
                        throw new AssertionError("a name with a % and a + shows as [" + d.scriptQuiet("return " + shown) + "]");
                    }
                    System.out.println("  ok   and a name with a % and a +: " + d.script("return " + shown + ";"));
                    d.script("window.__drive.showError = false; return 1;");
                });
            }
        } finally {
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
            d.scriptQuiet("const vm = window.__drive; vm.$toast.clear(); vm.showShare = false; vm.closeApps(); return 1;");
            WebDriver.sleep(500);
        }
    }

    /** Runs the action on the stand-ins in rows, and expects each name to be said to be not
     *  found within 20 s, with no spinner left up. An open waits up to ten seconds for the apps. */
    static void expectSaid(WebDriver d, String action, String... names) {
        d.script("const vm = window.__drive; const rows = window.__rows; vm.$toast.clear();"
                + "if (Object.values(rows).some(f => !f.isWrapper)) throw new Error('a row was filled in');"
                + action + " return 1;");
        StringBuilder all = new StringBuilder("!window.__drive.showSpinner");
        for (String n : names)
            all.append(" && (").append(TOASTS).append(").includes('").append(n).append(": Not found')");
        try {
            d.waitForScript("it to say " + String.join(", ", names) + " was not found", all.toString(), 20_000);
        } catch (RuntimeException e) {
            throw new AssertionError("20 s on, the spinner is " + (Boolean.TRUE.equals(d.scriptQuiet("return window.__drive.showSpinner")) ? "up" : "down")
                    + ", toasts: [" + d.scriptQuiet("return " + TOASTS) + "]");
        }
        System.out.println("  ok   " + d.script("return " + TOASTS));
    }

    /** Opens SLASH by a path with a trailing slash, with its rows kept as stand-ins, and asks
     *  each of the first rows shown for its file, as acting on it would. The address bar's
     *  handler tidies the path a moment later and lists the folder again, so the path is read at
     *  once, and the rows are the first ones shown. */
    static void trailingSlash(WebDriver d, Fixtures.Account me) {
        String path = String.valueOf(d.script("const vm = window.__drive; window.__hold = true; window.__first = null;"
                + "clearInterval(window.__firstWatch); window.__firstWatch = setInterval(() => {"
                + "  if (window.__first == null && vm.currentDir && vm.currentDir.getName() === arguments[1]"
                + "      && vm.files.length == 12 && vm.files.every(f => f.isWrapper)) window.__first = vm.files.slice(); }, 2);"
                + "vm.changePath(arguments[0]); return vm.path.join(', ') + (vm.path.some(n => n.length == 0) ? ' (an empty name)' : '');", "/" + me.name() + "/" + SLASH + "/", SLASH));
        d.waitForScript("the first rows, as stand-ins", "window.__first != null", 60_000);
        d.script("clearInterval(window.__firstWatch); window.__got = {}; window.__first.forEach(f => f.getFile()"
                + ".thenApply(r => { window.__got[f.getName()] = 'found'; })"
                + ".exceptionally(t => { window.__got[f.getName()] = 'FAILED ' + t; return null; })); return 1;");
        d.waitForScript("every row's lookup", "Object.keys(window.__got).length == 12", 30_000);
        String got = String.valueOf(d.script("return JSON.stringify(window.__got);"));
        d.script("window.__hold = false; window.__held.splice(0).forEach(f => f()); return 1;");
        if (path.endsWith("(an empty name)"))
            throw new AssertionError("the path is " + path + "; the first rows' lookups: " + got);
        if (got.contains("FAILED"))
            throw new AssertionError("a row's lookup failed, path " + path + ": " + got);
        System.out.println("  ok   path " + path + ", every row found its file");
    }

    static Path text(String name) throws Exception {
        Path dir = Temp.directory("peergos-standin-files-");
        Path p = dir.resolve(name);
        Files.writeString(p, name + "\n");
        return p;
    }
}
