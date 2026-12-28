import java.nio.file.*;
import java.time.*;

/** A link to one calendar entry opens that entry, which is what tapping a reminder on the phone
 *  does: the Android app hands the page {"app":"Calendar","args":{"entry":{"id":uid,"at":start}}}.
 *
 *  It used to open the app on whatever it was showing, or on Drive from a cold start. Now the
 *  calendar opens, goes to the occurrence and shows its detail, whether the page was elsewhere,
 *  already on the calendar, or not yet signed in. And the link is used once, so the app coming
 *  back to the page does not open it again. A task opens in its own dialog, as it does from its
 *  chip: it used to open in an event's detail, whose Edit and Delete are for events.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarEntryLinkTest.java [engine] [url]
 */
public class CalendarEntryLinkTest {
    static Fixtures.Account me;

    static final String EVENT = "Entry link appointment";
    static final String SERIES = "Entry link weekly series";
    static final String TASK = "Entry link task";
    static final String LATER = "Entry link later task";
    static final String FAR = "Entry link far appointment", FAR_TASK = "Entry link far task";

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
        Server own = given == null ? Server.start(Paths.get("..", "server").toAbsolutePath().normalize()) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-calendar-link-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            CalendarApp.monthView(d);
            String calendar = CalendarApp.directoryOf(d, me.name());

            // months away from today, so the grid has to move to find it
            ZonedDateTime eventStart = LocalDate.now(ZoneOffset.UTC).plusMonths(3).withDayOfMonth(12)
                    .atTime(9, 0).atZone(ZoneOffset.UTC);
            CalendarApp.write(d, calendar + "/" + eventStart.getYear() + "/" + eventStart.getMonthValue(),
                    "entry-link-one.ics", ics("entry-link-one", eventStart, "SUMMARY:" + EVENT));
            ZonedDateTime seriesStart = LocalDate.now(ZoneOffset.UTC).minusMonths(2).withDayOfMonth(3)
                    .atTime(10, 0).atZone(ZoneOffset.UTC);
            CalendarApp.write(d, calendar + "/recurring", "entry-link-series.ics",
                    ics("entry-link-series", seriesStart, "SUMMARY:" + SERIES + "\r\nRRULE:FREQ=WEEKLY"));
            ZonedDateTime occurrence = seriesStart.plusWeeks(14);
            ZonedDateTime due = eventStart.plusDays(2);
            CalendarApp.write(d, calendar + "/tasks", "entry-link-task.ics", task("entry-link-task", due, TASK));
            ZonedDateTime far = eventStart.plusMonths(5);
            CalendarApp.write(d, calendar + "/" + far.getYear() + "/" + far.getMonthValue(),
                    "entry-link-far.ics", ics("entry-link-far", far, "SUMMARY:" + FAR));
            CalendarApp.write(d, calendar + "/tasks", "entry-link-far-task.ics", task("entry-link-far-task", far, FAR_TASK));

            // from elsewhere in the app, as a tap with the app open on Drive
            Page.gotoView(d, "Drive", "downloadFile", "__drive");
            follow(d, "entry-link-one", eventStart);
            awaitPopover(d, EVENT);
            if (Boolean.TRUE.equals(d.script("const p = " + Page.VUE + ".root().getPropsFromUrl();"
                    + " return !!(p && p.args && p.args.entry);")))
                throw new AssertionError("Once followed, the link should be gone from the address, so coming back does not open it again");
            System.out.println("  ok   from Drive: the calendar opens on the entry, and the link is used up");
            d.script("history.back(); return 1;");
            CalendarApp.waitInFrame(d, "Back to close the entry",
                    "! document.getElementById('event-popover').classList.contains('open')", 20_000);
            d.script("history.back(); return 1;");
            CalendarApp.waitInFrame(d, "the next Back to be on its way out, not to open the entry again",
                    "document.getElementById('toast').textContent.includes('Press back again')", 20_000);
            System.out.println("  ok   Back closes the entry, and Back again doesn't open it again");

