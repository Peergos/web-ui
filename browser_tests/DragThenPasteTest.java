import java.nio.file.*;
import java.util.*;

/** A file cut, another dragged and let go nowhere, then Paste.
 *
 *  A drag used the clipboard for what it carried, so it replaced the file that was cut, and
 *  with an entry that had no path: Paste then threw, left the spinner up for good, and moved
 *  nothing. A drag now carries its own, and the cut file is what Paste moves.
 *
 *  Then files pasted, alone and as a selection, and dropped, onto a folder whose row is still filling
 *  in. That did the same: the row stands in for a folder, and nothing can be moved into it. And onto
 *  one that another device has deleted, which has to be said.
 *
 *  The header's Paste is for the folder on screen, whatever menu was opened and left before it, and the
 *  one in a folder's menu for that folder, though the listing was read again since. A menu whose file is
 *  not in the listing any more closes. And a selection on its way goes on when an empty folder is opened,
 *  or a row can't be read, and from where it stopped; a copy that stopped is all of them again elsewhere.
 *
 *  Usage: java -cp ../server/Peergos.jar DragThenPasteTest.java [engine] [url]
 */
public class DragThenPasteTest {
    static Fixtures.Account me;
    static final String RUN = Long.toString(System.currentTimeMillis() % 1_000_000);
    static final String FOLDER = "drag-paste-" + RUN, INTO = "into", EMPTY = "empty";
    static final String CUT = "cut-" + RUN + ".txt", DRAGGED = "dragged-" + RUN + ".txt";
    static final List<String> LATER = List.of("later-1.txt", "later-2.txt", "later-3.txt", "later-4.txt", "later-5.txt");
    // the next call of a method fails, as when the connection is lost
    static final String FAIL_ONCE = "const failOnce = (of, call) => { const real = of[call]; of[call] = () => { of[call] = real;"
            + " const lost = peergos.shared.util.Futures.incomplete(); lost.completeExceptionally(java.lang.Throwable.of(new Error('the connection was lost')));"
            + " return lost; }; };";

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
        me = Fixtures.account(url);
        List<String> files = new ArrayList<>(List.of("mkdir " + FOLDER, "cd " + FOLDER, "mkdir " + INTO, "mkdir " + EMPTY));
        files.addAll(List.of("put " + Fixtures.patternFile(CUT, 64).toAbsolutePath(),
                "put " + Fixtures.patternFile(DRAGGED, 64).toAbsolutePath()));
        for (String name : LATER)
            files.add("put " + Fixtures.patternFile(name, 64).toAbsolutePath());
        Fixtures.commands(serverDir.resolve("Peergos.jar"), url, me.name(), me.password(), files.toArray(new String[0]));
        String folder = "/" + me.name() + "/" + FOLDER, into = folder + "/" + INTO;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-drag-paste-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            Page.openPath(d, folder, FOLDER);
            Page.waitForInDrive(d, DRAGGED, 120_000);
            d.script("if (!window.__drive.isGrid) window.__drive.switchView(); return 1;");
            Page.select(d, CUT);
            Object held = d.script("const vm = window.__drive; vm.cut(); vm.selectedFiles = [];"
                    + "return vm.clipboard && vm.clipboard.op === 'cut' && vm.clipboard.fileTreeNode"
                    + "  ? String(vm.clipboard.fileTreeNode.getFileProperties().name) : null;");
            if (! CUT.equals(held))
                throw new AssertionError("The cut took nothing: the clipboard holds " + held + " with " + state(d));
            // picked up and let go over nothing: a drag start and its end, with no drop between
            Object dragged = d.script("const vm = window.__drive;"
                    + "const i = vm.sortedFiles.findIndex(f => f.getFileProperties().name === arguments[0]);"
                    + "const card = document.querySelector('figure[draggable][id=\"' + i + '\"]');"
                    + "if (!card) return 'no card for ' + arguments[0];"
                    + "const dt = new DataTransfer();"
                    + "card.dispatchEvent(new DragEvent('dragstart', {bubbles: true, cancelable: true, dataTransfer: dt}));"
                    + "card.dispatchEvent(new DragEvent('dragend', {bubbles: true, dataTransfer: dt}));"
                    + "return 'dragged';", DRAGGED);
            if (! "dragged".equals(String.valueOf(dragged)))
                throw new IllegalStateException("Could not drag " + DRAGGED + ": " + dragged);
            Page.openPath(d, into, INTO);
            Object pasted = d.script("try { window.__drive.paste(); return 'pasted'; } catch (e) { return 'threw: ' + e; }");
            if (! "pasted".equals(String.valueOf(pasted)))
                throw new AssertionError("Paste after a drag that went nowhere " + pasted
                        + (Boolean.TRUE.equals(d.scriptQuiet("return window.__drive.showSpinner")) ? ", with the spinner left up" : ""));
            long end = System.currentTimeMillis() + 120_000;
            while (System.currentTimeMillis() < end && ! namesIn(d, into).contains(CUT) && ! Page.errorShown(d))
                WebDriver.sleep(500);
            List<String> inside = namesIn(d, into), beside = namesIn(d, folder);
            if (! inside.contains(CUT))
                throw new AssertionError("Paste after a drag that went nowhere did not move the cut file: "
                        + into + " holds " + inside + ", " + folder + " holds " + beside
                        + (Page.errorShown(d) ? ", the page says " + Page.errorText(d) : "") + ", " + state(d));
            if (! beside.contains(DRAGGED) || inside.contains(DRAGGED))
                throw new AssertionError("The file only dragged moved: " + folder + " holds " + beside + ", " + into + " " + inside);
            System.out.println("  ok   the cut file moved, the dragged one stayed: " + inside);
            d.waitForScript("the spinner to come down", "!window.__drive.showSpinner", 30_000);

