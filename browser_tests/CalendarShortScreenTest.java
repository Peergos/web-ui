import java.nio.file.*;
import java.time.*;
import java.time.format.*;
import java.util.*;

/** The calendar on a screen too short to hold its bars and a grid at once, as a phone on its side
 *  is. Fitted to that height, Week has about 30px for its hours and Month's weeks lie over each
 *  other.
 *
 *  So there the view takes the height of the screen, Month what its six weeks need, and the page
 *  scrolls the bars away above it. A pull down then refreshes only from the top of the page. What
 *  is placed on the page beside a day or a button closes when the page scrolls under it, and an
 *  entry's details follow it until it no longer shows.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarShortScreenTest.java [engine] [url]
 */
public class CalendarShortScreenTest {

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    /** Picks a view from the toolbar, scrolls the page to its end, and says what is on screen. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> shown(WebDriver d, String view, String type) {
        CalendarApp.inFrame(d, "Array.from(document.querySelectorAll('#calendar [role=\"tab\"]'))"
                + ".find(t => t.textContent.trim() === arguments[0]).click(); return 1;", view);
        CalendarApp.waitInFrame(d, view + " to be drawn",
                "document.querySelector('#calendar[data-view=\"" + type + "\"] [role=\"columnheader\"]')", 20_000);
        return (Map<String, Object>) CalendarApp.inFrame(d, "const column = document.getElementById('main-column');"
                + "column.scrollTop = column.scrollHeight;"
                + "const view = document.querySelector('#calendar > :last-child').getBoundingClientRect();"
                + "const weeks = [...document.querySelectorAll('#calendar [role=\"gridcell\"][data-date]')]"
                + "    .map(c => c.getBoundingClientRect().height);"
                + "return {screen: innerHeight, top: Math.round(view.top), bottom: Math.round(view.bottom),"
                + "    names: Math.round(document.querySelector('#calendar [role=\"columnheader\"]').getBoundingClientRect().top),"
                + "    week: Math.round(Math.min(...weeks))};");
    }

    /** A mouse click at a point in the app's frame. Firefox's driver takes it in the frame; the others
     *  take it on the page, where the frame is, and pass it in. */
    static void realClick(WebDriver d, List<?> inFrame) {
        double x = ((Number) inFrame.get(0)).doubleValue(), y = ((Number) inFrame.get(1)).doubleValue();
        boolean fromFrame = d instanceof MarionetteDriver;
        if (fromFrame) {
            d.switchToFrame(CalendarApp.FRAME);
        } else {
            List<?> frame = (List<?>) d.script("const f = document.querySelector(arguments[0]);"
                    + " const b = f.getBoundingClientRect(); return [b.left + f.clientLeft, b.top + f.clientTop];", CalendarApp.FRAME);
            x += ((Number) frame.get(0)).doubleValue();
            y += ((Number) frame.get(1)).doubleValue();
        }
        try {
            d.performActions(List.of(Map.of("type", "pointer", "id", "mouse", "parameters", Map.of("pointerType", "mouse"),
                    "actions", List.of(
                            Map.of("type", "pointerMove", "origin", "viewport", "duration", 0, "x", Math.round(x), "y", Math.round(y)),
                            Map.of("type", "pointerDown", "button", 0),
                            Map.of("type", "pointerUp", "button", 0)))));
        } finally {
            if (fromFrame)
                d.switchToTop();
        }
    }

