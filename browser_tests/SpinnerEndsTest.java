import peergos.server.Builder;
import peergos.shared.*;
import peergos.shared.social.FollowRequestWithCipherText;
import peergos.shared.user.UserContext;

import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Things done in the drive after which the spinner stayed up for good, over the whole page.
 *
 *  Behind a secret link there is no account, so no usage to ask for, and a delete of several files waited
 *  for an answer that never came. One's own home dropped on a friend's, in the folder with the homes, one
 *  entry of a zip copied with the selection bar and pasted, and a file whose delete is refused, ended the
 *  same way.
 *
 *  Each check says ok or FAIL, so a run against the old code shows all that hung.
 *
 *  Usage: java -cp ../server/Peergos.jar SpinnerEndsTest.java [engine] [url]
 */
public class SpinnerEndsTest {
    static final String FOLDER = "spinner-ends", INTO = "into", ZIP = "things.zip";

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
        String url = own != null ? own.url() : given;
        List<String> failed = new ArrayList<>();
        Fixtures.Account me = Fixtures.account(url);
        String folder = "/" + me.name() + "/" + FOLDER;
        Path zip = Temp.directory("peergos-spinner-zip-").resolve(ZIP);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String name : List.of("a.txt", "b.txt")) {
                out.putNextEntry(new ZipEntry(name));
                out.write(("text of " + name).getBytes());
                out.closeEntry();
            }
        }
        List<String> commands = new ArrayList<>(List.of("mkdir " + FOLDER, "cd " + FOLDER, "mkdir " + INTO, "put " + zip.toAbsolutePath()));
        for (int i = 1; i <= 7; i++)
            commands.add("put " + Fixtures.patternFile("s" + i + ".bin", 64).toAbsolutePath());
        try {
            Fixtures.commands(serverDir.resolve("Peergos.jar"), url, me.name(), me.password(), commands.toArray(new String[0]));
            Crypto crypto = Builder.initCrypto();
            NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
            UserContext owner = UserContext.signIn(me.name(), me.password(), mfa -> null, network, crypto).join();
            String toWrite = link(owner, folder);
            Fixtures.Account friend = Fixtures.account(url);
            UserContext theirs = UserContext.signIn(friend.name(), friend.password(), mfa -> null, network, crypto).join();
            owner.sendInitialFollowRequest(friend.name()).join();
            for (FollowRequestWithCipherText request : theirs.processFollowRequests().join())
                theirs.sendReplyFollowRequest(request, true, true).join();
            owner.processFollowRequests().join();

            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-spinner-ends-"), headless)) {
                check(failed, "several files deleted behind a secret link", () -> {
                    openLink(d, url, toWrite);
                    pick(d, "s4.bin", "s5.bin");
                    bar(d, "delete");
                    d.waitForScript("the delete question", "window.__drive.showPrompt", 30_000);
                    d.script("[...document.querySelectorAll('.pg-dialog button')].find(b => b.textContent.trim() === 'OK').click(); return 1;");
                    d.waitForScript("both files to go", "window.__drive.files.length > 0 && ! window.__drive.files.some(f => ['s4.bin', 's5.bin'].includes(f.getName()))"
                            + " || ! window.__drive.showPrompt && window.__drive.showSpinner", 30_000);
                    awaitSpinnerDown(d);
                    for (String gone : List.of("s4.bin", "s5.bin"))
                        if (Page.driveListing(d).contains(gone))
                            throw new AssertionError(gone + " is still listed: " + Page.driveListing(d));
                });

                d.navigate("about:blank");
                d.navigate(url + "/");
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                Page.gotoDrive(d);
                check(failed, "one's own home dropped on a friend's", () -> {
                    d.script("window.__drive.changePath('/'); return 1;");
                    d.waitForScript("both homes", "window.__drive.path.length == 0 && ['" + me.name() + "', '" + friend.name() + "']"
                            + ".every(n => window.__drive.files.some(f => f.getName() == n))", 60_000);
                    listed(d);
                    drag(d, me.name(), friend.name());
                    awaitSpinnerDown(d);
                    // the other way round copies what the friend shares
                    drag(d, friend.name(), me.name());
                    awaitSpinnerDown(d);
                    if (! DragThenPasteTest.namesIn(d, "/" + me.name()).contains(friend.name()))
                        throw new AssertionError("the friend's home was not copied, the drive says: " + said(d));
                });
                check(failed, "one entry of a zip copied with the selection bar and pasted", () -> {
                    d.script("window.__drive.changePath(arguments[0]); return 1;", folder + "/" + ZIP);
                    d.waitForScript("the zip's listing", "window.__drive.archive != null && ! window.__drive.showSpinner && window.__drive.files.length == 2", 60_000);
                    pick(d, "a.txt");
                    bar(d, "copy");
                    Page.openPath(d, folder, FOLDER);
                    pasteInto(d, "a.txt");
                });
                check(failed, "a file whose delete is refused", () -> {
                    Page.openPath(d, folder, FOLDER);
                    listed(d);
                    pick(d, "s6.bin");
                    d.script("const file = window.__drive.selectedFiles[0]; file.remove = () => { const f = peergos.shared.util.Futures.incomplete();"
                            + " f.completeExceptionally(" + DeleteSpinnerTest.FAILURE + "); return f; };"
                            + " window.__drive.deleteFile(); return 1;");
                    d.waitForScript("the delete question", "window.__drive.showPrompt", 30_000);
                    d.script("window.__drive.prompt_consumer_func(''); return 1;");
                    awaitSpinnerDown(d);
                    if (! said(d).contains("s6.bin"))
                        throw new AssertionError("nothing says that s6.bin was not deleted: " + said(d));
                });
            }
        } finally {
            if (own != null)
                own.close();
        }
        if (! failed.isEmpty())
            throw new AssertionError(failed.size() + " left the drive under its spinner or did not do it: " + String.join("; ", failed));
        System.out.println("PASS");
    }

    static void check(List<String> failed, String name, Check c) {
        System.out.println("== " + name);
        try {
            c.run();
            System.out.println("  ok   " + name);
        } catch (Throwable t) {
            System.out.println("  FAIL " + t.getMessage());
            failed.add(name);
        }
    }

    static String link(UserContext owner, String path) {
        return owner.createSecretLink(path, true, Optional.empty(), Optional.empty(), "", false).join()
                .toLinkString(owner.signer.publicKeyHash);
    }

    static void openLink(WebDriver d, String url, String link) {
        d.navigate("about:blank");
        d.navigate(url + "/" + link);
        d.waitForScript("the folder behind the link", "document.body.innerText.includes('" + INTO + "')", 90_000);
        Page.gotoDrive(d);
        listed(d);
    }

    static void listed(WebDriver d) {
        d.waitForScript("the listing to fill in", "! window.__drive.showSpinner && window.__drive.files.length > 0"
                + " && window.__drive.files.every(f => ! f.isWrapper)", 60_000);
        d.script("if (! window.__drive.isGrid) window.__drive.switchView(); return 1;");
        WebDriver.sleep(700);
    }

    /** By the circle on each card, as a pointer does. */
    static void pick(WebDriver d, String... names) {
        for (String name : names) {
            d.script("const v = window.__drive, i = v.sortedFiles.findIndex(f => f.getName() === arguments[0]);"
                    + " document.querySelectorAll('.grid-card')[i].querySelector('.card__select').click(); return 1;", name);
            WebDriver.sleep(300);
        }
        Object picked = d.script("return window.__drive.selectedFiles.map(f => f.getName()).sort().join(' ');");
        if (! String.join(" ", names).equals(picked))
            throw new IllegalStateException("Picked " + picked + " in place of " + String.join(" ", names));
    }

    static void bar(WebDriver d, String entry) {
        d.waitForScript("the selection bar", "document.querySelector('.drive-selected .app-dropdown button')", 20_000);
        d.script("document.querySelector('.drive-selected .app-dropdown button').click(); return 1;");
        d.waitForScript(entry + " in the selection bar's menu", "document.querySelector('.drive-selected #" + entry + "')", 20_000);
        d.script("document.querySelector('.drive-selected #" + entry + "').click(); return 1;");
    }

    /** Into the folder beside them, with the header's Paste. */
    static void pasteInto(WebDriver d, String... names) {
        String path = Page.currentPath(d);
        Page.openPath(d, path + (path.endsWith("/") ? "" : "/") + INTO, INTO);
        d.script("document.querySelector('.upload > button').click(); return 1;");
        d.waitForScript("the add menu to offer Paste",
                "[...document.querySelectorAll('.upload li')].some(li => li.textContent.trim() === 'Paste')", 30_000);
        d.script("[...document.querySelectorAll('.upload li')].find(li => li.textContent.trim() === 'Paste').click(); return 1;");
        // unpacking goes on under a progress message, not the spinner
        long end = System.currentTimeMillis() + 30_000;
        while (! DragThenPasteTest.namesIn(d, Page.currentPath(d)).containsAll(List.of(names))) {
            if (System.currentTimeMillis() > end)
                throw new AssertionError(String.join(", ", names) + " not pasted, the drive says: " + said(d));
            WebDriver.sleep(500);
        }
        awaitSpinnerDown(d);
    }

    static void drag(WebDriver d, String from, String to) {
        d.script("const v = window.__drive, card = n => document.querySelectorAll('figure[draggable]')[v.sortedFiles.findIndex(f => f.getName() === n)];"
                + " const from = card(arguments[0]), to = card(arguments[1]), dt = new DataTransfer();"
                + " from.dispatchEvent(new DragEvent('dragstart', {bubbles: true, cancelable: true, dataTransfer: dt}));"
                + " to.dispatchEvent(new DragEvent('drop', {bubbles: true, cancelable: true, dataTransfer: dt})); return 1;", from, to);
        WebDriver.sleep(500);
    }

    static void awaitSpinnerDown(WebDriver d) {
        long end = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < end) {
            if (Boolean.FALSE.equals(d.scriptQuiet("return !! window.__drive.showSpinner")))
                return;
            WebDriver.sleep(250);
        }
        throw new AssertionError("the spinner is still up after 30 s; the drive says: " + said(d) + ", listed: " + Page.driveListing(d));
    }

    static String said(WebDriver d) {
        return (Page.errorShown(d) ? Page.errorText(d) + " | " : "") + d.script("return " + StandInGoneTest.TOASTS + ";");
    }
}