            // --- dropped on a folder: the drop takes what the drag carried --------------------------
            // with no dragend after it, as when the move re-renders the card the drag started from
            Page.openPath(d, folder, FOLDER);
            Page.waitForInDrive(d, DRAGGED, 60_000);
            d.script("if (!window.__drive.isGrid) window.__drive.switchView(); return 1;");
            WebDriver.sleep(1000);
            Object dropped = d.script("const vm = window.__drive;"
                    + "const card = n => document.querySelector('figure[draggable][id=\"'"
                    + "  + vm.sortedFiles.findIndex(f => f.getFileProperties().name === n) + '\"]');"
                    + "const from = card(arguments[0]), to = card(arguments[1]);"
                    + "if (!from || !to) return 'no cards';"
                    + "const dt = new DataTransfer();"
                    + "from.dispatchEvent(new DragEvent('dragstart', {bubbles: true, cancelable: true, dataTransfer: dt}));"
                    + "to.dispatchEvent(new DragEvent('drop', {bubbles: true, cancelable: true, dataTransfer: dt}));"
                    + "return vm.dragged == null ? 'taken' : 'still carried';", DRAGGED, INTO);
            if (! "taken".equals(String.valueOf(dropped)))
                throw new AssertionError("After a drop on a folder, the drag is " + dropped
                        + ": a later drop of anything else onto a folder would move that file again");
            d.waitUntil(DRAGGED + " to arrive in " + INTO, () -> namesIn(d, into).contains(DRAGGED), 60_000);
            System.out.println("  ok   dropped on a folder, it moved there and the drop let go of it");