    static long n(Map<String, Object> shown, String key) {
        return ((Number) shown.get(key)).longValue();
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        String user = "sideways" + (System.currentTimeMillis() % 100000);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-calendar-short-"), headless)) {
            Fixtures.signUp(url, user, CalendarLiveShareTest.PASSWORD);
            CalendarLiveShareTest.signIn(d, url, user);
            d.setWindowRect(900, 400);
            CalendarApp.open(d);

            Map<String, Object> week = shown(d, "Week", "timeGridWeek");
            long screen = n(week, "screen");
            // shorter than Month's six weeks, so that what keeps them apart below is their own rule
            if (screen >= 350)
                throw new IllegalStateException("The window should have left the calendar a short screen: " + week);
            // the view from the top of the screen to its foot, its day names included
            if (n(week, "top") < 0 || n(week, "names") < 0 || n(week, "bottom") > screen || n(week, "bottom") - n(week, "top") < screen - 16)
                throw new AssertionError("Scrolled to, Week should fill a short screen, day names and all: " + week);
            System.out.println("  ok   Week fills a short screen, under bars that scroll away: " + week);

            Map<String, Object> month = shown(d, "Month", "dayGridMonth");
            // six weeks' worth, however short the screen
            if (n(month, "week") < 45 || n(month, "bottom") - n(month, "top") < 350)
                throw new AssertionError("A week of Month needs room for a date and what is under it: " + month);
            System.out.println("  ok   Month keeps its weeks tall enough to read: " + month);

            // An entry's details, a menu and a day's "+N" list are placed on the page. A scroll of the column
            // closes the list and a menu, and the details once their entry no longer shows. Closing the list gives
            // the focus back to its "+N", in the first week here and off the screen once scrolled, which the
            // browser would bring back: the column keeps its place.
            LocalDate first = LocalDate.now().withDayOfMonth(1), last = first.plusMonths(1).minusDays(1);
            String dir = CalendarApp.directoryOf(d, user) + "/" + first.getYear() + "/" + first.getMonthValue();
            for (int i = 0; i <= 7; i++) {
                LocalDate on = i == 0 ? last : i == 7 ? first.plusDays(1) : first;
                CalendarApp.write(d, dir, "short-" + i + ".ics", String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
                        "PRODID:-//browser test//EN", "BEGIN:VEVENT", "UID:short-" + i, "DTSTAMP:20260101T090000Z",
                        "DTSTART;VALUE=DATE:" + on.format(DateTimeFormatter.BASIC_ISO_DATE),
                        "DTEND;VALUE=DATE:" + on.plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE),
                        "SUMMARY:" + (i == 0 ? "Last" : i == 7 ? "Alone" : "Crowd " + i), "END:VEVENT", "END:VCALENDAR", ""));
            }
            CalendarEmptyTest.refresh(d);
            String more = "Array.from(document.querySelectorAll('#calendar [role=\"gridcell\"] *'))"
                    + ".find(e => e.children.length === 0 && /^\\+\\s?\\d/.test(e.textContent.trim()))";
            String list = "document.querySelector('[id^=\"fc:\"][id*=\":popover-\"]')";
            String column = "document.getElementById('main-column')";
            String chip = "document.querySelector('[data-search-event-id=\"short-0\"]')";
            String open = "document.getElementById('event-popover').classList.contains('open')";
            CalendarApp.waitInFrame(d, "a day with more than it shows", more, 30_000);
            CalendarApp.waitInFrame(d, "the month's last entry", chip, 30_000);
            // the details follow their entry while it shows, and close once it doesn't
            CalendarApp.inFrame(d, "const c = " + column + ", b = " + chip + ".getBoundingClientRect(), v = c.getBoundingClientRect();"
                    + " c.scrollTop += (b.top + b.bottom) / 2 - (v.top + v.bottom) / 2; return 1;");
            WebDriver.sleep(500);
            CalendarApp.openPopover(d, "Last");
            // a top no placement gives, to see them placed again
            CalendarApp.inFrame(d, "document.getElementById('event-popover').style.top = '1px'; " + column + ".scrollTop -= 10; return 1;");
            WebDriver.sleep(500);
            Object top = CalendarApp.inFrame(d, "return " + open + " ? document.getElementById('event-popover').style.top : 'closed';");
            if ("closed".equals(top))
                throw new AssertionError("A scroll that leaves the entry on the screen should leave its details open");
            if ("1px".equals(top))
                throw new AssertionError("Details should be placed by their entry again as the column scrolls");
            // so do those of an entry cut by the screen's edge, or taller than the screen
            CalendarApp.inFrame(d, "const c = " + column + ", b = " + chip + ".getBoundingClientRect(), v = c.getBoundingClientRect();"
                    + " c.scrollTop += (b.top + b.bottom) / 2 - v.bottom; return 1;");
            WebDriver.sleep(500);
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "return " + open + ";")))
                throw new AssertionError("A scroll that leaves part of the entry on the screen should leave its details open");
            CalendarApp.inFrame(d, column + ".scrollTop = 0; return 1;");
            CalendarApp.waitInFrame(d, "a scroll to close the details", "!" + open, 10_000);
            CalendarApp.inFrame(d, column + ".scrollTop = 0; return 1;");
            WebDriver.sleep(500);
            CalendarApp.inFrame(d, "document.getElementById('toolbar-add-button').click(); return 1;");
            CalendarApp.waitInFrame(d, "the + menu", "!!document.querySelector('.calendar-menu.open')", 10_000);
            CalendarApp.inFrame(d, column + ".scrollTop = 40; return 1;");
            CalendarApp.waitInFrame(d, "a scroll to close the + menu", "!document.querySelector('.calendar-menu.open')", 10_000);
            CalendarApp.inFrame(d, column + ".scrollTop = 0; return 1;");
            WebDriver.sleep(500);
            // a real click, which focuses the "+N" as a tap does
            CalendarApp.inFrame(d, more + ".scrollIntoView({block: 'center'}); return 1;");
            WebDriver.sleep(500);
            realClick(d, (List<?>) CalendarApp.inFrame(d, "const b = " + more + ".getBoundingClientRect();"
                    + " return [b.left + b.width / 2, b.top + b.height / 2];"));
            CalendarApp.waitInFrame(d, "the list of the day's entries", list, 10_000);
            CalendarApp.inFrame(d, column + ".scrollTop = " + column + ".scrollHeight; return 1;");
            CalendarApp.waitInFrame(d, "a scroll to close the list", "!" + list, 10_000);
            WebDriver.sleep(500);
            long back = ((Number) CalendarApp.inFrame(d, "const c = " + column + ";"
                    + "return Math.round(c.scrollHeight - c.clientHeight - c.scrollTop);")).longValue();
            if (back > 1)
                throw new AssertionError("Closing the \"+N\" list should leave the column where it was scrolled to, not " + back + "px back");
            // with nothing to close, a scroll is left alone: a smooth one runs to its end
            CalendarApp.inFrame(d, column + ".scrollTop = 0; return 1;");
            WebDriver.sleep(500);
            CalendarApp.inFrame(d, "const c = " + column + "; c.scrollTo({top: Math.min(100, c.scrollHeight - c.clientHeight), behavior: 'smooth'}); return 1;");
            CalendarApp.waitInFrame(d, "a smooth scroll of the column to run to its end",
                    "Math.round(" + column + ".scrollTop) === Math.min(100, " + column + ".scrollHeight - " + column + ".clientHeight)", 5_000);
            System.out.println("  ok   a scroll of the column closes a menu, the \"+N\" list and details whose entry it takes away, and keeps its place");

            // Details the app opens itself, as for a reminder tapped on the phone, stand by their entry: one in
            // the month's last week is brought into the column first, and that scroll leaves them open, over
            // details open on another entry. So does the keyboard going down, which gives the column more room
            // and less to scroll.
            String frame = "document.querySelector('" + CalendarApp.FRAME + "')";
            d.script(frame + ".style.maxHeight = '150px'; return 1;");
            CalendarApp.waitInFrame(d, "the frame to be 150px tall", "window.innerHeight <= 150", 20_000);
            String alone = "document.querySelector('[data-search-event-id=\"short-7\"]')";
            CalendarApp.inFrame(d, "const c = " + column + ", b = " + alone + ".getBoundingClientRect(), v = c.getBoundingClientRect();"
                    + " c.scrollTop += (b.top + b.bottom) / 2 - (v.top + v.bottom) / 2; return 1;");
            WebDriver.sleep(500);
            // with the keyboard on the + button, which it goes back to as the details close
            CalendarApp.inFrame(d, "document.getElementById('toolbar-add-button').focus({preventScroll: true}); " + alone + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the details of an entry in the first week", open, 10_000);
            if (Boolean.TRUE.equals(CalendarApp.inFrame(d, "return " + chip + ".getBoundingClientRect().top < "
                    + column + ".getBoundingClientRect().bottom;")))
                throw new IllegalStateException("The month's last week should start below the screen");
            String showLast = "document.querySelector(arguments[0]).contentWindow.postMessage({type: 'showEntry', id: 'short-0',"
                    + " at: new Date(arguments[1], arguments[2] - 1, arguments[3]).getTime()}, '*'); return 1;";
            d.script(showLast, CalendarApp.FRAME, last.getYear(), last.getMonthValue(), last.getDayOfMonth());
            CalendarApp.waitInFrame(d, "the details the host asked for", open, 10_000);
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "return document.querySelectorAll('.fc-event-selected').length === 1"
                    + " && " + chip + ".classList.contains('fc-event-selected');")))
                throw new AssertionError("Details opened over others should move the outline to their own entry");
            // and the keyboard is in them: a Tab through the page would scroll the entry away. (Chromium lets a
            // frame move the keyboard only once it has had a real input: the "+N" above was a real click.)
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "return document.getElementById('event-popover').contains(document.activeElement);")))
                throw new AssertionError("Details opened on a short screen should take the keyboard");
            WebDriver.sleep(500);
            long scrolled = ((Number) CalendarApp.inFrame(d, "return Math.round(" + column + ".scrollTop);")).longValue();
            d.script(frame + ".style.maxHeight = ''; return 1;");
            CalendarApp.waitInFrame(d, "the frame to be its height again", "window.innerHeight > 150", 20_000);
            WebDriver.sleep(1000);
            if (((Number) CalendarApp.inFrame(d, "return Math.round(" + column + ".scrollTop);")).longValue() >= scrolled)
                throw new IllegalStateException("The column should have had less to scroll once the frame was taller");
            Object placed = CalendarApp.inFrame(d, "const c = " + column + ".getBoundingClientRect(), e = " + chip
                    + ".getBoundingClientRect(), open = document.getElementById('event-popover').classList.contains('open');"
                    + "return open && e.top >= c.top && e.bottom <= c.bottom ? 'shown'"
                    + " : JSON.stringify({open: open, column: [c.top, c.bottom], entry: [e.top, e.bottom]});");
            if (! "shown".equals(placed))
                throw new AssertionError("Details the host opens should stay open by their entry, on the screen: " + placed);
            // the keyboard goes back without scrolling the column, though the + button is above it now
            String escape = "document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true})); return 1;";
            String scrollTop = "return Math.round(" + column + ".scrollTop);";
            Object before = CalendarApp.inFrame(d, scrollTop);
            CalendarApp.inFrame(d, escape);
            CalendarApp.waitInFrame(d, "Escape to close the details", "!" + open, 10_000);
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "return document.activeElement.id === 'toolbar-add-button';")))
                throw new AssertionError("Details should give the keyboard back to what had it as they close: "
                        + CalendarApp.inFrame(d, "return document.activeElement.outerHTML.slice(0, 120);"));
            if (! before.equals(CalendarApp.inFrame(d, scrollTop)))
                throw new AssertionError("Giving the keyboard back should leave the column where it was: "
                        + before + " -> " + CalendarApp.inFrame(d, scrollTop));
            // once what had it can no longer take it, as a search result can't once the list closes, it goes to
            // the entry, or to its day's "+N" where Month has no room to draw the entry, as here
            CalendarApp.inFrame(d, "document.getElementById('toolbar-add-button').focus({preventScroll: true}); " + chip + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the details of the month's last entry", open, 10_000);
            if (! "hidden".equals(CalendarApp.inFrame(d, "return getComputedStyle(" + chip + ").visibility;")))
                throw new IllegalStateException("A short Month should have no room to draw the month's last entry");
            CalendarApp.inFrame(d, "document.getElementById('toolbar-add-button').style.display = 'none'; return 1;");
            CalendarApp.inFrame(d, escape);
            CalendarApp.waitInFrame(d, "Escape to close the details", "!" + open, 10_000);
            Object landed = CalendarApp.inFrame(d, "const a = document.activeElement;"
                    + " return a.getAttribute('aria-haspopup') === 'dialog' && a.closest('[data-date]') === " + chip + ".closest('[data-date]')"
                    + " ? 'its +N' : a.outerHTML.slice(0, 120);");
            CalendarApp.inFrame(d, "document.getElementById('toolbar-add-button').style.display = ''; return 1;");
            if (! "its +N".equals(landed))
                throw new AssertionError("Details whose opener has gone should give the keyboard to the \"+N\" of an entry Month can't draw: " + landed);
            // A reminder tapped with a day's "+N" list open closes the list, as a tap beside it would: the scroll
            // that brings its entry into view closes the list, and would take the details with it
            CalendarApp.inFrame(d, column + ".scrollTop = 0; return 1;");
            WebDriver.sleep(500);
            if (Boolean.TRUE.equals(CalendarApp.inFrame(d, "return " + chip + ".getBoundingClientRect().top < "
                    + column + ".getBoundingClientRect().bottom;")))
                throw new IllegalStateException("The month's last week should start below the screen");
            CalendarApp.inFrame(d, more + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the list of the day's entries", list, 10_000);
            d.script(showLast, CalendarApp.FRAME, last.getYear(), last.getMonthValue(), last.getDayOfMonth());
            CalendarApp.waitInFrame(d, "the details the host asked for", open, 10_000);
            WebDriver.sleep(500);
            Object kept = CalendarApp.inFrame(d, "return " + open + " && !" + list + " ? 'kept'"
                    + " : JSON.stringify({open: " + open + ", list: !!" + list + "});");
            if (! "kept".equals(kept))
                throw new AssertionError("Details the host opens over a \"+N\" list should close it and stay open: " + kept);
            CalendarApp.inFrame(d, escape);
            CalendarApp.waitInFrame(d, "Escape to close the details", "!" + open, 10_000);
            // and with someone typing a search, the keyboard stays with them
            CalendarApp.inFrame(d, "document.getElementById('search-input').focus({preventScroll: true}); return 1;");
            d.script(showLast, CalendarApp.FRAME, last.getYear(), last.getMonthValue(), last.getDayOfMonth());
            CalendarApp.waitInFrame(d, "the details the host asked for", open, 10_000);
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "return document.activeElement.id === 'search-input';")))
                throw new AssertionError("Details should leave the keyboard with someone typing a search: "
                        + CalendarApp.inFrame(d, "return document.activeElement.outerHTML.slice(0, 120);"));
            CalendarApp.inFrame(d, escape);
            CalendarApp.waitInFrame(d, "Escape to close the details", "!" + open, 10_000);
            System.out.println("  ok   details the app opens itself bring their entry into the column, close a \"+N\" list, take the keyboard and give it back, and stay as the on-screen keyboard goes");

            // A drag down from the top of everything refreshes. With the page scrolled, as it is now,
            // the same drag is the way back up to the bars. Touches the browser lets a script make.
            String drag = GridSelectionTest.touchHelpers()
                    + "const cell = document.querySelector('#calendar [role=\"gridcell\"][data-date]'), p = at(cell);"
                    + "touch(cell, 'touchstart', p[0], p[1]); touch(cell, 'touchmove', p[0], p[1] + 100);"
                    + "return ! document.getElementById('pull-hint').hidden;";
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, GridSelectionTest.canSynthesiseTouch()))) {
                System.out.println("  note: no touch events in this browser, pull to refresh not tried");
            } else {
                if (! Boolean.FALSE.equals(CalendarApp.inFrame(d, drag)))
                    throw new AssertionError("A drag down with the page scrolled should scroll it back, not offer a refresh");
                if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "document.getElementById('main-column').scrollTop = 0;" + drag)))
                    throw new AssertionError("A drag down from the top of the page should offer a refresh");
                System.out.println("  ok   a pull refreshes from the top of the page only");
            }
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }
}
