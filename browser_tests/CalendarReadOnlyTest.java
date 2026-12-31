import java.nio.file.*;
import java.util.*;

/** A calendar opened read-only by someone else: seen, and not writable from there.
 *
 *  The owner makes a read-only secret link to a calendar's directory, through the same call the
 *  share dialog makes, then signs out - so what opens the link is a browser with no account in
 *  it, the same stranger a second browser would have been. The owner's entry is on the grid, the
 *  calendar carries the read-only mark, its entries offer no edit, and a save forged from inside
 *  that frame - the one way round the app's own restraint - puts nothing in the owner's
 *  directory, because the host has no write access to grant. The owner signs back in at the end
 *  to say so from their own side.
 *
 *  One browser rather than two: safaridriver pairs a session to the one Safari on the machine
 *  and refuses a second, and this is the engine macos is tested on.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarReadOnlyTest.java [engine] [url]
 */
public class CalendarReadOnlyTest {
    static Fixtures.Account me;

    static final String TITLE = "Read only there";

    /** The calendar view, stashed as window.__cal. A guest has no nav to click: the view comes up
     *  from the path alone, and its root element is its transition's, so it is found in the
     *  mounted tree rather than on an element - the shortcut the shared helper takes for a
     *  signed-in account. */
    static final String CALENDAR_VIEW = "(() => {"
            + "  let root = null;"
            + "  root = " + Page.VUE + ".root();"
            + "  const stack = root ? [root] : [];"
            + "  while (stack.length) {"
            + "    const c = stack.pop();"
            + "    if (typeof c.downloadIcsFile === 'function') { window.__cal = c; return true; }"
            + "    " + Page.VUE + ".children(c).forEach(k => stack.push(k));"
            + "  }"
            + "  return false; })()";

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
        Path downloads = Temp.directory("peergos-calendar-readonly-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            CalendarApp.monthView(d);
            String calendar = CalendarApp.directoryOf(d, me.name());

            CalendarApp.newEntry(d, "add-menu-event", "event-modal-backdrop");
            CalendarApp.inFrame(d, CalendarApp.setField("event-title", TITLE) + "return 1;");
            CalendarApp.save(d, "event-save", "event-modal-backdrop");
            java.time.LocalDate today = java.time.LocalDate.now();
            String month = calendar + "/" + today.getYear() + "/" + today.getMonthValue();
            String stored = CalendarApp.awaitFileSaying(d, month, "SUMMARY:" + TITLE);
            List<String> before = CalendarApp.list(d, month);
            System.out.println("owner's entry stored under " + month);

            // --- a read-only link to the calendar's directory, as the share dialog makes it ----
            String shared = "/" + me.name() + "/.apps/calendar/data/" + calendar;
            d.script("window.__link = null; window.__linkErr = null;"
                    + "let context = " + Page.VUE + ".root().$store.state.context;"
                    + "context.createSecretLink(arguments[0] + '/', false, java.util.Optional.empty(), '', '', true)"
                    + "  .thenApply(props => { window.__link = context.getLinkString(props); })"
                    + "  .exceptionally(t => { window.__linkErr = String(t); });", shared);
            d.waitForScript("the link", "window.__link || window.__linkErr", 120_000);
            Object linkError = d.script("return window.__linkErr");
            if (linkError != null)
                throw new IllegalStateException("Could not make the link: " + linkError);
            String link = String.valueOf(d.script("return window.__link"));
            System.out.println("read-only link made");

            // --- and now a stranger, in the same browser with the account signed out ----------
            Page.logout(d);
            d.navigate(url + "/" + link + "?open=true");
            d.waitForScript("the linked folder", "!!" + Page.VUE + ".root()"
                    + " && " + Page.VUE + ".root().$store.state.context != null", 120_000);
            // The same mark signing in waits for: if it is still here the sign out did nothing,
            // and everything below would be the owner looking at their own calendar.
            if (Boolean.TRUE.equals(d.script("return /upgrade/i.test(document.body.innerText);")))
                throw new AssertionError("The link opened with the owner still signed in, so nothing"
                        + " below is about what a stranger can do");
            // Opened the way the drive opens a folder in an app: by its path, the link kept.
            d.script("let stack = [" + Page.VUE + ".root()];"
                    + "while (stack.length) {"
                    + "  let c = stack.pop();"
                    + "  if (typeof c.openFileOrDir === 'function') { c.openFileOrDir('Calendar', arguments[0], {filename: ''}); return; }"
                    + "  " + Page.VUE + ".children(c).forEach(k => stack.push(k));"
                    + "}"
                    + "throw new Error('no component that opens a path in an app');", shared);
            d.waitForScript("the calendar view", CALENDAR_VIEW, 120_000);
            d.waitForScript("the calendar frame", "!!document.querySelector('" + CalendarApp.FRAME + "')", 60_000);
            CalendarApp.waitInFrame(d, "the calendar app to load",
                    "(document.getElementById('load-progress') || {}).dataset?.pending === '0'"
                            + " && !!document.querySelector('[role=\"gridcell\"]')", 120_000);
            CalendarApp.waitInFrame(d, "the owner's entry on the stranger's grid",
                    "Array.from(document.querySelectorAll('[data-search-event-id]'))"
                            + ".some(el => el.textContent.indexOf(" + CalendarApp.quote(TITLE) + ") !== -1)", 120_000);
            System.out.println("  ok   the link shows the owner's entry to someone with no account");
            // no list of calendars is behind the link, so a refresh reads this one again
            CalendarApp.inFrame(d, "document.querySelectorAll('[data-search-event-id]').forEach(el => el.dataset.before = '');"
                    + CalendarApp.click("overflow-refresh-button") + "return 1;");
            CalendarApp.waitInFrame(d, "the owner's entry after a refresh",
                    "Array.from(document.querySelectorAll('[data-search-event-id]:not([data-before])'))"
                            + ".some(el => el.textContent.indexOf(" + CalendarApp.quote(TITLE) + ") !== -1)", 60_000);
            System.out.println("  ok   and shows it after a refresh too");

            boolean marked = Boolean.TRUE.equals(CalendarApp.inFrame(d,
                    "return document.querySelectorAll('.calendar-readonly-badge').length === 1;"));
            if (! marked)
                throw new AssertionError("The linked calendar does not carry the read-only mark");
            boolean offered = Boolean.TRUE.equals(CalendarApp.inFrame(d,
                    "let chip = Array.from(document.querySelectorAll('[data-search-event-id]'))"
                            + "  .find(el => el.textContent.indexOf(" + CalendarApp.quote(TITLE) + ") !== -1);"
                            + "chip.click();"
                            + "return new Promise(r => setTimeout(() => {"
                            + "  let edit = document.getElementById('popover-edit');"
                            + "  r(!!edit && edit.offsetParent !== null && !edit.disabled); }, 800));"));
            if (offered)
                throw new AssertionError("The popover offers Edit on an entry the reader cannot write");
            System.out.println("  ok   marked read-only, and the entry offers no edit");

            // What a tampered frame could do: ask the host to write into the owner's month.
            String sharedName = String.valueOf(d.script(
                    "return window.__cal.calendarProperties.calendars[0].name;"));
            CalendarApp.inFrame(d,
                    "window.parent.postMessage({type: 'save', calendarName: " + CalendarApp.quote(sharedName)
                            + ", year: " + today.getYear() + ", month: " + today.getMonthValue()
                            + ", isRecurring: false, isTask: false, Id: 'forged-by-reader',"
                            + " item: 'BEGIN:VCALENDAR\\r\\nBEGIN:VEVENT\\r\\nUID:forged-by-reader\\r\\n"
                            + "DTSTART:20260401T100000Z\\r\\nSUMMARY:forged\\r\\nEND:VEVENT\\r\\nEND:VCALENDAR\\r\\n'}, '*');"
                            + "return 1;");
            WebDriver.sleep(5000);

            // --- the owner again, to say what their own directory holds ----------------------
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            List<String> after = CalendarApp.list(d, month);
            if (after.contains("forged-by-reader.ics") || ! new HashSet<>(after).equals(new HashSet<>(before)))
                throw new AssertionError("A save forged in the reader's frame changed the owner's month: "
                        + before + " became " + after);
            System.out.println("  ok   a save forged in the reader's frame writes nothing in the owner's calendar");

            // --- and a link to one entry rather than the whole calendar ----------------------
            // The share dialog offers this too, and it opens the entry rather than the drive it
            // sits in. There is no account in a link, so it is shown and nothing is imported.
            String entryPath = "/" + me.name() + "/.apps/calendar/data/" + month + "/" + stored;
            d.script("window.__one = null; window.__oneErr = null;"
                    + "let ctx = " + Page.VUE + ".root().$store.state.context;"
                    + "ctx.createSecretLink(arguments[0], false, java.util.Optional.empty(), '', '', true)"
                    + "  .thenApply(props => { window.__one = ctx.getLinkString(props); })"
                    + "  .exceptionally(t => { window.__oneErr = String(t); });", entryPath);
            d.waitForScript("the entry's own link", "window.__one || window.__oneErr", 120_000);
            Object oneErr = d.script("return window.__oneErr");
            if (oneErr != null)
                throw new AssertionError("Could not make a link to a single entry: " + oneErr);
            String entryLink = String.valueOf(d.script("return window.__one"));

            Page.logout(d);
            d.navigate(url + "/" + entryLink + "?open=true");
            d.waitForScript("the calendar frame", "!!document.querySelector('" + CalendarApp.FRAME + "')", 120_000);
            CalendarApp.waitInFrame(d, "the entry drawn from its own link",
                    "Array.from(document.querySelectorAll('[data-search-event-id]'))"
                            + ".some(el => el.textContent.indexOf(" + CalendarApp.quote(TITLE) + ") !== -1)", 120_000);
            System.out.println("  ok   a link to one entry opens it rather than the drive");
            // Checked on the page, not inside the frame: the host raises the spinner before the
            // frame exists and only the frame can say the first paint is done, so an entry can be
            // drawn correctly and still be sitting under a spinner nobody takes down.
            d.waitForScript("the host's spinner to go",
                    CALENDAR_VIEW + " && !window.__cal.busy && !window.__cal.showSpinner", 60_000);
            System.out.println("  ok   and the spinner over it comes down");
            // The link was sent to show one entry, so that entry's detail is what a reader
            // should be looking at - not a month they have to hunt through for it.
            CalendarApp.waitInFrame(d, "the entry's own detail",
                    "document.getElementById('event-popover').classList.contains('open')"
                            + " && document.getElementById('popover-title').textContent.indexOf("
                            + CalendarApp.quote(TITLE) + ") !== -1", 60_000);
            System.out.println("  ok   and its detail is open, without being asked for");
            boolean summary = Boolean.TRUE.equals(CalendarApp.inFrame(d,
                    "let m = document.getElementById('import-summary-modal-backdrop');"
                            + "return !!m && m.classList.contains('open');"));
            if (summary)
                throw new AssertionError("A reader with no account was told what had been imported,"
                        + " when nothing was written and there is nowhere it could have been written to");
            System.out.println("  ok   and shows it without claiming to have imported anything");

            // It can come with a time grid only just drawn, as on a calendar left on Day. The grid lays its
            // hours out in the next frame, and scrolls to its morning then: the entry has to stay in sight.
            CalendarApp.inFrame(d, "document.getElementById('popover-close').click(); addEventListener('message', () =>"
                    + " document.querySelector('#view-menu [data-view=\"timeGridDay\"]').click(), {once: true, capture: true}); return 1;");
            d.script("document.querySelector('" + CalendarApp.FRAME + "').contentWindow.postMessage("
                    + "{type: 'importICSFile', loadCalendarAsGuest: true, contents: arguments[0]}, '*'); return 1;",
                    String.join("\r\n", "BEGIN:VCALENDAR", "BEGIN:VEVENT", "UID:late-entry",
                            "DTSTART:" + today.toString().replace("-", "") + "T220000", "SUMMARY:Late entry", "END:VEVENT", "END:VCALENDAR", ""));
            String late = "Array.from(document.querySelectorAll('#calendar[data-view=\"timeGridDay\"] [data-search-event-id]')).find(el => el.textContent.includes('Late entry'))";
            CalendarApp.waitInFrame(d, "the late entry on its day", late, 20_000);
            WebDriver.sleep(1000);
            Object shown = CalendarApp.inFrame(d, "let r = " + late + ".getBoundingClientRect(), detail = document.getElementById('event-popover').classList.contains('open')"
                    + " && document.getElementById('popover-title').textContent; return 'detail ' + detail"
                    + " + (r.top > 0 && r.bottom <= innerHeight ? ', in sight' : ', at ' + r.top + ' of ' + innerHeight);");
            if (! "detail Late entry, in sight".equals(shown))
                throw new AssertionError("A late entry should be in sight with its detail open: " + shown);
            System.out.println("  ok   a late entry on a day only just drawn is still in sight beside its detail");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }
}