            // --- onto a folder whose row is still filling in ----------------------------------------
            String rows = "const vm = window.__drive, row = n => vm.files.find(f => f.getName() === n), into = row(arguments[0]);";
            openStillFilling(d, into, folder);
            // pressed again while the folder is looked up, Paste has nothing left to move; and what is cut by then waits for a Paste of its own
            d.script(rows + "vm.selectedFiles = [row(arguments[1])]; vm.cut(); vm.selectedFiles = [into]; vm.paste(); vm.paste();"
                    + "vm.selectedFiles = [row(arguments[2])]; vm.cut(); return 1;", INTO, LATER.get(0), LATER.get(4));
            arrived(d, into, "pasted onto a folder still filling in", LATER.subList(0, 1));
            stillCut(d, into, "clipboard", LATER.get(4));
            openStillFilling(d, into, folder);
            if (! Boolean.TRUE.equals(d.script(rows + "vm.selectedFiles = [row(arguments[1]), row(arguments[2])]; vm.cutMultiSelect();"
                    + "vm.multiSelectTargetFolder = into; vm.viewPasteMenu = true; vm.pasteMultiSelect();"
                    + "vm.selectedFiles = [row(arguments[3])]; vm.cutMultiSelect();"
                    + "return vm.showSpinner && ! vm.viewPasteMenu;", INTO, LATER.get(1), LATER.get(2), LATER.get(4))))
                throw new AssertionError("Paste can be pressed again while the folder is looked up: " + state(d));
            arrived(d, into, "pasted as a selection onto a folder still filling in", LATER.subList(1, 3));
            stillCut(d, into, "clipboardMultiSelect", LATER.get(4));
            openStillFilling(d, into, folder);
            d.script(rows + "const card = f => document.querySelector('figure[draggable][id=\"' + vm.sortedFiles.indexOf(f) + '\"]'), dt = new DataTransfer();"
                    + "card(row(arguments[1])).dispatchEvent(new DragEvent('dragstart', {bubbles: true, cancelable: true, dataTransfer: dt}));"
                    + "card(into).dispatchEvent(new DragEvent('drop', {bubbles: true, cancelable: true, dataTransfer: dt})); return 1;",
                    INTO, LATER.get(3));
            arrived(d, into, "dropped onto a folder still filling in", LATER.subList(3, 4));
            System.out.println("  ok   a folder whose row is still filling in takes what is pasted and dropped on it");

            // --- the header's Paste, after the menu of a folder or of a file was opened and left ----
            String left = LATER.get(4), filled = "window.__drive.files.length > 0 && window.__drive.files.every(f => ! f.isWrapper)";
            for (String row : List.of(INTO, left))
                for (List<String> cut : row.equals(INTO) ? List.of(List.of(CUT), LATER.subList(0, 2)) : List.of(List.of(DRAGGED), LATER.subList(2, 4))) {
                    Page.openPath(d, into, INTO);
                    Page.waitForInDrive(d, cut.get(0), 60_000);
                    d.waitForScript("the rows of " + INTO + " to fill in", filled, 60_000);
                    d.script("const vm = window.__drive; vm.selectedFiles = vm.files.filter(f => arguments[0].includes(f.getName()));"
                            + "vm.clipboard = {}; vm.clipboardMultiSelect = null; if (arguments[0].length > 1) vm.cutMultiSelect(); else vm.cut(); return 1;", cut);
                    if (cut.size() == 1 && ! Boolean.FALSE.equals(d.script("return window.__drive.isPasteOptionAvailable;")))
                        throw new AssertionError("The header offers to paste " + cut + " where it was cut: " + state(d));
                    Page.openPath(d, folder, FOLDER);
                    Page.waitForInDrive(d, INTO, 60_000);
                    d.waitForScript("the rows of " + FOLDER + " to fill in", filled, 60_000);
                    openMenu(d, row);
                    d.script("document.activeElement.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true})); return 1;");
                    d.waitForScript("the menu to close", "! window.__drive.viewMenu && ! window.__drive.viewPasteMenu", 20_000);
                    if (! Boolean.TRUE.equals(d.script("return window.__drive.isPasteOptionAvailable;")))
                        throw new AssertionError("The menu of " + row + " opened and left, the header offers no Paste for " + cut + ": " + state(d));
                    d.script("window.__drive.pasteToFolder(); return 1;");
                    arrived(d, folder, "pasted from the header, the menu of " + row + " opened and left before it", cut);
                }
            System.out.println("  ok   the header's Paste goes into the folder on screen");

