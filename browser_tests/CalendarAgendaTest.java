import java.nio.file.*;
import java.time.*;
import java.util.*;

/** The Agenda, the view a phone opens the calendar on.
 *
 *  It opens at today, as a phone's calendar does, rather than at the start of the week, where
 *  today can be days of entries down; another week opens at its start rather than as far down as
 *  the last one was scrolled. On a phone today's name, a filled pill, keeps clear of the date
 *  beside it and in line with the entries, and a task's tick sits in front of its title in the
 *  title's colour, with its bar in line with every other row's. An entry the app opens itself, as
 *  a search does, is scrolled into view, there and in a day's hours.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarAgendaTest.java [engine] [url]
 */
public class CalendarAgendaTest {

    static final String EVENT = "Field trip";
    static final String TASK = "Send the report";
    static final String FIRST = "Planning";

    /** Today's day in the list, and the list's own scroller. */
    static final String LIST = "const day = document.querySelector('#calendar [aria-current=\"date\"]');"
            + "let list = day && day.parentElement.parentElement;"
            + "while (list && !(list.scrollHeight > list.clientHeight && /auto|scroll/.test(getComputedStyle(list).overflowY)))"
            + "  list = list.parentElement;";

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
        LocalDate today = LocalDate.now();

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        Fixtures.Account me = Fixtures.account(url);
        Path downloads = Temp.directory("peergos-calendar-agenda-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);

            // An entry on every day of this week and the next, so each week's list runs past the screen, and a task due today.
            CalendarApp.newEntry(d, "add-menu-event", "event-modal-backdrop");
            CalendarApp.inFrame(d, CalendarApp.setField("event-title", EVENT)
                    + "document.getElementById('event-all-day').checked = true;"
                    + "document.getElementById('event-all-day').dispatchEvent(new Event('change', {bubbles: true}));"
                    + CalendarApp.setField("event-start-date", today.minusDays(6).toString())
                    + CalendarApp.setField("event-end-date", today.plusDays(13).toString())
                    + "return 1;");
            CalendarApp.save(d, "event-save", "event-modal-backdrop");
            CalendarApp.newEntry(d, "add-menu-task", "task-modal-backdrop");
            CalendarApp.inFrame(d, CalendarApp.setField("task-title", TASK)
                    + "document.getElementById('task-has-due').checked = true;"
                    + "document.getElementById('task-has-due').dispatchEvent(new Event('change', {bubbles: true}));"
                    + CalendarApp.setField("task-due-date", today.toString())
                    + "return 1;");
            CalendarApp.save(d, "task-save", "task-modal-backdrop");
            // And one late on the week's Monday, the top of its list and the bottom of its day.
            CalendarApp.newEntry(d, "add-menu-event", "event-modal-backdrop");
            String monday = today.minusDays(today.getDayOfWeek().getValue() - 1).toString();
            CalendarApp.inFrame(d, CalendarApp.setField("event-title", FIRST)
                    + CalendarApp.setField("event-start-date", monday)
                    + CalendarApp.setField("event-start-time", "22:00")
                    + CalendarApp.setField("event-end-date", monday)
                    + CalendarApp.setField("event-end-time", "23:00")
                    + "return 1;");
            CalendarApp.save(d, "event-save", "event-modal-backdrop");

            d.setWindowRect(520, 800);
            CalendarApp.waitInFrame(d, "a phone's width", "innerWidth <= 700", 20_000);
            CalendarApp.inFrame(d, "document.querySelector('#view-menu [data-view=\"listWeek\"]').click(); return 1;");
            CalendarApp.waitInFrame(d, "today in the Agenda, with the task",
                    "!!document.querySelector('#calendar[data-view=\"listWeek\"] [aria-current=\"date\"]')"
                            + " && Array.from(document.querySelectorAll('#calendar .fc-task')).some(r => r.textContent.includes("
                            + CalendarApp.quote(TASK) + "))", 30_000);
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, LIST + "return !!list;")))
                throw new AssertionError("The week's list fits the screen, so where it opens shows nothing");

            // Today at the top of the list: its very top when today is its first day, its end where today can go no higher.
            String atToday = LIST + "const off = day.parentElement.getBoundingClientRect().top - list.getBoundingClientRect().top;"
                    + "return Math.abs(off) <= 1 || list.scrollTop >= list.scrollHeight - list.clientHeight - 1"
                    + "  || list.scrollTop === 0 && !day.parentElement.previousElementSibling;";
            waitOrSay(d, "the Agenda to open at today", atToday);
            System.out.println("the Agenda opens at today");

            // Each check from here starts with the list scrolled to its end, so a place left over can't pass it.
            String toEnd = LIST.replace("[aria-current=\"date\"]", "[data-date]") + "list.scrollTop = list.scrollHeight; return 1;";
            CalendarApp.inFrame(d, toEnd);
            CalendarApp.nextPeriod(d);
            waitOrSay(d, "next week to open at its start", LIST.replace("[aria-current=\"date\"]", "[data-date]")
                    + "return !!day && day.dataset.date > " + CalendarApp.quote(today.toString()) + " && list.scrollTop === 0;");
            System.out.println("the next week opens at its start");

            CalendarApp.inFrame(d, toEnd);
            CalendarApp.inFrame(d, "Array.from(document.querySelectorAll('#calendar button'))"
                    + ".find(b => b.textContent.trim() === 'Today').click(); return 1;");
            waitOrSay(d, "Today to go back to today", "if (!document.querySelector('#calendar [aria-current=\"date\"]')) return false;"
                    + atToday);
            System.out.println("Today goes back to today");

            // A reload reads what is stored, so the entries saved above have to be written by then
            d.waitForScript("the host to finish writing", "Object.keys(window.__cal.pendingWrites).length === 0", 60_000);
            // Entries come after their week, so a reload places the list again when they are all in: the app counts
            // its reads still to come (data-pending), and the task is one of them
            CalendarApp.inFrame(d, "new MutationObserver(() => window.__reloaded = true).observe(document.getElementById('load-progress'),"
                    + " {attributes: true, attributeFilter: ['data-pending']});"
                    + LIST + "list.scrollTop = 0; document.getElementById('overflow-refresh-button').click(); return 1;");
            waitOrSay(d, "a reload to leave the Agenda at today", "if (!window.__reloaded || document.getElementById('load-progress').dataset.pending !== '0'"
                    + " || !document.querySelector('#calendar [aria-current=\"date\"]')"
                    + " || !Array.from(document.querySelectorAll('#calendar .fc-task')).some(r => r.textContent.includes(" + CalendarApp.quote(TASK) + "))) return false;"
                    + atToday);
            System.out.println("a reload leaves the Agenda at today");

            // Today's pill, on one line with its date on a phone, keeps clear of it and in line with the entries.
            List<?> pill = (List<?>) CalendarApp.inFrame(d, "const t = document.querySelector('#calendar [aria-current=\"date\"]');"
                    + "const [name, date] = t.children, b = name.getBoundingClientRect();"
                    + "const row = t.parentElement.querySelector('[data-search-event-id]').getBoundingClientRect();"
                    + "return [b.right, date.getBoundingClientRect().left + parseFloat(getComputedStyle(date).paddingLeft), b.left, row.left];");
            double pillRight = num(pill, 0), dateText = num(pill, 1), pillLeft = num(pill, 2), rowLeft = num(pill, 3);
            if (pillRight > dateText - 4)
                throw new AssertionError("Today's pill ends at " + pillRight + "px, against its date's text at " + dateText + "px");
            if (Math.abs(pillLeft - rowLeft) > 2)
                throw new AssertionError("Today's pill starts at " + pillLeft + "px, the entries at " + rowLeft + "px");
            System.out.println("today's pill clears its date and lines up with the entries");

            // The task's tick is in front of its title, in the title's colour, and its bar is in line with the event's.
            String tick = String.valueOf(CalendarApp.inFrame(d, "const rows = Array.from(document.querySelectorAll('#calendar [data-search-event-id]'));"
                    + "const task = rows.find(r => r.textContent.includes(arguments[0])), ev = rows.find(r => r.textContent.includes(arguments[1]));"
                    + "const title = task.querySelector('.pg-event-title'), mark = getComputedStyle(title, '::before');"
                    + "const bar = r => Math.round(r.children[0].getBoundingClientRect().left);"
                    + "return [mark.content !== 'none' && mark.backgroundColor === getComputedStyle(title).color,"
                    + "  getComputedStyle(task, '::before').content, bar(task) === bar(ev),"
                    + "  mark.backgroundColor + ' on ' + getComputedStyle(title).color + ', bars ' + bar(task) + '/' + bar(ev)].join(' ');",
                    TASK, EVENT));
            if (! tick.startsWith("true none true"))
                throw new AssertionError("The task's tick in the Agenda: " + tick);
            System.out.println("the task's tick is in its title's colour, with its bar in line");

            // A search's entry, at the top of the list, opens in view with the list at its end.
            CalendarApp.inFrame(d, toEnd);
            openFromSearch(d);
            System.out.println("a search's entry opens in view");

            // And at 22:00 in the Day view, which opens on the morning.
            CalendarApp.inFrame(d, "document.querySelector('#view-menu [data-view=\"timeGridDay\"]').click(); return 1;");
            // Its hours are laid out a moment after the click, sooner than a person gets to the search.
            CalendarApp.waitInFrame(d, "the Day view, on its morning",
                    "Array.from(document.querySelectorAll('#calendar[data-view=\"timeGridDay\"] *')).some(e => e.scrollTop > 0)", 20_000);
            openFromSearch(d);
            System.out.println("a search's entry opens in view in the Day view");
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** Opens the entry from a search, and waits for its details with it in view in what it scrolls in.
     *  Losing the window closes the search's list and the details, as a click beside them does: on a
     *  runner another test's window can take it, and then the search goes again. */
    static void openFromSearch(WebDriver d) {
        CalendarApp.inFrame(d, "if (window.__blurs == null) { window.__blurs = 0; window.addEventListener('blur', () => window.__blurs++); } return 1;");
        for (int tries = 1; ; tries++) {
            String blurs = String.valueOf(CalendarApp.inFrame(d, "return window.__blurs;"));
            try {
                searchAndOpen(d);
                return;
            } catch (AssertionError | RuntimeException e) {
                if (tries == 3 || blurs.equals(String.valueOf(CalendarApp.inFrame(d, "return window.__blurs;"))))
                    throw e;
            }
        }
    }

    static void searchAndOpen(WebDriver d) {
        CalendarApp.inFrame(d, "const i = document.getElementById('search-input'); i.value = arguments[0];"
                + " i.dispatchEvent(new Event('input', {bubbles: true})); return 1;", FIRST);
        CalendarApp.waitInFrame(d, "the search to find " + FIRST, "Array.from(document.querySelectorAll('#search-results .search-result-item'))"
                + ".some(i => i.textContent.includes(" + CalendarApp.quote(FIRST) + "))", 30_000);
        CalendarApp.inFrame(d, "Array.from(document.querySelectorAll('#search-results .search-result-item'))"
                + ".find(i => i.textContent.includes(arguments[0])).click(); return 1;", FIRST);
        String inView = "const row = Array.from(document.querySelectorAll('#calendar [data-search-event-id]'))"
                + "  .find(r => r.textContent.includes(" + CalendarApp.quote(FIRST) + "));"
                + "let box = row && row.parentElement;"
                + "while (box && !(box.scrollHeight > box.clientHeight && /auto|scroll/.test(getComputedStyle(box).overflowY)))"
                + "  box = box.parentElement;";
        try {
            CalendarApp.waitInFrame(d, "the search's entry to open in view", "(() => { " + inView
                    + "if (!box) return false;"
                    + "const r = row.getBoundingClientRect(), v = box.getBoundingClientRect();"
                    + "return document.getElementById('event-popover').classList.contains('open') && r.top >= v.top - 1 && r.bottom <= v.bottom + 1;"
                    + " })()", 10_000);
        } catch (RuntimeException e) {
            throw new AssertionError("Waited for the search's entry to open in view: " + CalendarApp.inFrame(d, inView
                    + "return !row ? 'no entry' : !box ? 'nothing scrolls' : 'it is ' + Math.round(row.getBoundingClientRect().top"
                    + "  - box.getBoundingClientRect().top) + 'px down a box ' + box.clientHeight + 'px tall';"), e);
        }
        CalendarApp.inFrame(d, "document.getElementById('popover-close').click(); return 1;");
    }

    static double num(List<?> values, int i) {
        return ((Number) values.get(i)).doubleValue();
    }

    static void waitOrSay(WebDriver d, String what, String body) {
        try {
            CalendarApp.waitInFrame(d, what, "(() => { " + body + " })()", 60_000);
        } catch (RuntimeException e) {
            throw new AssertionError("Waited for " + what + ": " + CalendarApp.inFrame(d, LIST.replace("[aria-current=\"date\"]", "[data-date]")
                    + "return list ? 'scrolled ' + Math.round(list.scrollTop) + ' of ' + (list.scrollHeight - list.clientHeight)"
                    + "  + ', today ' + Math.round((document.querySelector('#calendar [aria-current=\"date\"]') || day).parentElement.getBoundingClientRect().top"
                    + "  - list.getBoundingClientRect().top) + 'px down' : 'no list';"), e);
        }
    }
}
