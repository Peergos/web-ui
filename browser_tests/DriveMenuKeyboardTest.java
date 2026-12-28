import java.nio.file.*;
import java.util.*;

/** A file's menu works from the keyboard, as the WAI-ARIA menu button pattern has it.
 *
 *  Enter on the menu button opens the menu with its first entry focused, and the key coming up
 *  in the menu does not pick that entry. The arrow keys, Home and End move between the entries;
 *  Escape and Tab close the menu and give the focus back to its button. Enter and Space pick an
 *  entry: Rename renames the file, and Share opens its dialog, whose spinner comes down with an
 *  error when the sharing state can't be read. Enter on New folder in the Upload menu opens its
 *  prompt empty and focused, and Enter on a folder's tile opens the folder, once.
 *
 *  Usage: java -cp ../server/Peergos.jar DriveMenuKeyboardTest.java [engine] [url]
 */
public class DriveMenuKeyboardTest {
    static final String FOLDER = "menu-keys";
    static final String NAME = "keys.bin";
    static final String RENAMED = "keys-renamed.bin";

    static final String ENTER = "\uE007", SPACE = "\uE00D", ESCAPE = "\uE00C", TAB = "\uE004",
            DOWN = "\uE015", UP = "\uE013", HOME = "\uE011", END = "\uE010";

