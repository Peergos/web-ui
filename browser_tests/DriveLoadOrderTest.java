import java.nio.file.*;
import java.util.*;

/** The drive shows the folder its trail names, whichever of two folders answers last.
 *
 *  Opening a folder reads it, lists it and then asks who it is shared with, and nothing tied any of
 *  these answers to the folder the drive was in by the time it came: a slow folder left before it had
 *  loaded took the view over when it did, so the trail named one folder over the other's files, and
 *  what was done next was done to the folder not named. A zip left before it was found or opened did
 *  the same, and so did a new folder, a new file or a rename asked for in the folder and done after it
 *  was left. One that couldn't be read, or was gone, took the drive to its parent, as late as that.
 *  Each of these answers is held back here, one at a time, until the drive has opened another folder.
 *
 *  After Back the rows of the folder left stayed in use until the other answered, and what was done to
 *  them went by its path: a file in the trash kept its secret link. The spinner covers them now, and none
 *  stays where the drive stays at a folder that can't be opened, as at one of someone else's.
 *
 *  Usage: java -cp ../server/Peergos.jar DriveLoadOrderTest.java [engine] [url]
 */
public class DriveLoadOrderTest {
    static final String RUN = Long.toString(System.currentTimeMillis() % 1_000_000);
    static final String SLOW = "slow-" + RUN, OTHER = "other-" + RUN;
    static final String IN_SLOW = "in-slow.txt", IN_OTHER = "in-other.txt", ZIP = "slow.zip";

    // where the call that is held back lives, and which of its calls is the slow folder's
    static final String FOLDER = "Object.getPrototypeOf(window.__drive.currentDir)", OF_SLOW = "String(this.getName()) === slow";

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
        Fixtures.Account me = Fixtures.account(url);
        Path jar = serverDir.resolve("Peergos.jar");
        Path zip = AppFromZipTest.zip(Temp.directory("peergos-load-order-zip-").resolve(ZIP), Map.of("dir/in-zip.txt", new byte[64]));
        Fixtures.commands(jar, url, me.name(), me.password(), "mkdir " + SLOW, "cd " + SLOW,
                "put " + Fixtures.patternFile(IN_SLOW, 64).toAbsolutePath(), "put " + zip.toAbsolutePath(),
                "put " + PictureViewerTest.picture("there.png", 40).toAbsolutePath());
        Fixtures.commands(jar, url, me.name(), me.password(),
                "mkdir " + OTHER, "cd " + OTHER, "put " + Fixtures.patternFile(IN_OTHER, 64).toAbsolutePath());
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-load-order-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            String home = Page.currentPath(d);
            Page.waitForInDrive(d, OTHER, 120_000);
            String open = "window.__drive.changePath(arguments[0]);", openZip = "window.__drive.changePath(arguments[0] + '/" + ZIP + "');";

