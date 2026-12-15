import java.nio.file.*;
import java.time.*;

/** The calendar opens on the view it was last left on, on this device. Left on Week it opens on
 *  Week again, as 3 days on a phone. Left on Agenda it opens on Agenda, and stays on it when a frame
 *  that started as narrow as a phone widens, which otherwise turns the phone's Agenda into Month.
 *  Left on Year it opens on Year at this month, with every month's entries, not only those of the
 *  three months the app reads first.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarRememberViewTest.java [engine] [url]
 */
public class CalendarRememberViewTest {

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    static String view(WebDriver d) {
        return String.valueOf(CalendarApp.inFrame(d, "return document.getElementById('calendar').dataset.view;"));
    }

    /** Opens the calendar from a page loaded anew, and says which view it opened on. Not by
     *  CalendarApp.open, which waits for a day's cell, and an empty Agenda has none. */
    static String reopened(WebDriver d, String url, Fixtures.Account me) {
        d.navigate(url + "/");
        d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
        Page.login(d, me.name(), me.password());
        Page.gotoView(d, "Calendar", "downloadIcsFile", "__cal");
        CalendarApp.awaitHost(d);
        d.waitForScript("the calendar frame", "document.querySelector('" + CalendarApp.FRAME + "')", 60_000);
        CalendarApp.waitInFrame(d, "the calendar app to load", "document.getElementById('load-progress')"
                + " && document.getElementById('load-progress').dataset.pending === '0'"
                + " && document.getElementById('calendar').dataset.view", 120_000);
        return view(d);
    }

    static void pick(WebDriver d, String tab, String type) {
        CalendarApp.inFrame(d, "Array.from(document.querySelectorAll('#calendar [role=\"tab\"]'))"
                + ".find(t => t.textContent.trim() === arguments[0]).click(); return 1;", tab);
        CalendarApp.waitInFrame(d, tab + " to be shown", "document.getElementById('calendar').dataset.view === '" + type + "'", 20_000);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-calendar-view-"), headless)) {
            Fixtures.Account me = Fixtures.account(url);
            d.setWindowRect(1280, 900);
            String first = reopened(d, url, me);
            if (! first.equals("dayGridMonth"))
                throw new AssertionError("The first time, the calendar should open on Month, not " + first);

            pick(d, "Week", "timeGridWeek");
            String again = reopened(d, url, me);
            if (! again.equals("timeGridWeek"))
                throw new AssertionError("Left on Week, the calendar should open on Week again, not " + again);
            System.out.println("  ok   left on Week, the calendar opens on Week");

            d.setWindowRect(390, 800);
            String phone = reopened(d, url, me);
            if (! phone.equals("timeGrid3Day"))
                throw new AssertionError("Left on Week, the calendar should open on a phone's week of 3 days, not " + phone);
            System.out.println("  ok   on a phone it opens on the phone's week of 3 days");

            d.setWindowRect(1280, 900);
            String desktop = reopened(d, url, me);
            if (! desktop.equals("timeGridWeek"))
                throw new AssertionError("Left on a phone's 3 days, the calendar should open on Week on a desktop, not " + desktop);
            System.out.println("  ok   and back on a desktop, on Week");
            CalendarApp.waitInFrame(d, "the desktop's toolbar", "document.querySelector('#calendar [role=\"tab\"]')", 20_000);
            pick(d, "Agenda", "listWeek");
            d.setWindowRect(390, 800);
            reopened(d, url, me);
            // widened without a touch, as the host laying the frame out late does
            d.setWindowRect(1280, 900);
            CalendarApp.waitInFrame(d, "the desktop's toolbar", "document.querySelector('#calendar [role=\"tab\"]')", 20_000);
            Thread.sleep(1000);
            String widened = view(d);
            if (! widened.equals("listWeek"))
                throw new AssertionError("Left on Agenda, the calendar should stay on Agenda once its frame is wider than a phone, not " + widened);
            System.out.println("  ok   left on Agenda, it stays on Agenda when a narrow frame widens");

            LocalDate now = LocalDate.now();
            LocalDate far = now.withDayOfMonth(10).withMonth(now.getMonthValue() + (now.getMonthValue() > 6 ? -5 : 5));
            CalendarApp.newEntry(d, "add-menu-event", "event-modal-backdrop");
            CalendarApp.inFrame(d, CalendarApp.setField("event-title", "Five months away")
                    + CalendarApp.setField("event-start-date", far.toString()) + CalendarApp.setField("event-start-time", "10:00")
                    + CalendarApp.setField("event-end-date", far.toString()) + CalendarApp.setField("event-end-time", "11:00")
                    + "return 1;");
            CalendarApp.save(d, "event-save", "event-modal-backdrop");
            // stored before the page is left
            CalendarApp.awaitFileSaying(d, CalendarApp.directoryOf(d, me.name()) + "/" + far.getYear() + "/" + far.getMonthValue(),
                    "SUMMARY:Five months away");
            pick(d, "Year", "multiMonthYear");
            String year = reopened(d, url, me);
            if (! year.equals("multiMonthYear"))
                throw new AssertionError("Left on Year, the calendar should open on Year again, not " + year);
            CalendarApp.waitInFrame(d, "the entry five months away on the Year it opened on",
                    "Array.from(document.querySelectorAll('[data-search-event-id]')).some(el => el.textContent.includes('Five months away'))", 30_000);
            String month = now.toString().substring(0, 7);
            Object shown = CalendarApp.inFrame(d, "let m = document.querySelector('#calendar [data-date=\"' + arguments[0] + '\"]');"
                    + "let s = m.closest('[role=list]').parentElement.getBoundingClientRect(), r = m.getBoundingClientRect();"
                    + "return r.top < s.bottom && r.bottom > s.top;", month);
            if (! Boolean.TRUE.equals(shown))
                throw new AssertionError("Opened on Year, the calendar should show this month, " + month + ", as it does when Year is picked");
            System.out.println("  ok   left on Year, it opens on Year at this month, with the entries of every month");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }
}