    public static void main(String[] args) throws Exception {
        run(args);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        Fixtures.Account me = Fixtures.account(url);
        try {
            Fixtures.uploadInto(serverDir.resolve("Peergos.jar"), url, me.name(), me.password(), FOLDER,
                    List.of(Fixtures.patternFile(NAME, 64)));

            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-menukeys-"), headless)) {
                d.setWindowRect(1280, 800);
                d.navigate(url + "/");
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                Page.gotoDrive(d);
                String home = Page.currentPath(d);
                Page.openPath(d, home + FOLDER, FOLDER);
                Page.waitForInDrive(d, NAME, 120_000);
                if (! Boolean.TRUE.equals(d.script("return window.__drive.isGrid")))
                    d.script("window.__drive.switchView(); return 1;");

                open(d, NAME);
                WebDriver.sleep(500);
                if (! menuOpen(d))
                    throw new AssertionError("The Enter that opened the menu should not also pick its first entry");
                expectFocus(d, 0, "Enter on the menu button");
                List<String> ids = entries(d);
                int last = ids.size() - 1;
                press(d, DOWN);
                expectFocus(d, 1, "ArrowDown");
                press(d, END);
                expectFocus(d, last, "End");
                press(d, DOWN);
                expectFocus(d, 0, "ArrowDown on the last entry");
                press(d, UP);
                expectFocus(d, last, "ArrowUp on the first entry");
                press(d, HOME);
                expectFocus(d, 0, "Home");
                System.out.println("  ok   the menu opens on its first entry and the arrows, Home and End move through " + ids.size() + " entries");

                press(d, ESCAPE);
                d.waitForScript("the menu closed by Escape", "!document.querySelector('.drive-menu')", 10_000);
                expectOnButton(d, "Escape");
                System.out.println("  ok   Escape closes the menu and the focus is back on its button");

                open(d, NAME);
                press(d, TAB);
                d.waitForScript("the menu closed by Tab", "!document.querySelector('.drive-menu')", 10_000);
                expectOnButton(d, "Tab");
                System.out.println("  ok   Tab closes the menu and the focus is back on its button");

                open(d, NAME);
                moveTo(d, "rename-file");
                press(d, ENTER);
                d.waitForScript("the rename prompt", "document.querySelector('#prompt-input')", 30_000);
                d.script("const i = document.querySelector('#prompt-input'); i.value = ''; i.dispatchEvent(new Event('input')); i.focus(); return 1;");
                d.sendKeys(d.find("#prompt-input"), RENAMED + ENTER);
                Page.waitForInDrive(d, RENAMED, 60_000);
                System.out.println("  ok   Enter on Rename renames the file to " + RENAMED);

                // a row listed and not filled in yet, as every row is for a moment after the folder is read
                d.script("window.__drive.currentDir.getChildrenFromCaps = () => peergos.shared.util.Futures.incomplete(); window.__drive.updateFiles(); return 1;");
                d.waitForScript("a row still filling in", "window.__drive.files.some(f => f.isWrapper)", 30_000);
                open(d, RENAMED);
                expectFocus(d, 0, "Enter on the menu button of a row still filling in");
                press(d, ESCAPE);
                d.waitForScript("the menu closed", "!document.querySelector('.drive-menu')", 10_000);
                System.out.println("  ok   the menu of a row still filling in takes the focus too");

                // the dialog's first read fails: its spinner must come down and say so
                d.script("const c = window.__drive.context; window.__sharingState = c.getDirectorySharingState;"
                        + " c.getDirectorySharingState = () => peergos.shared.util.Futures.of(null); return 1;");
                open(d, RENAMED);
                moveTo(d, "share-file");
                press(d, SPACE);
                d.waitForScript("the share dialog", "document.querySelector('.drive-share')", 30_000);
                d.waitForScript("the share dialog's spinner down after a failed read",
                        "document.querySelector('.drive-share') && !document.querySelector('.drive-share .pg-dialog__loading')"
                        + " && document.querySelector('.Vue-Toastification__toast--error')", 20_000);
                d.script("window.__drive.context.getDirectorySharingState = window.__sharingState; return 1;");
                System.out.println("  ok   Space on Share opens its dialog, whose spinner comes down with an error when its read fails");
                press(d, ESCAPE);
                d.waitForScript("the share dialog closed", "!document.querySelector('.drive-share')", 10_000);

                // Upload's menu: Tab to New folder, and the Enter that picks it isn't the first key in its prompt
                d.script("document.querySelector('.app-dropdown.upload button').focus(); return 1;");
                press(d, ENTER);
                for (int i = 0; i < 8 && ! "New folder".equals(d.script("return document.activeElement.textContent.trim()")); i++)
                    press(d, TAB);
                press(d, ENTER);
                d.waitForScript("the new folder prompt, empty and focused", "(() => { let i = document.querySelector('#prompt-input');"
                        + " return !! i && i.value === '' && document.activeElement === i && !document.querySelector('.dropdown__content'); })()", 10_000);
                press(d, ESCAPE);
                d.waitForScript("the prompt closed", "!document.querySelector('#prompt-input')", 10_000);
                System.out.println("  ok   Enter on New folder in Upload's menu opens its prompt, empty and focused");

                // Enter on a folder's tile opens it once: nothing in it is opened as well
                Page.openPath(d, home, me.name());
                d.waitUntil("a tile for " + FOLDER, () -> Boolean.TRUE.equals(d.scriptQuiet(
                        "const card = [...document.querySelectorAll('.grid-card')].find(c => c.querySelector('.card__name').textContent.trim() === arguments[0]);"
                        + " if (card) card.focus(); return !! card && document.activeElement === card;", FOLDER)), 60_000);
                press(d, ENTER);
                d.waitForScript("the folder opened by Enter", "window.__drive.currentDir && window.__drive.currentDir.getName() === '" + FOLDER + "'"
                        + " && !window.__drive.showSpinner", 30_000);
                WebDriver.sleep(1500);
                Object after = d.script("return window.__drive.currentDir.getName() + (document.querySelector('.pg-viewer') ? ' with a viewer open' : '')");
                if (! FOLDER.equals(after))
                    throw new AssertionError("One Enter on a folder's tile should open just the folder, not: " + after);
                System.out.println("  ok   Enter on a folder's tile opens the folder, once");
            }
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** Focuses the tile's menu button and presses Enter on it, as a keyboard user would. */
    static void open(WebDriver d, String name) {
        d.waitUntil("a tile for " + name, () -> Boolean.TRUE.equals(d.scriptQuiet(
                "document.querySelectorAll('[data-pg-test]').forEach(e => e.removeAttribute('data-pg-test'));"
                + "const card = [...document.querySelectorAll('.grid-card')].find(c =>"
                + "  c.querySelector('.card__name').textContent.trim() === arguments[0]);"
                + "if (! card) return false;"
                + "card.setAttribute('data-pg-test', 'menu'); return true;", name)), 120_000);
        d.script("document.querySelector('[data-pg-test=menu] .card__menu').focus(); return 1;");
        press(d, ENTER);
        d.waitForScript("the menu for " + name, "document.querySelector('.drive-menu li[role=menuitem]')", 10_000);
    }

    static void press(WebDriver d, String key) {
        d.performActions(List.of(Map.of("type", "key", "id", "keyboard", "actions", List.of(
                Map.of("type", "keyDown", "value", key), Map.of("type", "keyUp", "value", key)))));
        WebDriver.sleep(150);
    }

    static boolean menuOpen(WebDriver d) {
        return Boolean.TRUE.equals(d.script("return !!document.querySelector('.drive-menu')"));
    }

    static List<String> entries(WebDriver d) {
        List<String> ids = new ArrayList<>();
        for (Object id : (List<?>) d.script("return [...document.querySelectorAll('.drive-menu li[role=menuitem]')].map(li => li.id)"))
            ids.add(String.valueOf(id));
        if (ids.size() < 3)
            throw new AssertionError("The menu should have a few entries to move through: " + ids);
        return ids;
    }

    static void expectFocus(WebDriver d, int index, String after) {
        Object at = d.script("return [...document.querySelectorAll('.drive-menu li[role=menuitem]')].indexOf(document.activeElement)");
        if (((Number) at).intValue() != index)
            throw new AssertionError("After " + after + " the focus should be on entry " + index + ", not " + at);
    }

    static void expectOnButton(WebDriver d, String after) {
        Object on = d.script("return document.activeElement == document.querySelector('[data-pg-test=menu] .card__menu')");
        if (! Boolean.TRUE.equals(on))
            throw new AssertionError("After " + after + " the focus should be back on the menu button, not "
                    + d.script("const a = document.activeElement; return a ? a.outerHTML.slice(0, 80) : null"));
    }

    static void moveTo(WebDriver d, String id) {
        for (int i = 0; i < 20; i++) {
            if (id.equals(d.script("return document.activeElement.id")))
                return;
            press(d, DOWN);
        }
        throw new AssertionError("ArrowDown should reach #" + id + " in the menu");
    }
}
