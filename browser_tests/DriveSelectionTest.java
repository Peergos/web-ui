import java.nio.file.*;
import java.util.*;

/** Picking files with a mouse and keyboard as other file managers do: a box drawn around them, Ctrl and Shift clicks, the
 *  keys, a right click, and a drag that takes all that is picked.
 *
 *  Every click, key and box here is real input, which is what these are about: the click a box ends in, the focus a press
 *  moves and the text a Shift click marks only come from the browser. A drag onto a folder is dispatched, as no driver
 *  does one in every browser.
 *
 *  Usage: java -cp ../server/Peergos.jar DriveSelectionTest.java [engine] [url]
 */
public class DriveSelectionTest {
    // Command on a Mac, where Control and a click is a right click
    static final String MOD = AuthFormsTest.MOD;
    static final String SHIFT = key(0xE008), ALT = key(0xE00A), META = key(0xE03D), ESCAPE = key(0xE00C), ENTER = key(0xE007), SPACE = " ",
            END = key(0xE010), HOME = key(0xE011), LEFT = key(0xE012), UP = key(0xE013), RIGHT = key(0xE014), DOWN = key(0xE015),
            DELETE = key(0xE017), F2 = key(0xE032);
    static final String FOLDER = "selecting", INTO = "into", ALL = "into s1 s2 s3 s4 s5 s6 s7 s8 s9";
    static String engine;

    static String key(int codePoint) {
        return "" + (char) codePoint;
    }

    public static void main(String[] args) throws Exception {
        run(args);
        System.out.println("PASS");
    }