            // --- a folder's menu open while the listing is read again, as an upload's end does, and on Back ---
            d.waitForScript("the rows of " + FOLDER + " to fill in", filled, 60_000);
            d.script(rows + "vm.selectedFiles = [row(arguments[1])]; vm.clipboardMultiSelect = null; vm.cut(); return 1;", INTO, CUT);
            openMenu(d, INTO);
            d.script("window.__read = window.__drive.files; window.__drive.updateCurrentDir(); return 1;");
            d.waitForScript(FOLDER + " to be read again", "window.__drive.files !== window.__read && " + filled, 60_000);
            d.script("document.querySelector('#paste-file').click(); return 1;");
            arrived(d, into, "pasted from a menu open while the listing was read again", List.of(CUT));
            for (String cut : List.of("", "vm.selectedFiles = vm.files.filter(f => ! f.isDirectory()); vm.cutMultiSelect();")) {
                Page.openPath(d, folder, FOLDER);
                Page.waitForInDrive(d, INTO, 60_000);
                d.waitForScript("the rows of " + FOLDER + " to fill in", filled, 60_000);
                d.script("const vm = window.__drive; " + cut + " return 1;");
                openMenu(d, INTO);
                d.script("history.back(); return 1;");
                d.waitForScript("Back to " + INTO + " to close the menu", "window.__drive.currentDir.getName() === '" + INTO + "' && ! document.querySelector('.drive-menu')", 60_000);
            }
            System.out.println("  ok   a folder's menu stays with it when the listing is read again, and closes on Back");

            // --- a selection on its way: an empty folder opened, a stop at the second file, Paste again ---
            List<String> three = LATER.subList(0, 3);
            Page.openPath(d, folder + "/" + EMPTY, EMPTY);
            Page.openPath(d, folder, FOLDER);
            Page.waitForInDrive(d, INTO, 60_000);
            d.waitForScript("the rows of " + FOLDER + " to fill in", filled, 60_000);
            d.script(rows + FAIL_ONCE + "vm.pickFromList(vm.files.filter(f => arguments[1].includes(f.getName()))); vm.cutMultiSelect();"
                    + "failOnce(vm.clipboardMultiSelect.fileTreeNodes[1], 'getLatest');"
                    + "vm.multiSelectTargetFolder = into; vm.pasteMultiSelect(); history.back(); return 1;", INTO, three);
            d.waitForScript("the drive to say that the second file was not moved", "window.__drive.showError && ! window.__drive.showSpinner", 60_000);
            if (! Boolean.TRUE.equals(d.script("return window.__drive.currentDir.getName() === arguments[0] && window.__drive.selectedFiles.length === 0;", EMPTY)))
                throw new AssertionError("What was ticked in " + folder + " is still ticked in an empty folder: " + state(d));
            d.script("window.__drive.showError = false; window.__drive.pasteMultiSelect(); return 1;");
            arrived(d, into, "pasted, stopped at the second and pasted again", three);
            System.out.println("  ok   a selection goes on in an empty folder, and from where it stopped");

            // --- a copy that stopped at the second file, and Paste again in that folder, then in another ---
            for (String next : List.of(folder + "/" + EMPTY, folder)) {
                Page.openPath(d, into, INTO);
                Page.waitForInDrive(d, three.get(0), 60_000);
                d.waitForScript("the rows of " + INTO + " to fill in", filled, 60_000);
                d.script("const vm = window.__drive;" + FAIL_ONCE + "vm.pickFromList(vm.files.filter(f => arguments[0].includes(f.getName()))); vm.copyMultiSelect();"
                        + "failOnce(vm.clipboardMultiSelect.fileTreeNodes[1], 'copyTo'); return 1;", three);
                Page.openPath(d, folder + "/" + EMPTY, EMPTY);
                d.script("window.__drive.pasteToFolder(); return 1;");
                d.waitForScript("the drive to say that the second file was not copied", "window.__drive.showError && ! window.__drive.showSpinner", 60_000);
                d.script("window.__drive.showError = false; return 1;");
                Page.openPath(d, next, next.equals(folder) ? FOLDER : EMPTY);
                d.script("window.__drive.pasteToFolder(); return 1;");
                arrived(d, next, "copied into " + EMPTY + ", stopped at the second and pasted again", three);
                if (! next.equals(folder) && namesIn(d, next).size() != three.size())
                    throw new AssertionError("Pasted again where it stopped, a copy began anew: " + namesIn(d, next));
            }
            System.out.println("  ok   a copy goes on from where it stopped, and another folder gets all of it");