            // with the calendar already open, on another entry
            follow(d, "entry-link-series", occurrence);
            awaitPopover(d, SERIES);
            String time = String.valueOf(CalendarApp.inFrame(d, "return document.getElementById('popover-time').textContent;"));
            // the day as a number of its own in the date, which also holds a year, and comes before the hours
            String date = time.split("\\s\u00b7\\s")[0].replace(Integer.toString(occurrence.getYear()), "");
            if (! date.matches(".*\\b" + occurrence.getDayOfMonth() + "\\b.*"))
                throw new AssertionError("The occurrence on the " + occurrence.getDayOfMonth() + "th should open, not another: " + time);
            System.out.println("  ok   with the calendar open: the occurrence the link names opens");

            // a task, as from its reminder, with the series' details and a search's results still open
            CalendarApp.inFrame(d, CalendarApp.setField("search-input", EVENT) + "return 1;");
            CalendarApp.waitInFrame(d, "the search's results", "document.getElementById('search-results').classList.contains('open')", 20_000);
            follow(d, "entry-link-task", due);
            CalendarApp.waitInFrame(d, "the task's own dialog to open",
                    "document.getElementById('task-modal-backdrop').classList.contains('open')"
                            + " && document.getElementById('task-title').value === '" + TASK + "'", 60_000);
            Object above = CalendarApp.inFrame(d, "return ['event-popover', 'search-results'].filter(id => document.getElementById(id).classList.contains('open')).join();");
            if (! "".equals(above))
                throw new AssertionError("A task should open in its own dialog with nothing left open over it, but there is " + above);
            CalendarApp.inFrame(d, "document.querySelector('#task-modal-backdrop [data-close-dialog]').click(); return 1;");
            CalendarApp.inFrame(d, "document.querySelector('.goto-date-trigger').click(); return 1;");
            follow(d, "entry-link-task", due);
            CalendarApp.waitInFrame(d, "the task's dialog, not behind Go to date",
                    "Array.from(document.querySelectorAll('.event-modal-backdrop.open')).map(e => e.id).join() === 'task-modal-backdrop'", 30_000);
            CalendarApp.inFrame(d, "document.querySelector('#task-modal-backdrop [data-close-dialog]').click(); return 1;");
            System.out.println("  ok   a task opens in its own dialog, and what was open closes");

            // with a form open and something typed in it: it asks first, as leaving the form does
            for (String kind : new String[] {"event", "task"}) {
                for (boolean toTask : new boolean[] {true, false}) {
                    CalendarApp.newEntry(d, "add-menu-" + kind, kind + "-modal-backdrop");
                    CalendarApp.inFrame(d, CalendarApp.setField(kind + "-title", "Half written") + "return 1;");
                    follow(d, toTask ? "entry-link-task" : "entry-link-one", toTask ? due : eventStart);
                    CalendarApp.waitInFrame(d, "the question before the " + kind + "'s form is left, with what was typed still there",
                            "document.getElementById('confirm-modal-backdrop').classList.contains('open')"
                                    + " && document.getElementById('" + kind + "-title').value === 'Half written'"
                                    + " && ! document.getElementById('event-popover').classList.contains('open')", 30_000);
                    CalendarApp.inFrame(d, CalendarApp.click("confirm-ok") + "return 1;");
                    if (! toTask) {
                        awaitPopover(d, EVENT);
                        if (Boolean.TRUE.equals(CalendarApp.inFrame(d, "return !! document.querySelector('.event-modal-backdrop.open');")))
                            throw new AssertionError("The " + kind + "'s form is discarded, but a dialog is still open under the event");
                        CalendarApp.inFrame(d, CalendarApp.click("popover-close") + "return 1;");
                        continue;
                    }
                    CalendarApp.waitInFrame(d, "the task's dialog alone, once the " + kind + "'s form is discarded",
                            "Array.from(document.querySelectorAll('.event-modal-backdrop.open')).map(e => e.id).join() === 'task-modal-backdrop'"
                                    + " && document.getElementById('task-title').value === '" + TASK + "'"
                                    + " && document.querySelector('#task-modal-backdrop .date-text').textContent.split(/[^0-9]+/).includes('"
                                    + due.withZoneSameInstant(ZoneId.systemDefault()).getDayOfMonth() + "')", 30_000);
                    CalendarApp.inFrame(d, "document.querySelector('#task-modal-backdrop [data-close-dialog]').click(); return 1;");
                }
            }
            System.out.println("  ok   over a form with something typed in it, the link asks before the form is left");