    public static void run(String[] args) throws Exception {
        engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        Fixtures.Account me = Fixtures.account(url);
        List<String> commands = new ArrayList<>(List.of("mkdir " + FOLDER, "cd " + FOLDER, "mkdir " + INTO));
        for (int i = 1; i <= 9; i++)
            commands.add("put " + Fixtures.patternFile("s" + i + ".bin", 64).toAbsolutePath());
        Fixtures.commands(serverDir.resolve("Peergos.jar"), url, me.name(), me.password(), commands.toArray(new String[0]));
        String folder = "/" + me.name() + "/" + FOLDER;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-selecting-"), headless)) {
            d.setWindowRect(1280, 900);
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            open(d, folder, FOLDER);
            // files are only counted, as what opens them is not what this is about
            d.script("const v = window.__drive; window.__opened = []; v.openFile = () => { window.__opened.push(v.selectedFiles[0].getName()); }; return 1;");

            show(d, true);
            box(d);
            clicks(d, false);
            keys(d, false);
            rightClick(d);
            show(d, false);
            clicks(d, true);
            keys(d, true);
            show(d, true);
            copyAndCut(d, folder);
            dragOfSeveral(d, folder);
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** The grid or the list, once it is there. */
    private static void show(WebDriver d, boolean grid) {
        d.script("const v = window.__drive; if (v.isGrid != arguments[0]) v.switchView(); return 1;", grid);
        d.waitForScript(grid ? "the grid" : "the list", "document.querySelectorAll('" + (grid ? ".grid-card" : ".table__item") + "').length === 10", 30_000);
        settle();
    }

    /** A press between the files that travels picks what the box touches, and the click it ends in doesn't clear that. */
    private static void box(WebDriver d) {
        int columns = columns(d);
        String row = names(0, columns), first = names(0, 2);
        drawTo(d, spot(d, 0), picture(d, 1));
        d.waitForScript("a box", "! document.querySelector('.drive-box').hidden", 5_000);
        expect(d, first, "the files the box touches, while it is drawn");
        if (bar(d))
            throw new AssertionError("The selection bar came up while the box was drawn, and moved the files under the pointer");
        letGo(d);
        expect(d, first, "the files of the box once it is let go");
        if (! bar(d) || ! Boolean.TRUE.equals(d.script("return document.querySelector('.drive-box').hidden")))
            throw new AssertionError("After a box, it should be gone and the selection bar up");
        System.out.println("  ok   a box picks the files it touches");

        // with Ctrl it adds, without it starts anew, and Escape puts back what was
        held(d, MOD, mouse(spot(d, columns), SidebarEditTest.press(0), to(picture(d, columns), 300), SidebarEditTest.release(0)));
        expect(d, first + " " + names(columns, columns + 1), "a second box, with Ctrl");
        click(d, SHIFT, middle(d, columns + 2));
        expect(d, first + " " + names(columns, columns + 3), "then a click with Shift two files further on");
        drawTo(d, spot(d, 0), picture(d, columns - 1));
        letGo(d);
        expect(d, row, "a box over the first row, without Ctrl");
        drawTo(d, spot(d, columns), picture(d, columns + 1));
        expect(d, names(columns, columns + 2), "the box over the second row");
        press(d, null, ESCAPE);
        letGo(d);
        expect(d, row, "what was picked before a box that Escape ended");
        click(d, MOD, spot(d, 0));
        expect(d, row, "a click with Ctrl that missed the files");
        click(d, null, spot(d, 0));
        expect(d, "", "nothing after a click between the files");
        System.out.println("  ok   Ctrl adds a box to what is picked, Escape takes it back, and a click beside the files clears");

        // the page follows the pointer at its bottom
        d.setWindowRect(1280, 520);
        settle();
        String below = "document.documentElement.scrollHeight - window.innerHeight - Math.round(window.scrollY)";
        if (((Number) d.script("return " + below)).intValue() < 60)
            throw new IllegalStateException("The page should be higher than the window here");
        drawTo(d, spot(d, 0), new int[] {picture(d, columns - 1)[0], ((Number) d.script("return window.innerHeight")).intValue() - 4});
        d.waitForScript("the page at its end", below + " < 2", 30_000);
        letGo(d);
        expect(d, ALL, "a box held at the bottom of the window, which scrolls");
        d.setWindowRect(1280, 900);
        d.script("window.scrollTo(0, 0); return 1;");
        System.out.println("  ok   a box held at the window's edge scrolls on");
    }

    private static void clicks(WebDriver d, boolean list) {
        String where = list ? " in the list" : " in the grid";
        clear(d);
        click(d, MOD, middle(d, 0));
        click(d, MOD, middle(d, 3));
        expect(d, "into s3", "Ctrl and a click on a folder and on a file" + where);
        click(d, MOD, middle(d, 0));
        expect(d, "s3", "Ctrl and a click on a picked folder" + where);

        clear(d);
        click(d, null, middle(d, 5));
        click(d, SHIFT, middle(d, 2));
        expect(d, "s2 s3 s4 s5", "a click on s5, then one with Shift on s2" + where);
        click(d, SHIFT, middle(d, 7));
        expect(d, "s5 s6 s7", "then one with Shift on s7, from the same start" + where);
        click(d, MOD, middle(d, 1));
        expect(d, "s1 s5 s6 s7", "then one with Ctrl on s1" + where);
        click(d, SHIFT, middle(d, 2));
        expect(d, "s1 s2 s5 s6 s7", "then one with Shift on s2, which keeps the rest" + where);

        // on the circle or the box, which is where a range was picked before
        clear(d);
        String control = list ? ".checkmark" : ".card__select";
        click(d, null, middle(d, 6, control));
        expect(d, "s6", "a click on the circle of s6" + where);
        click(d, SHIFT, middle(d, 3, control));
        expect(d, "s3 s4 s5 s6", "one with Shift on the circle of s3" + where);
        if (list) {
            click(d, MOD, middle(d, 9, "td.modified"));
            expect(d, "s3 s4 s5 s6 s9", "Ctrl and a click on a date in the list");
        }

        // a right click beside what is picked is about the file under it, and a range starts at a file its menu picked
        clear(d);
        click(d, MOD, middle(d, 1));
        SidebarEditTest.rightClick(d, engine, middle(d, 4));
        d.waitForScript("the menu of s4" + where, "window.__drive.menuTarget && window.__drive.menuTarget.getName() === 's4.bin'", 10_000);
        d.click(d.find(".drive-menu #select-file"));
        settle();
        click(d, SHIFT, middle(d, 6));
        expect(d, "s4 s5 s6", "Select in the menu of s4, then a click with Shift on s6" + where);
        // or with a key on its box in the list
        if (list) {
            clear(d);
            for (int i : new int[] {5, 7}) {
                d.script(FILES + "[" + i + "].querySelector('input').focus(); return 1;");
                press(d, i == 5 ? null : SHIFT, SPACE);
            }
            expect(d, "s5 s6 s7", "Space on the box of s5, then with Shift on that of s7");
        }
        Object left = d.script("return window.__opened.length + ' opened, marked text [' + String(window.getSelection()).trim() + '], in ' + window.__drive.currentDir.getName();");
        if (! ("0 opened, marked text [], in " + FOLDER).equals(left))
            throw new AssertionError("Clicks with Ctrl or Shift only pick" + where + ", but: " + left);
        System.out.println("  ok   Ctrl and Shift clicks pick one and a range, either way" + where);
    }

    private static void keys(WebDriver d, boolean list) {
        String where = list ? " in the list" : " in the grid";
        int columns = list ? 1 : columns(d);
        clear(d);
        press(d, MOD, "a");
        expect(d, ALL, "Ctrl+A" + where);
        press(d, null, ESCAPE);
        expect(d, "", "Escape" + where);

        press(d, null, DOWN);
        expectFocus(d, 0, "an arrow from nowhere" + where);
        press(d, null, DOWN);
        expectFocus(d, columns, "Down" + where);
        press(d, null, UP);
        press(d, null, UP);
        expectFocus(d, 0, "Up twice, from the second row" + where);
        press(d, null, RIGHT);
        press(d, null, RIGHT);
        press(d, null, LEFT);
        expectFocus(d, list ? 0 : 1, "Right twice and Left" + where);
        press(d, null, END);
        press(d, null, DOWN);
        expectFocus(d, 9, "End, and Down from there" + where);
        expect(d, "", "the arrows, which only move" + where);

        press(d, null, HOME);
        press(d, null, list ? DOWN : RIGHT);
        press(d, null, SPACE);
        expect(d, "s1", "Space" + where);
        press(d, SHIFT, DOWN);
        expect(d, names(1, 2 + columns), "Shift+Down" + where);
        press(d, SHIFT, END);
        expect(d, names(1, 10), "Shift+End" + where);
        press(d, SHIFT, HOME);
        expect(d, "into s1", "Shift+Home" + where);
        expectFocus(d, 0, "Shift+Home" + where);
        press(d, null, SPACE);
        expect(d, "s1", "Space on a picked folder" + where);
        System.out.println("  ok   the arrows move, with Shift they pick, and so does Space" + where);

        // a name being typed keeps its keys: the first would mark every file, the last trash them
        press(d, null, F2);
        d.waitForScript("the rename prompt", "document.querySelector('#prompt-input') && document.querySelector('#prompt-input').value === 's1.bin'", 10_000);
        d.script("document.querySelector('#prompt-input').focus(); return 1;");
        press(d, MOD, "a");
        press(d, null, DELETE);
        press(d, null, ESCAPE);
        d.waitForScript("the prompt closed", "! document.querySelector('#prompt-input')", 10_000);
        expect(d, "s1", "keys for the rename prompt" + where);
        if (((Number) d.script("return window.__drive.files.length")).intValue() != 10)
            throw new AssertionError("Delete in the rename prompt reached the files");
        press(d, null, ESCAPE);
        expect(d, "", "Escape once the prompt is closed" + where);

        // Enter opens, whatever is picked; and Alt+Up is the way back
        press(d, MOD, "a");
        focus(d, 3);
        press(d, null, ENTER);
        if (! "[s3.bin]".equals(String.valueOf(d.script("return '[' + window.__opened.splice(0).join() + ']'"))))
            throw new AssertionError("Enter on s3 should open it, and nothing else" + where);
        press(d, MOD, "a");
        focus(d, 0);
        press(d, null, ENTER);
        d.waitForScript("the folder Enter opens", "window.__drive.currentDir.getName() === '" + INTO + "' && ! window.__drive.showSpinner", 30_000);
        expect(d, "", "a folder opened while files were picked beside it" + where);
        press(d, MOD.equals(META) ? MOD : ALT, UP);
        d.waitForScript("the folder above", "window.__drive.currentDir.getName() === '" + FOLDER + "' && ! window.__drive.showSpinner"
                + " && " + FILES + ".length === 10", 30_000);
        settle();
        System.out.println("  ok   F2 renames, Enter opens and Alt+Up goes up a folder" + where);
    }

    /** The file's menu where the click was; on one of several that are picked, what can be done with them all. */
    private static void rightClick(WebDriver d) {
        clear(d);
        int[] at = middle(d, 2);
        SidebarEditTest.rightClick(d, engine, at);
        d.waitForScript("the file's menu", "document.querySelector('.drive-menu #rename-file')", 10_000);
        nearPointer(d, ".drive-menu", at);
        if (! "s2.bin".equals(d.script("return window.__drive.menuTarget && window.__drive.menuTarget.getName()")))
            throw new AssertionError("The menu is not that of the file under the pointer");
        closeWithEscape(d, ".drive-menu");
        expectFocus(d, 2, "Escape in the menu of a right click");

        click(d, MOD, middle(d, 2));
        click(d, MOD, middle(d, 3));
        at = middle(d, 3);
        SidebarEditTest.rightClick(d, engine, at);
        d.waitForScript("the actions for all that is picked", "document.querySelector('.drive-selected .dropdown__content #zip')", 10_000);
        nearPointer(d, ".drive-selected .dropdown__content", at);
        expect(d, "s2 s3", "a right click on one of two picked files");
        closeWithEscape(d, ".dropdown__content");
        expect(d, "s2 s3", "Escape that closed the actions");

        // the last file, where the actions don't fit below the pointer
        click(d, SHIFT, middle(d, 9));
        SidebarEditTest.rightClick(d, engine, middle(d, 9));
        d.waitForScript("the actions within the window", "(() => { const m = document.querySelector('.drive-selected .dropdown__content');"
                + " const r = m && m.getBoundingClientRect(); return r && r.top >= 0 && r.bottom <= window.innerHeight && r.right <= window.innerWidth; })()", 10_000);
        closeWithEscape(d, ".dropdown__content");

        SidebarEditTest.rightClick(d, engine, middle(d, 1));
        d.waitForScript("the menu of the file clicked", "window.__drive.menuTarget && window.__drive.menuTarget.getName() === 's1.bin'", 10_000);
        closeWithEscape(d, ".drive-menu");
        expect(d, "", "a right click on a file that is not one of those picked");
        System.out.println("  ok   a right click opens the file's menu at the pointer, or that of all that is picked");
    }

    private static void closeWithEscape(WebDriver d, String menu) {
        press(d, null, ESCAPE);
        d.waitForScript(menu + " closed", "! document.querySelector('" + menu + "')", 10_000);
    }

    private static void copyAndCut(WebDriver d, String folder) throws Exception {
        clear(d);
        // a cut pasted where it was cut from changes nothing
        click(d, MOD, middle(d, 1));
        press(d, MOD, "x");
        press(d, MOD, "v");
        settle();
        if (Page.errorShown(d) || Boolean.TRUE.equals(d.script("return window.__drive.showSpinner")))
            throw new AssertionError("A cut pasted into its own folder should do nothing: " + Page.errorText(d));

        // the copy made last is the one pasted, whichever of the two clipboards it went to, and whatever text was marked before
        d.script("window.getSelection().selectAllChildren(document.querySelector('h1')); return 1;");
        click(d, SHIFT, middle(d, 2));
        press(d, MOD, "c");
        expect(d, "s1 s2", "what is picked, after Ctrl+C");
        paste(d, folder, List.of("s1.bin", "s2.bin"));
        click(d, MOD, middle(d, 3));
        click(d, MOD, middle(d, 4));
        press(d, MOD, "c");
        clear(d);
        click(d, null, middle(d, 5));
        press(d, MOD, "x");
        expect(d, "s5", "Ctrl+X with nothing picked, on the file last clicked");
        paste(d, folder, List.of("s1.bin", "s2.bin", "s5.bin"));
        if (DragThenPasteTest.namesIn(d, folder).contains("s5.bin"))
            throw new AssertionError("s5 was cut, and is still where it was");
        System.out.println("  ok   Ctrl+C, Ctrl+X and Ctrl+V copy and move, the newest of them");
    }

    /** Ctrl+V in the folder into, which then holds these files; and back. */
    private static void paste(WebDriver d, String folder, List<String> expected) {
        open(d, folder + "/" + INTO, INTO);
        press(d, MOD, "v");
        Set<String> wanted = new TreeSet<>(expected);
        d.waitUntil(wanted + " in " + INTO, () -> wanted.equals(new TreeSet<>(DragThenPasteTest.namesIn(d, folder + "/" + INTO)))
                && Boolean.FALSE.equals(d.script("return window.__drive.showSpinner")), 60_000);
        open(d, folder, FOLDER);
    }

    private static void dragOfSeveral(WebDriver d, String folder) {
        clear(d);
        // into s1 s2 s3 s4 s6 s7 s8 s9
        click(d, MOD, middle(d, 6));
        click(d, SHIFT, middle(d, 8));
        expect(d, "s7 s8 s9", "the files to drag");
        d.script("const cards = document.querySelectorAll('.grid-card figure'), dt = new DataTransfer();"
                + "cards[7].dispatchEvent(new DragEvent('dragstart', {bubbles: true, cancelable: true, dataTransfer: dt}));"
                + "cards[0].dispatchEvent(new DragEvent('drop', {bubbles: true, cancelable: true, dataTransfer: dt})); return 1;");
        d.waitUntil("the three files dragged in " + INTO, () -> DragThenPasteTest.namesIn(d, folder + "/" + INTO).containsAll(List.of("s7.bin", "s8.bin", "s9.bin"))
                && Boolean.FALSE.equals(d.script("return window.__drive.showSpinner")), 60_000);
        Set<String> left = new TreeSet<>(DragThenPasteTest.namesIn(d, folder));
        if (! left.equals(new TreeSet<>(List.of(INTO, "s1.bin", "s2.bin", "s3.bin", "s4.bin", "s6.bin"))))
            throw new AssertionError("After a drag of s7, s8 and s9 their folder holds " + left);
        System.out.println("  ok   a drag of one of the picked files moves them all");
    }

    private static void open(WebDriver d, String path, String name) {
        Page.openPath(d, path, name);
        d.waitForScript(name + " listed", "! window.__drive.showSpinner && window.__drive.files.every(f => ! f.isWrapper)", 60_000);
        settle();
    }

    // --- what the drive shows ---

    private static final String FILES = "[...document.querySelectorAll('.grid-card, .table__item')]";

    private static String picked(WebDriver d) {
        return String.valueOf(d.script("const v = window.__drive; const marked = " + FILES + ".filter(e => e.classList.contains('selected') || e.classList.contains('is-selected')).length,"
                + " ticked = v.isGrid ? marked : document.querySelectorAll('.table__item input:checked').length;"
                + " const names = v.picking ? v.sortedFiles.filter(f => v.selectedFiles.includes(f)).map(f => f.getName().replace('.bin', '')) : [];"
                + " return names.join(' ') + (marked == names.length && ticked == marked ? '' : ' - and ' + marked + ' shown as picked, ' + ticked + ' ticked');"));
    }

    private static void expect(WebDriver d, String names, String after) {
        String found = null;
        for (int i = 0; i < 20 && ! names.equals(found = picked(d)); i++)
            WebDriver.sleep(100);
        if (! names.equals(found))
            throw new AssertionError(after + ": expected [" + names + "] to be picked, found [" + found + "]");
    }

    private static void expectFocus(WebDriver d, int index, String after) {
        d.waitForScript(after + ": the focus on file " + index, FILES + ".indexOf(document.activeElement) === " + index, 5_000);
    }

    private static boolean bar(WebDriver d) {
        return Boolean.TRUE.equals(d.script("return !! document.querySelector('.drive-selected')"));
    }

    private static int columns(WebDriver d) {
        return ((Number) d.script("const t = " + FILES + ".map(e => e.getBoundingClientRect().top); return t.filter(y => Math.abs(y - t[0]) < 2).length")).intValue();
    }

    private static String names(int from, int to) {
        return String.join(" ", Arrays.asList(ALL.split(" ")).subList(from, to));
    }

    private static void nearPointer(WebDriver d, String menu, int[] at) {
        d.waitForScript(menu + " at the pointer", "(() => { const r = document.querySelector('" + menu + "').getBoundingClientRect();"
                + " return Math.abs(r.left - " + at[0] + ") < 12 && r.top <= " + (at[1] + 12) + " && r.bottom >= " + (at[1] - 12) + "; })()", 5_000);
    }

    private static void clear(WebDriver d) {
        d.script("const v = window.__drive; v.selectedFiles = []; v.picking = false; v.rangeStart = null; document.activeElement.blur(); return 1;");
        // it fades for half a second, and only then do the files move up
        d.waitForScript("the selection bar gone", "! document.querySelector('.drive-selected')", 5_000);
    }

    private static void focus(WebDriver d, int index) {
        d.script(FILES + "[" + index + "].focus(); return 1;");
    }

    private static void settle() {
        WebDriver.sleep(400);
    }

    // --- where to point ---

    private static int[] middle(WebDriver d, int index) {
        return middle(d, index, "figcaption, .table__name");
    }

    private static int[] middle(WebDriver d, int index, String within) {
        return point(d.script("const r = " + FILES + "[" + index + "].querySelector('" + within + "').getBoundingClientRect();"
                + " return Math.round(r.x + Math.min(r.width / 2, 40)) + ',' + Math.round(r.y + r.height / 2)"));
    }

    /** Where no name is: WebKit's tooltip for one brings on moves of the display's own pointer, without a button. */
    private static int[] picture(WebDriver d, int index) {
        return middle(d, index, "figure");
    }

    /** Just beside the top left corner of a file, where there is none. */
    private static int[] spot(WebDriver d, int index) {
        return point(d.script("const r = " + FILES + "[" + index + "].getBoundingClientRect(); return Math.round(r.x - 8) + ',' + Math.round(r.y + 4)"));
    }

    private static int[] point(Object xy) {
        String[] parts = String.valueOf(xy).split(",");
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    // --- the mouse and the keyboard ---

    private static Map<String, Object> to(int[] at, int millis) {
        return SidebarEditTest.to(at[0], at[1], millis);
    }

    @SafeVarargs
    private static Map<String, Object> mouse(int[] at, Map<String, Object>... then) {
        return TapToOpenTest.pointer("mouse", List.of(at[0], at[1]), List.of(then));
    }

    /** The mouse with a key held, or none. */
    private static void held(WebDriver d, String modifier, Map<String, Object> mouse) {
        if (modifier != null)
            d.performActions(List.of(Map.of("type", "key", "id", "keyboard", "actions", List.of(Map.of("type", "keyDown", "value", modifier)))));
        d.performActions(List.of(mouse));
        if (modifier != null)
            d.performActions(List.of(Map.of("type", "key", "id", "keyboard", "actions", List.of(Map.of("type", "keyUp", "value", modifier)))));
        settle();
    }

    private static void click(WebDriver d, String modifier, int[] at) {
        held(d, modifier, mouse(at, SidebarEditTest.press(0), SidebarEditTest.release(0)));
    }

    /** Pressed and carried there, by way of the middle, and not let go. */
    private static void drawTo(WebDriver d, int[] from, int[] end) {
        d.performActions(List.of(mouse(from, SidebarEditTest.press(0), to(new int[] {(from[0] + end[0]) / 2, (from[1] + end[1]) / 2}, 150), to(end, 150))));
    }

    private static void letGo(WebDriver d) {
        d.performActions(List.of(Map.of("type", "pointer", "id", "mouse", "parameters", Map.of("pointerType", "mouse"), "actions", List.of(SidebarEditTest.release(0)))));
        settle();
    }

    /** A key, with another held or not. Safari's driver has none with one held: there the event of the chord is sent in its place. */
    private static void press(WebDriver d, String modifier, String key) {
        if (modifier != null && Browsers.engine(engine) == Browsers.Engine.SAFARI)
            d.script("document.activeElement.dispatchEvent(new KeyboardEvent('keydown', {key: arguments[0], shiftKey: arguments[1], metaKey: arguments[2], bubbles: true, cancelable: true})); return 1;",
                    Map.of(UP, "ArrowUp", DOWN, "ArrowDown", HOME, "Home", END, "End").getOrDefault(key, key), modifier.equals(SHIFT), modifier.equals(META));
        else if (modifier == null)
            SidebarEditTest.keys(d, key);
        else
            SidebarEditTest.keys(d, "+" + modifier, key, "-" + modifier);
        WebDriver.sleep(150);
    }
}