            // --- a selection on its way, while the rows of the folder on screen can't be read ---------
            List<String> two = LATER.subList(3, 5);
            d.waitForScript("the rows of " + FOLDER + " to fill in", filled, 60_000);
            d.script(rows + FAIL_ONCE + "vm.pickFromList(vm.files.filter(f => arguments[1].includes(f.getName()))); vm.copyMultiSelect();"
                    + "failOnce(Object.getPrototypeOf(vm.currentDir), 'getChildrenFromCaps');"
                    + "vm.multiSelectTargetFolder = into; vm.pasteMultiSelect(); return 1;", INTO, two);
            arrived(d, into, "pasted while the rows of " + FOLDER + " couldn't be read", two);
            System.out.println("  ok   a selection goes on when the rows of the folder on screen can't be read");

            // --- a menu opened after Back, before that folder answers, on a name that is in it, too ---
            Page.openPath(d, into, INTO);
            Page.openPath(d, folder, FOLDER);
            Page.waitForInDrive(d, INTO, 60_000);
            d.waitForScript("the rows of " + FOLDER + " to fill in", filled, 60_000);
            d.script("const t = Object.getPrototypeOf(window.__drive.currentDir), real = t.getChildrenCapabilities;"
                    + "t.getChildrenCapabilities = function(...args) { t.getChildrenCapabilities = real; const answer = peergos.shared.util.Futures.incomplete();"
                    + "  window.__answer = () => real.apply(this, args).thenApply(caps => answer.complete(caps)); return answer; }; history.back(); return 1;");
            d.waitForScript(INTO + " to be asked for", "typeof window.__answer === 'function'", 60_000);
            openMenu(d, three.get(0));
            d.script("window.__answer(); return 1;");
            d.waitForScript("the menu of a file in " + FOLDER + " to close when " + INTO + ", which has one of that name, is shown",
                    "window.__drive.files.some(f => f.getName() === '" + CUT + "') && " + filled + " && ! document.querySelector('.drive-menu')", 60_000);
            System.out.println("  ok   a menu opened before Back answers doesn't go to a file of the same name");

            // --- onto a folder another device has deleted -------------------------------------------
            Page.openPath(d, folder, FOLDER);
            Page.waitForInDrive(d, left, 60_000);
            d.waitForScript("the rows of " + FOLDER + " to fill in", filled, 60_000);
            openMenu(d, INTO);
            d.script(rows + "window.__into = into; into.remove(vm.currentDir, peergos.client.PathUtils.toPath(vm.path, arguments[0]), vm.context)"
                    + ".thenApply(() => { window.__gone = true; vm.updateCurrentDir(); }); return 1;", INTO);
            d.waitForScript(INTO + " to be deleted, and its menu to close", "window.__gone && ! document.querySelector('.drive-menu')", 60_000);
            for (String paste : List.of("vm.cut(); vm.selectedFiles = [window.__into]; vm.paste();",
                    "vm.cutMultiSelect(); vm.multiSelectTargetFolder = window.__into; vm.pasteMultiSelect();",
                    "vm.copyMultiSelect(); vm.multiSelectTargetFolder = window.__into; vm.pasteMultiSelect();")) {
                d.script("const vm = window.__drive; vm.showError = false; vm.selectedFiles = vm.files.filter(f => f.getName() === arguments[0]);"
                        + paste + " return 1;", left);
                d.waitForScript("the drive to say why nothing went into a folder that is gone: " + paste,
                        "window.__drive.showError && window.__drive.errorBody && ! window.__drive.showSpinner && " + filled, 60_000);
            }
            System.out.println("  ok   a folder deleted elsewhere: a paste onto it says so");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** Opens the folder from the one in it, with that one's row held as it is before it fills in. */
    static void openStillFilling(WebDriver d, String into, String folder) {
        Page.openPath(d, into, INTO);
        String filled = "window.__drive.files.length > 0 && ! window.__drive.showSpinner && window.__drive.files.every(f => ! f.isWrapper)";
        d.waitForScript("the rows of " + INTO + " to fill in", filled, 60_000);
        d.script("const t = Object.getPrototypeOf(window.__drive.currentDir), real = t.getChildrenFromCaps;"
                + "t.getChildrenFromCaps = () => { t.getChildrenFromCaps = real; return peergos.shared.util.Futures.incomplete(); }; return 1;");
        Page.openPath(d, folder, FOLDER);
        Page.waitForInDrive(d, INTO, 60_000);
        d.script("window.__drive.files.filter(f => ! f.isDirectory()).forEach(f => f.getFile()); return 1;");
        d.waitForScript("the files' rows to fill in", "window.__drive.files.every(f => f.isWrapper === f.isDirectory())", 60_000);
    }