            leftBeforeItAnswers(d, home, FOLDER, "getLatest", OF_SLOW, open);
            System.out.println("  ok   a folder left before it was read doesn't take the drive back when it is");

            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, FOLDER, "getChildrenCapabilities", OF_SLOW, open);
            System.out.println("  ok   nor does its listing, when that comes late");

            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, "window.__drive.context", "getDirectorySharingState", "String(arguments[0]).indexOf(slow) >= 0", open);
            System.out.println("  ok   nor does who it is shared with replace what the folder opened after it says");

            fromSlow(d, home);
            hold(d, "window.__drive.context", "getDirectorySharingState", "String(arguments[0]).indexOf('" + OTHER + "') >= 0", "answer.complete(r)");
            d.script("window.__drive.sharedWithState = {isShared: () => true, hasLink: () => true}; window.__drive.changePath(arguments[0]); return 1;", home + OTHER);
            Page.waitForInDrive(d, IN_OTHER, 60_000);
            Object marks = d.script("return Object.values(window.__drive.shareKinds).join();");
            if (! "".equals(marks))
                throw new AssertionError(IN_OTHER + " is marked as shared by what " + SLOW + ", left before it, says: " + marks);
            d.waitForScript("who " + OTHER + " is shared with to be asked for", "typeof window.__release === 'function'", 60_000);
            d.script("window.__release(); return 1;");
            listed(d);
            System.out.println("  ok   nor does what the folder before it says mark a file as shared");

            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, FOLDER, "getChildren", "this.capTrie.isPresent()", "window.__drive.changePath('');");
            d.script("window.__drive.changePath(''); return 1;");
            Page.waitForInDrive(d, me.name(), 60_000);
            listed(d);
            System.out.println("  ok   nor does the top folder, which is listed another way");

            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, "peergos.shared.user.fs.archive.ZipReader", "openJS", "true", openZip);
            System.out.println("  ok   nor does a zip in it, left before it had opened");

            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, "window.__drive.context", "getByPath", "String(arguments[0]).endsWith('/" + ZIP + "')",
                    "window.__drive.changePath(arguments[0] + '/" + ZIP + "/dir');");
            System.out.println("  ok   nor a folder in the zip, left while the zip was looked for");

            fromSlow(d, home);
            leftBeforeItAnswers(d, home, FOLDER, "mkdir", OF_SLOW, "window.__drive.mkdir('made-late');");
            System.out.println("  ok   nor does a new folder asked for in it, once it is made");

            fromSlow(d, home);
            leftBeforeItAnswers(d, home, FOLDER, "uploadFileJS", OF_SLOW,
                    "window.__drive.uploadEmptyFile('made-late.txt', peergos.shared.user.JavaScriptPoster.emptyArray());");
            System.out.println("  ok   nor a new file");

            String lost = "answer.completeExceptionally(java.lang.Throwable.of(new Error('the connection was lost')))";
            for (String held : List.of("getLatest", "getChildrenCapabilities")) {
                fromHome(d, home, me.name());
                leftBeforeItAnswers(d, home, FOLDER, held, OF_SLOW, open, lost);
            }
            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, "window.__drive.context", "getByPath", "String(arguments[0]).indexOf(slow) >= 0", open,
                    "answer.complete(java.util.Optional.empty())");
            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, "peergos.shared.user.fs.archive.ZipReader", "openJS", "true", openZip, lost);
            System.out.println("  ok   nor does a folder or a zip that couldn't be read, or was gone, take it to its parent");

            fromSlow(d, home);
            Page.openPath(d, home + OTHER, OTHER);
            Page.waitForInDrive(d, IN_OTHER, 60_000);
            listed(d);
            hold(d, FOLDER, "getLatest", OF_SLOW, "answer.complete(r)");
            d.script("const v = window.__drive, file = v.files[0], renamed = peergos.shared.util.Futures.incomplete(); file.rename = () => renamed;"
                    + "window.__fail = () => renamed.completeExceptionally(java.lang.Throwable.of(new Error('that name is taken')));"
                    + "v.selectedFiles = [file]; v.rename(); v.prompt_consumer_func('taken.txt');"
                    + "v.selectedFiles = v.files.slice(); v.deleteFilesMultiSelect(); v.createBlankImageFile(); v.createNewApp();"
                    + "history.back(); return 1;");
            d.waitForScript("Back to ask for the slow folder", "typeof window.__release === 'function'", 60_000);
            // what was still going on in the folder left, a rename, fails, and takes its spinner down
            d.script("window.__fail(); return 1;");
            d.waitForScript("the rename to say that it failed", "window.__drive.showError && ! window.__drive.showSpinner", 20_000);
            listing(d, home + OTHER);
            d.script("window.__drive.showError = false; return 1;");
            d.waitForScript("the files of " + OTHER + " to be out of use after Back to " + SLOW + ", which is still loading, and none ticked or asked about",
                    "(() => { const b = document.querySelector('.card__menu, .table__menu').getBoundingClientRect();"
                    + "return document.elementFromPoint(b.x + b.width / 2, b.y + b.height / 2).closest('.pg-spinner') !== null"
                    + "  && window.__drive.selectedFiles.length === 0"
                    + "  && ! (window.__drive.showPrompt || window.__drive.showNewImageFilePrompt || window.__drive.showNewAppPrompt); })()", 20_000);
            // a move or an upload has the lock that a friend's folder may wait for, until what it asks is answered
            for (String ask : List.of("confirmMove()", "confirmReplaceFile({name: 'there.txt'}, () => {}, () => {})")) {
                d.script("window.__drive." + ask + "; return 1;");
                d.waitForScript("a question to be in reach while " + SLOW + " loads",
                        "(() => { const b = document.querySelector('.pg-dialog .pg-btn--primary'); if (b === null) return false; const r = b.getBoundingClientRect();"
                        + "return b.contains(document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)); })()", 20_000);
                d.click(d.find(".pg-dialog .pg-btn--primary"));
            }
            d.script("window.__release(); return 1;");
            Page.waitForInDrive(d, IN_SLOW, 60_000);
            listed(d);
            System.out.println("  ok   after Back, the files of the folder left can't be used while the other loads, and a question can be answered");

            // by the address of a file in it, as Back does: gone, from a folder, and unreadable, from a zip
            String mute = "answer.completeExceptionally(new peergos.shared.storage.RateLimitException())";
            for (String answer : List.of("answer.complete(r)", mute)) {
                fromSlow(d, home);
                if (answer.equals(mute)) {
                    d.script("window.__drive.changePath(arguments[0]); return 1;", home + SLOW + "/" + ZIP);
                    Page.waitForInDrive(d, "dir", 60_000);
                    listed(d);
                }
                // twice, as the second leaves a drive that shows nothing already
                for (String gone : List.of("gone", "gone-too")) {
                    hold(d, "window.__drive.context", "getByPath", "String(arguments[0]).startsWith('/someone-else/')", answer);
                    address(d, "hex", "/someone-else/" + gone, "in-it.txt");
                    d.waitForScript("a folder of someone else's to be asked for", "typeof window.__release === 'function'", 60_000);
                    d.script("window.__release(); return 1;");
                    d.waitForScript("nothing to be left of the folder before, nor a viewer opened or waiting, where one of someone else's " + (answer.equals(mute) ? "can't be read" : "is gone"),
                            "! document.querySelector('.drive-view > .pg-spinner') && ! document.querySelector('.grid-card, .table__item')"
                            + " && window.__drive.currentDir === null && window.__drive.archive === null && ! window.__drive.showHexViewer && window.__drive.onUpdateCompletion.length === 0", 60_000);
                }
                // nor does a drop here, or a copy whose size was still being counted, trip over there being no folder
                d.script("window.__drive.processFileUpload([new File(['x'], 'dropped.txt')]); window.__drive.checkAvailableSpace(1); return 1;");
            }
            System.out.println("  ok   a folder of someone else's that is gone, or can't be read, leaves no spinner and nothing of the folder before");

            fromSlow(d, home);
            address(d, "Gallery", home + SLOW, "gone.png");
            d.waitForScript("no other picture to be shown for one that is gone", "! document.querySelector('.pg-gallery')", 20_000);
            Page.openPath(d, home + OTHER, OTHER);
            Page.waitForInDrive(d, IN_OTHER, 60_000);
            listed(d);
            address(d, "Gallery", home + OTHER, IN_OTHER);
            d.waitForScript("no pictures to be shown where there are none", "! document.querySelector('.pg-gallery')", 20_000);
            fromSlow(d, home);
            System.out.println("  ok   the address of a picture that is gone, or of a file that is none, opens nothing, and the drive goes on");

            Page.openPath(d, home + OTHER, OTHER);
            Page.waitForInDrive(d, IN_OTHER, 60_000);
            listed(d);
            hold(d, FOLDER, "getLatest", OF_SLOW, "answer.complete(r)");
            d.script("window.__drive.changePath(arguments[0]); return 1;", home + SLOW);
            d.waitForScript(SLOW + " to be asked for", "typeof window.__release === 'function'", 60_000);
            address(d, "hex", home + SLOW, IN_SLOW);
            d.script("window.__release(); return 1;");
            d.waitForScript(IN_SLOW + ", asked for while its folder was loading, to be shown", "window.__drive.showHexViewer && window.__drive.viewerFile !== null", 60_000);
            d.script("window.__drive.closeApps(); return 1;");
            // so it does when its folder was left with its rows still loading, and is back before the other one has answered
            fromSlow(d, home);
            hold(d, FOLDER, "getChildrenFromCaps", OF_SLOW, "answer.complete(r)");
            d.script("window.__drive.updateCurrentDir(); return 1;");
            d.waitForScript("rows that stay as they are", "typeof window.__release === 'function'", 60_000);
            hold(d, FOLDER, "getLatest", "String(this.getName()) === '" + OTHER + "'", "answer.complete(r)");
            address(d, "Drive", home + OTHER, "");
            address(d, "hex", home + SLOW, IN_SLOW);
            d.waitForScript(IN_SLOW + ", asked for as its folder's rows were still loading, to be shown", "window.__drive.showHexViewer && window.__drive.viewerFile !== null", 60_000);
            d.script("window.__drive.closeApps(); return 1;");
            System.out.println("  ok   a file asked for before its folder is listed, as by Forward twice, opens once it is");

            fromHome(d, home, me.name());
            leftBeforeItAnswers(d, home, FOLDER, "getLatest", OF_SLOW, "window.__drive.openFileOrDir('hex', arguments[0], {filename: '" + IN_OTHER + "'});");
            if (! Boolean.TRUE.equals(d.script("return window.__drive.viewerFile === null;")))
                throw new AssertionError("A file asked for in " + SLOW + ", which was left before it was listed, opened the one of that name in " + OTHER);
            System.out.println("  ok   and doesn't open over the next folder, where its own was left before that");

            fromHome(d, home, me.name());
            listed(d);
            hold(d, FOLDER, "getChildrenCapabilities", "true", lost);
            d.script("window.__went = false; window.__drive.updateCurrentDirectory(null, () => { window.__went = true; }); return 1;");
            d.waitForScript(home + " to be asked for again", "typeof window.__release === 'function'", 60_000);
            d.script("window.__release(); return 1;");
            d.waitForScript("what waited for " + home + " to go on, though it couldn't be read again", "window.__went", 60_000);
            if (! Page.driveListing(d).contains(SLOW))
                throw new AssertionError(home + " couldn't be read again, and lists " + Page.driveListing(d));
            String go = "window.__went = false; window.__drive.changePath(arguments[0]);"
                    + "window.__drive.updateCurrentDirectory(null, () => { window.__went = true; }); return 1;";
            fromSlow(d, home);
            hold(d, "peergos.shared.user.fs.archive.ZipReader", "openJS", "true", lost);
            d.script(go, home + SLOW + "/" + ZIP);
            d.waitForScript("the zip to be read", "typeof window.__release === 'function'", 60_000);
            d.script("window.__release(); return 1;");
            d.waitForScript("what waited for a zip to go on, though it couldn't be read", "window.__went", 60_000);
            fromSlow(d, home);
            d.script("window.__drive.changePath(arguments[0]); return 1;", home + SLOW + "/" + ZIP);
            Page.waitForInDrive(d, "dir", 60_000);
            d.script(go, home + SLOW + "/" + ZIP + "/gone");
            d.waitForScript("what waited for a folder in a zip to go on, though it was gone", "window.__went", 60_000);
            System.out.println("  ok   a folder that can't be read again keeps its files, and what waited for it, or for a zip, goes on");

            fromSlow(d, home);
            d.script("window.__drive.buildNewAppSkeleton('App " + RUN + "', []); return 1;");
            Page.waitForInDrive(d, "app" + RUN, 60_000);
            listed(d);
            Object error = d.script("return window.__drive.showError ? window.__drive.errorBody : '';");
            if (! "".equals(error))
                throw new AssertionError("A new app was made and is listed, and the drive says: " + error);
            System.out.println("  ok   a new app is listed, without an error");

            // last, as the file has another name after it; a row that is filled in has a rename of its own
            fromSlow(d, home);
            String row = "window.__drive.files.find(f => f.getName() === '" + IN_SLOW + "')";
            leftBeforeItAnswers(d, home, row, "rename", "true", "window.__drive.selectedFiles = [" + row + "]; window.__drive.rename();"
                    + " window.__drive.prompt_consumer_func('renamed-late.txt'); window.__drive.showPrompt = false;");
            System.out.println("  ok   nor a rename");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    static void fromHome(WebDriver d, String home, String name) {
        Page.openPath(d, home, name);
        Page.waitForInDrive(d, SLOW, 60_000);
    }

    static void fromSlow(WebDriver d, String home) {
        Page.openPath(d, home + SLOW, SLOW);
        Page.waitForInDrive(d, IN_SLOW, 60_000);
        listed(d);
    }

    /** Every row filled in, which comes after who the folder is shared with */
    static void listed(WebDriver d) {
        d.waitForScript("the folder's rows to be filled in",
                "window.__drive.files.length > 0 && window.__drive.files.every(f => ! f.isWrapper) && ! window.__drive.showSpinner && ! window.__drive.opening", 60_000);
    }

    /** A listing asked for now answers after any that was asked for before it. */
    static void listing(WebDriver d, String path) {
        d.script("window.__listed = false; const ctx = window.__drive.context;"
                + "ctx.getByPath(arguments[0]).thenApply(o => o.get().getChildren(ctx.crypto.hasher, ctx.network)"
                + "  .thenApply(kids => { window.__listed = true; return true; })); return 1;", path);
        d.waitForScript("a listing of " + path, "window.__listed === true", 60_000);
    }

    /** Goes to a file's address, as Back and Forward do, and returns once the page shows what that leads to. */
    static void address(WebDriver d, String app, String path, String name) {
        d.script("window.__taken = false; window.addEventListener('hashchange', () => setTimeout(() => { window.__taken = true; }), {once: true});"
                + "window.__drive.openFileOrDir(arguments[0], arguments[1], {filename: arguments[2]}); return 1;", app, path, name);
        d.waitForScript("the address of " + name + " to be taken in", "window.__taken", 20_000);
    }

    /** Holds back the slow folder's next call of one method, until window.__release() gives it the answer. */
    static void hold(WebDriver d, String where, String held, String ofSlow, String answer) {
        d.script("const held = arguments[0], slow = arguments[1], target = " + where + ", real = target[held];"
                + "window.__release = null; window.__landed = false;"
                + "target[held] = function() {"
                + "  if (! (" + ofSlow + ")) return real.apply(this, arguments);"
                + "  target[held] = real;"
                + "  const answer = peergos.shared.util.Futures.incomplete(), self = this, args = arguments;"
                + "  window.__release = () => real.apply(self, args).thenApply(r => {"
                + "    " + answer + "; window.__landed = true; return true; });"
                + "  return answer; }; return 1;", held, SLOW);
    }

    static void leftBeforeItAnswers(WebDriver d, String home, String where, String held, String ofSlow, String ask) {
        leftBeforeItAnswers(d, home, where, held, ofSlow, ask, "answer.complete(r)");
    }

    /** Holds back the slow folder's call of one method, asks for what makes it, opens the other folder, lets
     *  the held call answer, and looks at what the drive shows. */
    static void leftBeforeItAnswers(WebDriver d, String home, String where, String held, String ofSlow, String ask, String answer) {
        hold(d, where, held, ofSlow, answer);
        d.script(ask + " return 1;", home + SLOW);
        d.waitForScript("the slow folder's " + held + " to be asked for", "typeof window.__release === 'function'", 60_000);
        Page.openPath(d, home + OTHER, OTHER);
        Page.waitForInDrive(d, IN_OTHER, 60_000);
        listed(d);
        d.script("window.__shared = window.__drive.sharedWithState; window.__release(); return 1;");
        d.waitForScript("the slow folder's " + held + " to answer", "window.__landed === true", 60_000);
        listing(d, home + SLOW);

        Object in = d.script("return String(window.__drive.currentDir.getName());");
        List<String> listing = Page.driveListing(d);
        boolean spinner = Boolean.TRUE.equals(d.script("return window.__drive.showSpinner || window.__drive.opening === true;"));
        boolean zip = Boolean.TRUE.equals(d.script("return window.__drive.archive != null;"));
        boolean shared = Boolean.TRUE.equals(d.script("return window.__drive.sharedWithState !== window.__shared;"));
        if (! OTHER.equals(in) || ! listing.equals(List.of(IN_OTHER)) || spinner || zip || shared)
            throw new AssertionError("With " + Page.currentPath(d) + " in its trail, and " + SLOW + "'s " + held
                    + " answering late, the drive is in " + in + " and lists " + listing
                    + (spinner ? ", behind its spinner" : "") + (zip ? ", inside the zip" : "")
                    + (shared ? ", and says who the folder it left is shared with" : ""));
    }
}