            // two in a row, the first for a month still to come: the later one is the one to show
            follow(d, "entry-link-far", far);
            follow(d, "entry-link-far-task", far);
            CalendarApp.waitInFrame(d, "the later one's dialog, and the month of the first",
                    "document.getElementById('task-title').value === '" + FAR_TASK + "'"
                            + " && !! document.querySelector('[data-search-event-id=\"entry-link-far\"]')", 30_000);
            WebDriver.sleep(1000);
            if (Boolean.TRUE.equals(CalendarApp.inFrame(d, "return document.getElementById('event-popover').classList.contains('open');")))
                throw new AssertionError("The first of two links opened over the later one");
            CalendarApp.inFrame(d, "document.querySelector('#task-modal-backdrop [data-close-dialog]').click(); return 1;");
            System.out.println("  ok   of two links in a row the later one is shown");

            // written elsewhere since the calendars were read, as the phone's own sync can have it first
            CalendarApp.write(d, calendar + "/tasks", "entry-link-later.ics", task("entry-link-later", due, LATER));
            follow(d, "entry-link-later", due);
            CalendarApp.waitInFrame(d, "a task this page has not read yet to open",
                    "document.getElementById('task-modal-backdrop').classList.contains('open')"
                            + " && document.getElementById('task-title').value === '" + LATER + "'", 30_000);
            CalendarApp.inFrame(d, "document.querySelector('#task-modal-backdrop [data-close-dialog]').click(); return 1;");
            System.out.println("  ok   a task made elsewhere since the calendar was opened opens too");

            // a cold start, before signing in: away first, as only the fragment differs
            d.navigate("about:blank");
            d.navigate(url + "/#" + fragment("entry-link-one", eventStart));
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            awaitPopover(d, EVENT);
            System.out.println("  ok   from a cold start: signing in lands on the entry, not on Drive");

            // an entry that is not there says so rather than nothing happening
            follow(d, "no-such-entry", eventStart);
            CalendarApp.waitInFrame(d, "the toast", "document.body.innerText.includes(\"can't be found in the calendar\")", 30_000);
            System.out.println("  ok   an entry that has gone says so");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    private static String ics(String uid, ZonedDateTime start, String extra) {
        java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
        return String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Peergos test//EN",
                "BEGIN:VEVENT", "UID:" + uid, "DTSTAMP:" + f.format(start), "DTSTART:" + f.format(start),
                "DTEND:" + f.format(start.plusMinutes(30)), extra, "END:VEVENT", "END:VCALENDAR", "");
    }

    private static String task(String uid, ZonedDateTime due, String title) {
        return String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Peergos test//EN",
                "BEGIN:VTODO", "UID:" + uid, "DUE:" + due.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")),
                "SUMMARY:" + title, "STATUS:NEEDS-ACTION", "END:VTODO", "END:VCALENDAR", "");
    }

    private static String fragment(String uid, ZonedDateTime at) {
        return java.net.URLEncoder.encode("{\"app\":\"Calendar\",\"args\":{\"entry\":{\"id\":\"" + uid
                + "\",\"at\":" + at.toInstant().toEpochMilli() + "}}}", java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    /** What the Android app does to a page that is already open. */
    private static void follow(WebDriver d, String uid, ZonedDateTime at) {
        d.script("window.location.hash = '#' + arguments[0]; return 1;", fragment(uid, at));
    }

    private static void awaitPopover(WebDriver d, String title) {
        d.waitForScript("the calendar frame", "document.querySelector('#calendar-iframe')", 60_000);
        CalendarApp.waitInFrame(d, "the entry's detail to open",
                "document.getElementById('event-popover').classList.contains('open')"
                        + " && document.getElementById('popover-title').textContent.includes('" + title + "')", 60_000);
    }
}