    static void openMenu(WebDriver d, String name) {
        d.script("[...document.querySelectorAll('.grid-card')].find(c => c.querySelector('.card__name').textContent.trim() === arguments[0])"
                + ".querySelector('.card__menu').click(); return 1;", name);
        d.waitForScript("the menu of " + name + ", with the focus in it", "document.activeElement.closest('.drive-menu')", 20_000);
    }

    static void arrived(WebDriver d, String into, String how, List<String> names) {
        long end = System.currentTimeMillis() + 60_000;
        while (! namesIn(d, into).containsAll(names) || Boolean.TRUE.equals(d.script("return window.__drive.showSpinner;"))) {
            if (System.currentTimeMillis() > end)
                throw new AssertionError(names + " " + how + ": " + into + " holds " + namesIn(d, into) + ", " + state(d));
            WebDriver.sleep(500);
        }
    }

    /** Cut while the folder of an earlier paste was looked up: not moved by it, and still there to paste. */
    static void stillCut(WebDriver d, String into, String clipboard, String name) {
        Object held = d.script("const c = window.__drive[arguments[0]]; return c.op + ' ' + (c.fileTreeNodes || [c.fileTreeNode]).map(f => f.getName()).join();", clipboard);
        if (! ("cut " + name).equals(held) || namesIn(d, into).contains(name))
            throw new AssertionError("Cut after that Paste, " + name + " should wait for its own: the clipboard holds " + held
                    + ", " + into + " holds " + namesIn(d, into));
    }

    /** The drive's state that bears on a paste, for a failure to say what it found. */
    static String state(WebDriver d) {
        return String.valueOf(d.scriptQuiet("const vm = window.__drive; return JSON.stringify({"
                + "clipboard: vm.clipboard == null ? null : {op: vm.clipboard.op, path: vm.clipboard.path,"
                + "  name: vm.clipboard.fileTreeNode == null ? null : String(vm.clipboard.fileTreeNode.getFileProperties().name),"
                + "  standIn: vm.clipboard.fileTreeNode == null ? null : vm.clipboard.fileTreeNode.isWrapper === true},"
                + "confirm: vm.showConfirm, spinner: vm.showSpinner, selected: vm.selectedFiles.length,"
                + "dragged: vm.dragged != null, path: vm.getPath, error: vm.showError ? vm.errorBody : null})"))
                + " toasts " + Page.inFlight(d);
    }

    /** What a folder holds now, read from the store rather than from the view. */
    static List<String> namesIn(WebDriver d, String path) {
        d.script("window.__names = null; const ctx = window.__drive.context;"
                + "ctx.getByPath(arguments[0]).thenApply(o => o.get().getChildren(ctx.crypto.hasher, ctx.network)"
                + "  .thenApply(kids => { window.__names = kids.toArray([]).map(f => String(f.getName())); }))"
                + ".exceptionally(t => { window.__names = ['error: ' + t]; });", path);
        d.waitForScript("a listing of " + path, "window.__names !== null", 60_000);
        List<String> names = new ArrayList<>();
        for (Object name : (List<?>) d.script("return window.__names;"))
            names.add(String.valueOf(name));
        return names;
    }
}
