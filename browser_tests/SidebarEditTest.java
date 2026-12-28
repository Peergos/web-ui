import java.nio.file.*;
import java.util.*;

/** The sidebar as an account arranges it: rows moved, taken off and put back, an installed app added.
 *
 *  A row is dragged with the mouse, or moved from its menu, which a right-click, Shift+F10 or a finger
 *  that rests on it opens; a right-click on an empty place offers what was taken off, and so does the More
 *  row, which is there once a view was, and opens it too. An app's tile in the launcher has "Add to
 *  sidebar". The arrangement is kept in the account, in .apps/launcher/data/sidebar.json, so it is there
 *  after signing in again and on another device, and a file a later version wrote is left as it is.
 *
 *  Usage: java -cp ../server/Peergos.jar SidebarEditTest.java [engine] [url]
 */
public class SidebarEditTest {
    static final String RUN = Long.toString(System.currentTimeMillis() % 1_000_000);
    static final String APP = "sidebar" + RUN, APP_SHOWN = "Sidebar App with a name that is far too long for any row of the sidebar", APP_ROW = "app:" + APP;
    static final String ROW_MENU = "Move up | Move down | Remove from sidebar | --";
    // at a phone's width, where three views are taken off
    static final String ADD = " | Add Shared to sidebar | Add Mount to sidebar | Add Social to sidebar | Add an app...";
    static final String MORE_MENU = "Shared | Mount | Social | --" + ADD;
    static final String NEWER = "{\"version\":2,\"order\":[\"Trash\"],\"hidden\":[\"Drive\"],\"sections\":[1]}";
    static final String SHIFT = "\uE008", F10 = "\uE03A", DOWN = "\uE015", ENTER = "\uE007", ESCAPE = "\uE00C";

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
        try {
            Fixtures.Account me = Fixtures.account(url);
            install(jar, url, me);
            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-sidebar-"), headless)) {
                d.setWindowRect(1280, 1000);
                signIn(d, url, me);
                List<String> want = new ArrayList<>(List.of("Launcher", "Drive", "SharedWith", "Sync", "Mount",
                        "NewsFeed", "Social", "Calendar", "AddressBook", "Trash"));

                // the drags come before any right-click: after one, WebKitGTK's driver holds the right button down
                drag(d, "Trash", "NewsFeed", null);
                move(want, "Trash", "NewsFeed");
                awaitRows(d, want, "Trash dragged up to Newsfeed's place");
                awaitSaved(d, String.join(",", want) + " / ");
                expectView(d, "Drive", "the click that ends a drag");
                System.out.println("  ok   a row dragged with the mouse takes its new place, opens nothing, and is saved");

                drag(d, "Drive", "Mount", ESCAPE);
                WebDriver.sleep(500);
                awaitRows(d, want, "a drag ended with Escape");
                expectView(d, "Drive", "a drag ended with Escape");

                // a release the page never hears of, as over another window: the next move comes with no button down
                d.script("const lose = e => { if (! e.isTrusted || document.querySelector('.nav-list--moving') == null) return;"
                        + " window.removeEventListener('pointermove', lose, true); window.__lost = true;"
                        + " e.target.dispatchEvent(new PointerEvent('pointermove', {pointerId: e.pointerId, pointerType: 'mouse', buttons: 0,"
                        + " clientX: e.clientX, clientY: e.clientY, bubbles: true})); };"
                        + " window.__lost = false; window.addEventListener('pointermove', lose, true); return 1;");
                drag(d, "Drive", "Mount", null);
                WebDriver.sleep(500);
                if (! Boolean.TRUE.equals(d.script("return window.__lost;")))
                    throw new AssertionError("No move without a button was sent during the drag, so a lost release was not tried");
                awaitRows(d, want, "a drag whose release was lost");
                awaitSaved(d, String.join(",", want) + " / ");
                System.out.println("  ok   a mouse that moves with no button down has let go: the row it carried moves nowhere");

                int[] social = row(d, "Social");
                d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(social[0], social[1]), List.of(
                        press(0), to(social[0] + 3, social[1] + 4, 50), release(0)))));
                d.waitForScript("Social to open", view(d) + " == 'Social'", 30_000);
                // its spinner lies over the whole window, the sidebar too, until its lists are read
                Page.gotoView(d, "Social", "createGroup", "__social");
                d.waitForScript("Social's lists", "! window.__social.showSpinner", 60_000);
                awaitRows(d, want, "a press that travels 5 px");
                System.out.println("  ok   Escape ends a drag with nothing moved, and a press that travels 5 px is still a click");

                // also before any right-click: with the right button held, the driver's next press is no new press
                expectNoMore(d, "every view in it");
                d.script("document.querySelector('.app-navigation .menu-item[data-id=SharedWith] button').focus(); return 1;");
                shiftF10(d, engine);
                expectMenu(d, ROW_MENU + " | Add an app...", "Shift+F10 on Shared");
                pick(d, "Remove from sidebar");
                want.remove("SharedWith");
                awaitRows(d, want, "Remove from sidebar on Shared");
                awaitSaved(d, "Launcher,Drive,SharedWith,Sync,Mount,Trash,NewsFeed,Social,Calendar,AddressBook / SharedWith");
                expectFocus(d, "More", "a row taken off");
                String button = "document.querySelector('.app-navigation .nav-more button')", more = "Shared | -- | Add Shared to sidebar | Add an app...";
                Object popup = d.script("return " + button + ".getAttribute('aria-haspopup');");
                if (! "menu".equals(popup))
                    throw new AssertionError("The More button doesn't say it opens a menu: aria-haspopup is " + popup);
                click(d, row(d, null));
                expectMenu(d, more, "a click on More");
                d.waitForScript("the More button to say its menu shows", button + ".getAttribute('aria-expanded') == 'true'", 10_000);
                // a slow one, whose click comes long after the press that closed the menu
                int[] again = row(d, null);
                d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(again[0], again[1]), List.of(press(0), pause(700), release(0)))));
                WebDriver.sleep(300);
                expectMenu(d, "none", "a second click on More");
                d.waitForScript("the More button to say its menu is closed", button + ".getAttribute('aria-expanded') != 'true'", 10_000);
                d.script(button + ".focus(); return 1;");
                shiftF10(d, engine);
                expectMenu(d, more, "Shift+F10 on More");
                keys(d, ESCAPE);
                expectMenu(d, "none", "Escape in More's menu");
                expectFocus(d, "More", "its menu closed");
                System.out.println("  ok   a More row comes with the first view taken off; a click opens its menu, which it says, and a second one closes it");

                click(d, row(d, null));
                expectMenu(d, more, "a click on More");
                click(d, entry(d, "Shared"));
                d.waitForScript("Shared to open from More", view(d) + " == 'SharedWith'", 30_000);
                d.waitForScript("More to be marked as where the open view is", "document.querySelector('.app-navigation .nav-more.active')", 10_000);
                awaitRows(d, want, "a view opened from More");
                click(d, row(d, null));
                expectMenu(d, more, "a click on More");
                click(d, entry(d, "Add Shared to sidebar"));
                want.add(2, "SharedWith");
                awaitRows(d, want, "Add Shared to sidebar");
                expectNoMore(d, "the last view back in it");
                expectFocus(d, "AddressBook", "the More row gone");
                awaitSaved(d, String.join(",", want) + " / ");
                System.out.println("  ok   a view opens from More, or comes back where it was, and More goes with the last one");

                rightClick(d, engine, row(d, "Calendar"));
                expectMenu(d, ROW_MENU + " | Add an app...", "a right-click on Calendar");
                expectFocus(d, "Move up", "the menu a right-click opened");
                // WebKitGTK's driver ends a right-click in a left click, as Ctrl and a click on a Mac can
                expectView(d, "SharedWith", "a right-click on a row");
                int[] remove = entry(d, "Remove from sidebar");
                d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(remove[0], remove[1]), List.of(press(0), release(0)))));
                want.remove("Calendar");
                awaitRows(d, want, "Remove from sidebar on Calendar");
                awaitSaved(d, "Launcher,Drive,SharedWith,Sync,Mount,Trash,NewsFeed,Social,Calendar,AddressBook / Calendar");
                expectFocus(d, "More", "a row taken off");
                expectView(d, "SharedWith", "taking off a row");
                System.out.println("  ok   a right-click opens a row's menu, focused, and Remove from sidebar takes the row off");

                rightClick(d, engine, emptyPlace(d));
                expectMenu(d, "Add Calendar to sidebar | Add an app...", "a right-click on an empty place");
                pick(d, "Add Calendar to sidebar");
                want.add(want.indexOf("Social") + 1, "Calendar");
                awaitRows(d, want, "Add Calendar to sidebar");
                awaitSaved(d, String.join(",", want) + " / ");
                System.out.println("  ok   a right-click on an empty place offers the row taken off, and it comes back where it was");

                d.script("document.querySelector('.app-navigation .menu-item[data-id=Sync] button').focus(); return 1;");
                shiftF10(d, engine);
                expectMenu(d, ROW_MENU + " | Add an app...", "Shift+F10 on Sync");
                keys(d, DOWN);
                expectFocus(d, "Move down", "ArrowDown in the menu");
                keys(d, ENTER);
                move(want, "Sync", "Trash");
                awaitRows(d, want, "Move down on Sync");
                expectFocus(d, "Sync", "a row moved down from its menu");
                shiftF10(d, engine);
                expectMenu(d, ROW_MENU + " | Add an app...", "Shift+F10 on the moved row");
                expectFocus(d, "Move up", "the menu Shift+F10 opened");
                keys(d, ENTER);
                move(want, "Sync", "Mount");
                awaitRows(d, want, "Move up on Sync");
                expectFocus(d, "Sync", "a row moved up from its menu");
                shiftF10(d, engine);
                expectMenu(d, ROW_MENU + " | Add an app...", "Shift+F10 on the row moved back");
                keys(d, ESCAPE);
                expectMenu(d, "none", "Escape in the menu");
                expectFocus(d, "Sync", "a menu closed with Escape");
                awaitSaved(d, String.join(",", want) + " / ");
                System.out.println("  ok   Shift+F10 opens the menu, the arrows and Enter move the row, and the focus stays on it");

                rightClick(d, engine, emptyPlace(d));
                expectMenu(d, "Add an app...", "a right-click on an empty place with every view in the sidebar");
                click(d, entry(d, "Add an app..."));
                d.waitForScript("Add an app... to open the launcher", view(d) + " == 'Launcher'", 30_000);
                System.out.println("  ok   Add an app... opens the launcher");
                Page.gotoView(d, "Launcher", "launchAppFromUI", "__launcher");
                AppShortcutTest.awaitTile(d, APP_SHOWN);
                addFromTile(d);
                want.add(APP_ROW);
                awaitRows(d, want, "Add to sidebar on the app's tile");
                awaitSaved(d, String.join(",", want) + " / ");
                d.waitForScript("the app's picture in its row", "(document.querySelector('.app-navigation .menu-item[data-id=\"" + APP_ROW
                        + "\"] img') || {src: ''}).src.startsWith('data:image/')", 60_000);
                List<String> tile = AppShortcutTest.menu(d, APP_SHOWN, true);
                if (! tile.contains("Remove from sidebar") || tile.contains("Add to sidebar"))
                    throw new AssertionError("With the app in the sidebar, its menu in the launcher offers " + tile);
                Page.gotoDrive(d);
                int[] app = row(d, APP_ROW);
                d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(app[0], app[1]), List.of(press(0), release(0)))));
                AppShortcutTest.awaitApp(d, APP, "ready-" + APP);
                d.script("document.querySelector('.pg-viewer .pg-dialog__close').click(); return 1;");
                d.waitForScript("the app to close", "! window.__launcher.showAppSandbox", 30_000);
                System.out.println("  ok   an app's tile adds it to the sidebar, with its picture, and its row opens it");

                removeRow(d, engine, APP_ROW);
                want.remove(APP_ROW);
                awaitRows(d, want, "Remove from sidebar on the app's row");
                // before it is added again, which the file as it was would pass for
                awaitSaved(d, String.join(",", want) + " / ");
                expectNoMore(d, "an app taken off, and every view in it");
                expectFocus(d, "AddressBook", "the last row taken off");
                addFromTile(d);
                want.add(APP_ROW);
                awaitRows(d, want, "Add to sidebar on the app's tile again");
                awaitSaved(d, String.join(",", want) + " / ");
                System.out.println("  ok   an app taken off is back on its tile's menu, and leaves no More row");

                Page.logout(d);
                signIn(d, url, me);
                awaitRows(d, want, "signing in again");
                System.out.println("  ok   the arrangement is there after signing in again");

                if (Browsers.engine(engine) == Browsers.Engine.SAFARI) {
                    System.out.println("  skip " + engine + "'s driver opens one browser at a time, so a change on a second session is not tried");
                    removeRow(d, engine, "Mount");
                    awaitSaved(d, String.join(",", want) + " / Mount");
                    removeRow(d, engine, "SharedWith");
                    awaitSaved(d, String.join(",", want) + " / Mount,SharedWith");
                } else try (WebDriver other = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-sidebar-b-"), headless)) {
                    other.setWindowRect(1280, 1000);
                    signIn(other, url, me);
                    awaitRows(other, want, "a second session");
                    removeRow(d, engine, "Mount");
                    awaitSaved(d, String.join(",", want) + " / Mount");
                    // the second session reads the account's root afresh once what it holds is 7 s old
                    WebDriver.sleep(8000);
                    removeRow(other, engine, "SharedWith");
                    awaitSaved(other, String.join(",", want) + " / Mount,SharedWith");
                    List<String> both = new ArrayList<>(want);
                    both.removeAll(List.of("Mount", "SharedWith"));
                    awaitRows(other, both, "a change made after another session's");
                    System.out.println("  ok   a change made on a second session keeps the first one's");
                }
                removeRow(d, engine, "Social");
                awaitSaved(d, String.join(",", want) + " / Mount,SharedWith,Social");
                want.removeAll(List.of("Mount", "SharedWith", "Social"));
                awaitRows(d, want, "a change made after the second session's");

                phone(d, engine, want);

                newerFile(d, engine, url, me);
                System.out.println("PASS");
            }
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** At a phone's width: a finger that rests opens the menu, one that travels at once scrolls, one that
     *  rests and then travels moves the row. Each gesture is one call: a finger left down is never lifted. */
    static void phone(WebDriver d, String engine, List<String> want) {
        // a phone's width, or the 500px a browser may stop at, and too short for every row
        d.setWindowRect(engine.equals("firefox") ? 500 : 360, 480);
        d.waitForScript("the phone's panel", Page.VUE + ".root().$store.state.windowWidth <= 1024", 30_000);
        Page.gotoDrive(d);
        openPanel(d);
        WebDriver.sleep(500);
        Object wide = d.script("const list = document.querySelector('.app-navigation .nav-list'), b = list.querySelector('[data-id=\"" + APP_ROW + "\"] button');"
                + " return (b.scrollWidth > b.clientWidth ? '' : 'its name is not cut, so nothing was tried; ')"
                + " + (list.scrollWidth > list.clientWidth + 1 ? 'the list is ' + list.scrollWidth + 'px wide in a panel of ' + list.clientWidth + ', and scrolls sideways' : '');");
        if (! "".equals(wide))
            throw new AssertionError("With an app named \"" + APP_SHOWN + "\" in the phone's panel, " + wide);
        System.out.println("  ok   an app's name too long for the panel is cut, and the list is no wider for it");
        for (List<String> way : List.of(List.of("Shared", "SharedWith"), List.of("Add an app...", "Launcher"))) {
            row(d, null);
            // the list tells of that scroll a frame later, and a scroll closes the menu
            WebDriver.sleep(500);
            d.script("document.querySelector('.app-navigation .nav-more button').click(); return 1;");
            expectMenu(d, MORE_MENU, "a click on More");
            pick(d, way.get(0));
            d.waitForScript(way.get(0) + " to open from More", view(d) + " == '" + way.get(1) + "'", 30_000);
            WebDriver.sleep(500);
            if (panelOpen(d))
                throw new AssertionError(way.get(0) + " in More left the phone's panel open over the view");
            Page.gotoDrive(d);
            openPanel(d);
        }
        System.out.println("  ok   there a view taken off, or the launcher, opens from More and closes the panel");
        d.script("document.querySelector('.app-navigation .nav-list').scrollTop = 0; return 1;");
        WebDriver.sleep(500);
        if (TapToOpenTest.givesTouch(engine))
            finger(d, want);
        else
            System.out.println("  skip " + engine + "'s driver has no touch screen to give, so a finger's hold and drag are not tried");
        // a tablet held sideways: the widest page the panel lies over
        d.setWindowRect(1024, 768);
        d.waitForScript("the wider page", "innerWidth > 600", 30_000);
        // a window can have borders of its own
        d.setWindowRect(2048 - ((Number) d.script("return innerWidth;")).intValue(), 768);
        d.waitForScript("a page 1024px wide", Page.VUE + ".root().$store.state.windowWidth == 1024", 30_000);
        openPanel(d);
        d.script("document.querySelector('.app-navigation .menu-item[data-id=Launcher] button').click(); return 1;");
        d.waitForScript("the launcher to open from the panel", view(d) + " == 'Launcher'", 30_000);
        WebDriver.sleep(500);
        if (panelOpen(d))
            throw new AssertionError("On a page 1024px wide the panel stayed open over the view picked in it");
        System.out.println("  ok   on a page 1024px wide the panel closes too once a view is picked in it");
        Page.gotoDrive(d);
        openPanel(d);
        // a list that isn't at its top scrolls as the window widens, and a scroll closes the menu too
        d.script("document.querySelector('.app-navigation .menu-item[data-id=Drive] button').focus();"
                + " document.querySelector('.app-navigation .nav-list').scrollTop = 0; return 1;");
        WebDriver.sleep(500);
        shiftF10(d, engine);
        expectMenu(d, ROW_MENU + ADD, "Shift+F10 on Drive in the panel");
        d.setWindowRect(1280, 1000);
        d.waitForScript("the desktop's rail", Page.VUE + ".root().$store.state.windowWidth > 1024", 30_000);
        expectMenu(d, "none", "a change of the window's width");
        expectFocus(d, "Drive", "the menu closed by a change of the window's width");
        System.out.println("  ok   a menu left open while the width changes, as when a phone is turned, closes, and its row has the focus again");
    }

    static void finger(WebDriver d, List<String> want) {
        // on the row's picture: the menu opens from the finger, and must leave room beside it for the tap that closes it
        int[] drive = row(d, "Drive");
        // the row takes the focus once the menu is open, as Android's own long press can give it; no driver makes one
        d.script("const b = document.querySelector('.app-navigation [data-id=Drive] button');"
                + " window.addEventListener('pointerdown', () => setTimeout(() => b.focus(), 650), {once: true, capture: true}); return 1;");
        d.performActions(List.of(TapToOpenTest.finger(List.of(40, drive[1]), List.of(press(0), pause(900), release(0)))));
        expectMenu(d, ROW_MENU + ADD, "a finger resting on Drive");
        expectFocus(d, "Move up", "the menu a finger opened, once it has lifted");
        WebDriver.sleep(500);
        expectView(d, "Drive", "a finger resting on a row");
        if (! panelOpen(d))
            throw new AssertionError("A finger resting on a row closed the panel");
        int width = ((Number) d.script("return innerWidth;")).intValue();
        d.performActions(List.of(TapToOpenTest.finger(List.of(width - 20, 240), List.of(press(0), pause(50), release(0)))));
        expectMenu(d, "none", "a tap beside the menu");
        WebDriver.sleep(500);
        if (! panelOpen(d))
            throw new AssertionError("The tap that closed the menu closed the panel under it too");
        System.out.println("  ok   a finger resting on a row opens its menu and no view, and a tap beside closes the menu alone");

        d.performActions(List.of(TapToOpenTest.finger(List.of(40, drive[1]), List.of(press(0), pause(900), release(0)))));
        expectMenu(d, ROW_MENU + ADD, "a finger resting on Drive again");
        // another row, at a place the menu leaves in sight
        List<?> free = (List<?>) d.script("for (const row of document.querySelectorAll('.app-navigation .menu-item[data-id]')) {"
                + " const b = row.getBoundingClientRect(), x = Math.round(b.left + 20), y = Math.round(b.top + b.height / 2);"
                + " if (row.dataset.id != 'Drive' && row.contains(document.elementFromPoint(x, y))) return [x, y, row.dataset.id]; }"
                + " return null;");
        if (free == null)
            throw new AssertionError("With Drive's menu open no other row is in sight to tap");
        d.performActions(List.of(TapToOpenTest.finger(List.of(free.get(0), free.get(1)), List.of(press(0), pause(50), release(0)))));
        expectMenu(d, "none", "a tap on " + free.get(2) + " with Drive's menu open");
        WebDriver.sleep(500);
        expectView(d, "Drive", "a tap on " + free.get(2) + " that closed Drive's menu");
        if (! panelOpen(d))
            throw new AssertionError("The tap on " + free.get(2) + " that closed Drive's menu closed the panel too");
        System.out.println("  ok   a tap on another row closes the menu and opens nothing");

        int[] sync = row(d, "Sync");
        d.performActions(List.of(TapToOpenTest.finger(List.of(sync[0], sync[1]), List.of(press(0),
                to(sync[0], sync[1] - 40, 60), to(sync[0], sync[1] - 160, 120), pause(100), release(0)))));
        WebDriver.sleep(700);
        expectMenu(d, "none", "a finger that travels at once");
        awaitRows(d, want, "a finger that travels at once");
        expectView(d, "Drive", "a finger that travels at once");
        Object scrolled = d.script("const l = document.querySelector('.app-navigation .nav-list');"
                + " const at = Math.round(l.scrollTop); l.scrollTop = 0; return at + ' of ' + (l.scrollHeight - l.clientHeight);");
        System.out.println("  ok   a finger that travels at once moves no row and opens nothing (the list scrolled " + scrolled + ")");

        // two rows in sight with the list at its top, so that looking one up doesn't scroll the other away,
        // and the place it is taken to clear of the list's end, where a drag scrolls the list on
        int[] from = row(d, "Drive"), end = row(d, "Sync");
        d.performActions(List.of(TapToOpenTest.finger(List.of(from[0], from[1]), List.of(press(0), pause(700),
                to(from[0], from[1] + 20, 80), to(end[0], end[1], 300), pause(250), release(0)))));
        move(want, "Drive", "Trash");
        awaitRows(d, want, "a finger that rested on Drive and then travelled to Sync's place");
        expectMenu(d, "none", "a row moved by a finger");
        WebDriver.sleep(500);
        expectView(d, "Drive", "a row moved by a finger");
        System.out.println("  ok   a finger that rests and then travels moves the row, and opens nothing");

        int[] more = row(d, null);
        WebDriver.sleep(500);
        for (String menu : List.of(MORE_MENU, "none")) {
            d.performActions(List.of(TapToOpenTest.finger(List.of(40, more[1]), List.of(press(0), pause(50), release(0)))));
            expectMenu(d, menu, "a tap on More");
            WebDriver.sleep(500);
        }
        System.out.println("  ok   a tap on More opens its menu, and a second one closes it");
    }

    /** A file a later version wrote: the usual rows, a change refused and said so, the file as it was. */
    static void newerFile(WebDriver d, String engine, String url, Fixtures.Account me) {
        List<String> usual = List.of("Launcher", "Drive", "SharedWith", "Sync", "Mount", "NewsFeed", "Social", "Calendar", "AddressBook", "Trash");
        d.script("window.__written = null; const c = " + Page.VUE + ".root().$store.state.context;"
                + " peergos.shared.user.App.init(c, 'launcher').thenCompose(l => l.writeInternal(peergos.client.PathUtils.directoryToPath(['sidebar.json']),"
                + " convertToByteArray(new TextEncoder().encode(arguments[0])))).thenApply(() => { window.__written = 'ok'; })"
                + ".exceptionally(t => { window.__written = 'failed: ' + t; }); return 1;", NEWER);
        Object written = d.waitUntil("the newer file to be written", () -> d.scriptQuiet("return window.__written;"), 60_000);
        if (! "ok".equals(written))
            throw new IllegalStateException("The newer file wasn't written: " + written);
        // found while saving, by a page that read the file before it was the newer one
        removeRow(d, engine, "Drive");
        expectToast(d, "a change to a file found to be newer while saving");
        awaitRows(d, usual, "a file found to be newer while saving");
        Page.logout(d);
        signIn(d, url, me);
        awaitRows(d, usual, "a file a later version wrote");
        removeRow(d, engine, "Drive");
        expectToast(d, "a change to a file a later version wrote");
        awaitRows(d, usual, "a change refused");
        if (! Boolean.TRUE.equals(saved(d, "text === a[0]", NEWER)))
            throw new AssertionError("The file a later version wrote was changed: it holds " + saved(d, "text"));
        System.out.println("  ok   a file a later version wrote shows the usual rows, refuses a change and is left as it was");
    }

    static void signIn(WebDriver d, String url, Fixtures.Account me) {
        d.navigate(url + "/");
        d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
        Page.login(d, me.name(), me.password());
        Page.gotoDrive(d);
        // nothing to wait for where the sidebar keeps no arrangement
        d.waitForScript("the saved sidebar to be read", "(" + Page.VUE + ".root().$store.state.sidebar || {loaded: true}).loaded", 60_000);
    }

    /** An app that opens from the launcher, with a picture of its own. */
    static void install(Path jar, String url, Fixtures.Account me) throws Exception {
        Path local = Temp.directory("peergos-sidebar-app-");
        Path manifest = local.resolve("peergos-app.json");
        Files.writeString(manifest, String.join("\n", "{",
                "  \"displayName\": \"" + APP_SHOWN + "\",",
                "  \"name\": \"" + APP + "\",",
                "  \"description\": \"opens from the sidebar\",",
                "  \"version\": \"1.0.0\",",
                "  \"author\": \"peergos\",",
                "  \"appIcon\": \"icon.png\",",
                "  \"launchable\": true,",
                "  \"folderAction\": false,",
                "  \"permissions\": []",
                "}", ""));
        Path index = local.resolve("index.html");
        Files.writeString(index, "<!doctype html><html><head><meta charset=\"utf-8\"><title>" + APP
                + "</title></head><body><p id=\"ready\">ready-" + APP + "</p></body></html>\n");
        Path png = local.resolve("icon.png");
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = image.createGraphics();
        g.setColor(new java.awt.Color(0x2e7d32));
        g.fillRect(0, 0, 64, 64);
        g.dispose();
        javax.imageio.ImageIO.write(image, "png", png.toFile());
        try {
            Fixtures.commands(jar, url, me.name(), me.password(), "mkdir .apps");
        } catch (IllegalStateException alreadyThere) {
            // signing in makes it
        }
        Fixtures.commands(jar, url, me.name(), me.password(), "cd .apps", "mkdir " + APP, "cd " + APP,
                "put " + manifest.toAbsolutePath(), "mkdir assets", "cd assets", "put " + index.toAbsolutePath(), "put " + png.toAbsolutePath());
    }

    // ------------------------------------------------------------------ what the sidebar shows

    static String rows(WebDriver d) {
        return String.valueOf(d.script("return [...document.querySelectorAll('.app-navigation .menu-item[data-id]')].map(m => m.dataset.id).join(',');"));
    }

    static void awaitRows(WebDriver d, List<String> want, String after) {
        String wanted = String.join(",", want);
        try {
            d.waitUntil("the rows", () -> wanted.equals(rows(d)) ? true : null, 20_000);
        } catch (IllegalStateException e) {
            throw new AssertionError("After " + after + " the sidebar's rows should be " + wanted + ", and are " + rows(d));
        }
    }

    /** The middle of a row and its height, by the view or app it is for; of the More row for null. */
    static int[] row(WebDriver d, String id) {
        List<?> p = (List<?>) d.script("const r = document.querySelector('.app-navigation ' + (arguments[0] == null ? '.nav-more' : '.menu-item[data-id=\"' + arguments[0] + '\"]'));"
                + " if (! r) return null; r.scrollIntoView({block: 'nearest'}); const b = r.getBoundingClientRect();"
                + " return [Math.round(b.left + b.width / 2), Math.round(b.top + b.height / 2), Math.round(b.height)];", id);
        if (p == null)
            throw new AssertionError("The sidebar has no row of its own for " + (id == null ? "More" : id) + ": its rows are [" + rows(d) + "]");
        return new int[] {((Number) p.get(0)).intValue(), ((Number) p.get(1)).intValue(), ((Number) p.get(2)).intValue()};
    }

    static void expectNoMore(WebDriver d, String with) {
        if (! Boolean.TRUE.equals(d.script("return document.querySelector('.app-navigation .nav-more') == null;")))
            throw new AssertionError("The sidebar has a More row with " + with);
    }

    /** Between the rows and the storage line, or the crest where the rows leave no room. */
    static int[] emptyPlace(WebDriver d) {
        List<?> p = (List<?>) d.script("const l = document.querySelector('.app-navigation .nav-list').getBoundingClientRect(),"
                + " s = document.querySelector('.app-navigation .navigation-storage').getBoundingClientRect(),"
                + " c = document.querySelector('.app-navigation .logo').getBoundingClientRect();"
                + " return s.top - l.bottom > 12 ? [36, Math.round((l.bottom + s.top) / 2)] : [Math.round(c.left + c.width / 2), Math.round(c.top + c.height / 2)];");
        return new int[] {((Number) p.get(0)).intValue(), ((Number) p.get(1)).intValue()};
    }

    /** The open menu's lines, a divider as --, or none. */
    static String menu(WebDriver d) {
        return String.valueOf(d.script("const m = document.querySelector('.app-navigation .nav-menu'); return m == null ? 'none' : [...m.querySelectorAll('li')]"
                + ".map(li => li.getAttribute('role') == 'separator' ? '--' : li.textContent.trim()).join(' | ');"));
    }

    static void expectMenu(WebDriver d, String want, String after) {
        try {
            d.waitUntil("the menu", () -> want.equals(menu(d)) ? true : null, 10_000);
        } catch (IllegalStateException e) {
            throw new AssertionError("After " + after + " the sidebar's menu should be [" + want + "], and is [" + menu(d) + "]");
        }
    }

    static int[] entry(WebDriver d, String label) {
        List<?> p = (List<?>) d.script("const li = [...document.querySelectorAll('.app-navigation .nav-menu li[role=menuitem]')].find(li => li.textContent.trim() === arguments[0]);"
                + " const b = li.getBoundingClientRect(); return [Math.round(b.left + b.width / 2), Math.round(b.top + b.height / 2)];", label);
        return new int[] {((Number) p.get(0)).intValue(), ((Number) p.get(1)).intValue()};
    }

    static void pick(WebDriver d, String label) {
        d.script("[...document.querySelectorAll('.app-navigation .nav-menu li[role=menuitem]')].find(li => li.textContent.trim() === arguments[0]).click(); return 1;", label);
    }

    static void addFromTile(WebDriver d) {
        List<String> tile = AppShortcutTest.menu(d, APP_SHOWN, false);
        if (! tile.contains("Add to sidebar"))
            throw new AssertionError("The app's menu in the launcher has no Add to sidebar: " + tile);
        d.script("[...document.querySelectorAll('#appMenu li')].find(li => li.textContent.trim() === 'Add to sidebar').click(); return 1;");
    }

    static void removeRow(WebDriver d, String engine, String id) {
        rightClick(d, engine, row(d, id));
        d.waitForScript("the menu of " + id, "document.querySelector('.app-navigation .nav-menu')", 10_000);
        pick(d, "Remove from sidebar");
    }

    /** The focus, as the text of the button or menu entry that has it. */
    static void expectFocus(WebDriver d, String want, String on) {
        String at = "(document.activeElement.closest('.menu-item[data-id]') || {dataset: {}}).dataset.id || document.activeElement.textContent.trim()";
        try {
            d.waitUntil("the focus", () -> want.equals(d.script("return " + at + ";")) ? true : null, 10_000);
        } catch (IllegalStateException e) {
            throw new AssertionError("With " + on + " the focus should be on " + want + ", and is on " + d.script("return " + at + " + ' (' + document.activeElement.tagName + ')';"));
        }
    }

    static String view(WebDriver d) {
        return Page.VUE + ".root().$store.state.currentView";
    }

    static void expectView(WebDriver d, String want, String what) {
        Object at = d.script("return " + view(d) + ";");
        if (! want.equals(at))
            throw new AssertionError("After " + what + " the view should still be " + want + ", and is " + at);
    }

    static void expectToast(WebDriver d, String after) {
        try {
            d.waitForScript("the newer version message", "[...document.querySelectorAll('.Vue-Toastification__toast')]"
                    + ".some(t => t.textContent.includes('arranged with a newer version of Peergos'))", 30_000);
        } catch (IllegalStateException e) {
            throw new AssertionError("After " + after + " nothing says a newer version arranged the sidebar: the messages are ["
                    + d.script("return [...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.textContent.trim()).join(' | ');") + "]");
        }
        d.script("document.querySelectorAll('.Vue-Toastification__toast').forEach(t => t.click()); return 1;");
        d.waitForScript("the message to go", "! document.querySelector('.Vue-Toastification__toast')", 30_000);
    }

    static boolean panelOpen(WebDriver d) {
        return Boolean.TRUE.equals(d.script("return " + Page.VUE + ".root().$store.state.isSidebarOpen;"));
    }

    static void openPanel(WebDriver d) {
        if (! panelOpen(d))
            MobileNavTest.toggleSidebar(d);
        d.waitForScript("the panel to be open", "getComputedStyle(document.querySelector('.app-navigation')).opacity == '1'", 30_000);
    }

    // ------------------------------------------------------------------ what is saved

    /** What an expression makes of the saved file: text is what it holds, j that as JSON, a the arguments.
     *  Read by the page and compared there: a driver hands a string back with its quotes escaped. */
    static Object saved(WebDriver d, String expression, Object... args) {
        d.script("window.__sidebarFile = null; const a = arguments, c = " + Page.VUE + ".root().$store.state.context;"
                + " peergos.shared.user.App.init(c, 'launcher').thenCompose(l => l.readInternal(peergos.client.PathUtils.directoryToPath(['sidebar.json'])))"
                + ".thenApply(data => { const text = new TextDecoder().decode(data); let j = {}; try { j = JSON.parse(text); } catch (e) {}"
                + " window.__sidebarFile = [" + expression + "]; }).exceptionally(t => { window.__sidebarFile = ['unread: ' + t]; }); return 1;", args);
        return ((List<?>) d.waitUntil("the saved sidebar", () -> d.scriptQuiet("return window.__sidebarFile;"), 60_000)).get(0);
    }

    /** The saved order and what is taken off, as "a,b,c / x,y". */
    static void awaitSaved(WebDriver d, String want) {
        String layout = "(j.order || []).join(',') + ' / ' + (j.hidden || []).join(',')";
        try {
            d.waitUntil("the saved sidebar to change", () -> want.equals(saved(d, layout)) ? true : null, 30_000);
        } catch (IllegalStateException e) {
            throw new AssertionError("The saved sidebar should be [" + want + "], and is [" + saved(d, layout) + "]");
        }
    }

    /** Moves a name to just before another, or to the end. */
    static void move(List<String> rows, String name, String before) {
        rows.remove(name);
        rows.add(before == null ? rows.size() : rows.indexOf(before), name);
    }

    // ------------------------------------------------------------------ input

    static Map<String, Object> to(int x, int y, int ms) {
        return Map.of("type", "pointerMove", "x", x, "y", y, "origin", "viewport", "duration", ms);
    }

    static Map<String, Object> press(int button) {
        return Map.of("type", "pointerDown", "button", button);
    }

    static Map<String, Object> release(int button) {
        return Map.of("type", "pointerUp", "button", button);
    }

    static Map<String, Object> pause(int ms) {
        return Map.of("type", "pause", "duration", ms);
    }

    /** A row pressed with the mouse, carried to another row's place and let go there; with a key, that key
     *  is pressed while the row is still held. */
    static void drag(WebDriver d, String id, String onto, String key) {
        int[] from = row(d, id), end = row(d, onto);
        int step = end[1] > from[1] ? 20 : -20;
        List<Map<String, Object>> mouse = new ArrayList<>(List.of(press(0), to(from[0], from[1] + step, 80), to(end[0], end[1], 250), pause(250)));
        List<Map<String, Object>> keyboard = new ArrayList<>(List.of(pause(0), pause(0), pause(0), pause(0), pause(0)));
        if (key != null) {
            mouse.addAll(List.of(pause(100), pause(100)));
            keyboard.addAll(List.of(Map.of("type", "keyDown", "value", key), Map.of("type", "keyUp", "value", key)));
        }
        mouse.add(release(0));
        d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(from[0], from[1]), mouse),
                Map.of("type", "key", "id", "keyboard", "actions", keyboard)));
    }

    static void click(WebDriver d, int[] at) {
        d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(at[0], at[1]), List.of(press(0), release(0)))));
    }

    /** A right-click. Safari's driver may send none: there the event a right-click makes is sent instead. */
    static void rightClick(WebDriver d, String engine, int[] at) {
        d.script("window.__menuAsked = false; window.addEventListener('contextmenu', () => { window.__menuAsked = true; }, {capture: true, once: true}); return 1;");
        d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(at[0], at[1]), List.of(press(2), release(2)))));
        if (Browsers.engine(engine) != Browsers.Engine.SAFARI || Boolean.TRUE.equals(d.script("return window.__menuAsked;")))
            return;
        System.out.println("  note: " + engine + "'s driver sent no right-click, so its event is sent in its place");
        d.script("document.elementFromPoint(arguments[0], arguments[1]).dispatchEvent(new MouseEvent('contextmenu',"
                + " {bubbles: true, cancelable: true, button: 2, clientX: arguments[0], clientY: arguments[1]})); return 1;", at[0], at[1]);
    }

    /** Shift+F10. Safari's driver may send another key for it: there the event a keyboard makes is sent instead. */
    static void shiftF10(WebDriver d, String engine) {
        d.script("const pressed = window.__pressed = []; window.addEventListener('keydown', e => pressed.push((e.shiftKey ? 'Shift+' : '') + e.key), true); return 1;");
        keys(d, "+" + SHIFT, F10, "-" + SHIFT);
        Object pressed = d.script("return window.__pressed.join(' ');");
        if (Browsers.engine(engine) != Browsers.Engine.SAFARI || String.valueOf(pressed).contains("Shift+F10"))
            return;
        System.out.println("  note: " + engine + "'s driver sent [" + pressed + "] for Shift+F10, so its event is sent in its place");
        d.script("document.activeElement.dispatchEvent(new KeyboardEvent('keydown', {key: 'F10', shiftKey: true, bubbles: true, cancelable: true})); return 1;");
    }

    /** Keys pressed one after another; +key holds one down and -key lets it go. */
    static void keys(WebDriver d, String... keys) {
        List<Map<String, Object>> actions = new ArrayList<>();
        for (String k : keys) {
            if (k.length() > 1 && k.startsWith("+"))
                actions.add(Map.of("type", "keyDown", "value", k.substring(1)));
            else if (k.length() > 1 && k.startsWith("-"))
                actions.add(Map.of("type", "keyUp", "value", k.substring(1)));
            else {
                actions.add(Map.of("type", "keyDown", "value", k));
                actions.add(Map.of("type", "keyUp", "value", k));
            }
        }
        d.performActions(List.of(Map.of("type", "key", "id", "keyboard", "actions", actions)));
    }
}
