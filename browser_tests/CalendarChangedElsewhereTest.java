import peergos.server.Builder;
import peergos.shared.*;
import peergos.shared.user.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** An entry saved from a calendar that was opened before another device changed it.
 *
 *  The page reads its entries once and nothing tells it of a change made since, so its save used to put
 *  the entry back as the page knew it, and what the other device had written was gone without a word. The
 *  other device here is a second session signed in to the same account.
 *
 *  Each check says ok or FAIL, so a run against the old code shows all that was lost.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarChangedElsewhereTest.java [engine] [url]
 */
public class CalendarChangedElsewhereTest {
    static final String ASKS = "window.__cal.showConfirm";
    // each on a day of its own, or the grid would keep some behind a "+N"
    static final List<String> TITLES = List.of("Kept", "Taken", "Twice", "Gone", "Moved", "Carried", "Alone", "Another", "Series");
    static final String SETTLED = "Object.keys(window.__cal.pendingWrites).length == 0";

    interface Check {
        void run() throws Exception;
    }

    static String calendar, month, nextMonth;
    static LocalDate day;
    static App elsewhere;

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
        List<String> failed = new ArrayList<>();
        Fixtures.Account me = Fixtures.account(url);
        day = LocalDate.now().withDayOfMonth(15);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-calendar-elsewhere-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            calendar = CalendarApp.directoryOf(d, me.name());
            month = calendar + "/" + day.getYear() + "/" + day.getMonthValue();
            LocalDate next = day.plusMonths(1);
            nextMonth = calendar + "/" + next.getYear() + "/" + next.getMonthValue();

            NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
            elsewhere = App.init(UserContext.signIn(me.name(), me.password(), mfa -> null, network, Builder.initCrypto()).join(), "calendar").join();
            for (String name : TITLES.subList(0, 7))
                put(month, name, event(name));
            put(calendar + "/tasks", "Task", task("Task"));
            put(calendar + "/recurring", "Series", event("Series", "RRULE:FREQ=DAILY;COUNT=2"));
            forget();
            CalendarClockChangeTest.reload(d, day);
            CalendarApp.waitInFrame(d, "the entries", "document.querySelectorAll('[data-search-event-id]').length > 0 && document.querySelector('.task-open')", 60_000);

            check(failed, "a no keeps what the other device wrote, and shows it", () -> {
                // saved while the page still goes by what it read a moment ago
                put(month, "Kept", event("Kept", "LOCATION:Room 12"));
                rename(d, "Kept", "Kept here");
                answer(d, "Kept here was changed elsewhere", false);
                stored(month, "Kept", "LOCATION:Room 12", "SUMMARY:Kept\r\n");
                CalendarApp.waitInFrame(d, "the stored title back on the grid", "[...document.querySelectorAll('[data-search-event-id]')]"
                        + ".some(el => el.textContent.includes('Kept')) && ! document.querySelector('#calendar').textContent.includes('Kept here')", 60_000);
                // and the next edit of it is saved like any other
                rename(d, "Kept", "Kept again");
                settle(d);
                stored(month, "Kept", "SUMMARY:Kept again\r\n");
            });
            check(failed, "a yes saves over it", () -> {
                put(month, "Taken", event("Taken", "LOCATION:Room 12"));
                rename(d, "Taken", "Taken here");
                answer(d, "Taken here was changed elsewhere", true);
                settle(d);
                stored(month, "Taken", "SUMMARY:Taken here\r\n");
                // what was saved is now what the page knows
                rename(d, "Taken here", "Taken again");
                settle(d);
                stored(month, "Taken", "SUMMARY:Taken again\r\n");
            });
            check(failed, "a change made while the question is open is asked about in turn", () -> {
                put(month, "Twice", event("Twice", "LOCATION:Room 12"));
                rename(d, "Twice", "Twice here");
                d.waitForScript("the question", ASKS, 30_000);
                put(month, "Twice", event("Twice", "LOCATION:Room 13"));
                forget();
                answer(d, "Twice here was changed elsewhere", true);
                answer(d, "Twice here was changed elsewhere", false);
                stored(month, "Twice", "LOCATION:Room 13", "SUMMARY:Twice\r\n");
            });
            check(failed, "one deleted elsewhere is brought back only after a yes", () -> {
                elsewhere.deleteInternal(Paths.get(month, "Gone.ics"), null).join();
                rename(d, "Gone", "Gone here");
                answer(d, "Gone here was deleted elsewhere", true);
                settle(d);
                stored(month, "Gone", "SUMMARY:Gone here\r\n");
            });
            check(failed, "a move to another month taken back leaves the entry where it is", () -> {
                put(month, "Moved", event("Moved", "LOCATION:Room 12"));
                forget();
                edit(d, "Moved", CalendarApp.setField("event-start-date", dayOf("Moved").plusMonths(1).toString())
                        + CalendarApp.setField("event-end-date", dayOf("Moved").plusMonths(1).toString()));
                answer(d, "Moved was changed elsewhere", false);
                stored(month, "Moved", "LOCATION:Room 12");
                if (names(nextMonth).contains("Moved.ics"))
                    throw new AssertionError("The entry was written to " + nextMonth + " too");
            });
            check(failed, "a move to another month saved over the change takes the entry along", () -> {
                put(month, "Carried", event("Carried", "LOCATION:Room 12"));
                forget();
                edit(d, "Carried", CalendarApp.setField("event-start-date", dayOf("Carried").plusMonths(1).toString())
                        + CalendarApp.setField("event-end-date", dayOf("Carried").plusMonths(1).toString()));
                answer(d, "Carried was changed elsewhere", true);
                settle(d);
                stored(nextMonth, "Carried", "SUMMARY:Carried\r\n");
                forget();
                if (names(month).contains("Carried.ics"))
                    throw new AssertionError("The entry is still in " + month + " too");
            });
            check(failed, "a task ticked off", () -> {
                put(calendar + "/tasks", "Task", task("Task", "DESCRIPTION:Bring the key"));
                CalendarApp.inFrame(d, "document.querySelector('.task-check').click(); return 1;");
                answer(d, "Task was changed elsewhere", false);
                stored(calendar + "/tasks", "Task", "DESCRIPTION:Bring the key", "STATUS:NEEDS-ACTION");
            });
            check(failed, "a second question comes up free to be answered", () -> {
                // the first one's no has the calendar read again, which waits for the second
                put(calendar + "/tasks", "Task 2", task("Task 2"));
                forget();
                CalendarClockChangeTest.reload(d, day);
                CalendarApp.waitInFrame(d, "both tasks", "document.querySelectorAll('.task-check').length == 2", 60_000);
                for (String title : List.of("Task", "Task 2"))
                    put(calendar + "/tasks", title, task(title, "DESCRIPTION:Bring the box"));
                // the list closes up once the first is ticked
                CalendarApp.inFrame(d, "for (let i = 0; i < 2; i++) document.querySelector('.task-check').click(); return 1;");
                d.waitForScript("the first question", ASKS, 30_000);
                String first = String.valueOf(d.script("return window.__cal.confirm_message;"));
                press(d, first, false);
                answer(d, (first.startsWith("Task 2") ? "Task" : "Task 2") + " was changed elsewhere", false);
                for (String title : List.of("Task", "Task 2"))
                    stored(calendar + "/tasks", title, "DESCRIPTION:Bring the box", "STATUS:NEEDS-ACTION");
            });
            check(failed, "a no to one day of a series leaves no part of the edit behind", () -> {
                put(calendar + "/recurring", "Series", event("Series", "RRULE:FREQ=DAILY;COUNT=2", "LOCATION:Room 12"));
                CalendarApp.openPopover(d, "Series");
                CalendarApp.inFrame(d, CalendarApp.click("popover-edit") + "return 1;");
                CalendarApp.chooseScope(d, "this");
                change(d, CalendarApp.setField("event-title", "Series here"));
                answer(d, "Series was changed elsewhere", false);
                stored(calendar + "/recurring", "Series", "LOCATION:Room 12", "SUMMARY:Series\r\n");
                for (String name : names(month))
                    if (new String(elsewhere.readInternal(Paths.get(month, name), null).join(), StandardCharsets.UTF_8).contains("Series here"))
                        throw new AssertionError("The day was written as " + name + ", and the series still has it");
            });
            check(failed, "nothing is asked about an entry nobody else changed", () -> {
                put(month, "Another", event("Another"));
                rename(d, "Alone", "Alone one");
                settle(d);
                rename(d, "Alone one", "Alone two");
                settle(d);
                stored(month, "Alone", "SUMMARY:Alone two\r\n");
            });
        } finally {
            if (own != null)
                own.close();
        }
        if (! failed.isEmpty())
            throw new AssertionError(failed.size() + " went wrong: " + String.join("; ", failed));
        System.out.println("PASS");
    }

    static void check(List<String> failed, String name, Check c) {
        System.out.println("== " + name);
        try {
            c.run();
            System.out.println("  ok   " + name);
        } catch (Throwable t) {
            System.out.println("  FAIL " + t.getMessage());
            failed.add(name);
        }
    }

    static void rename(WebDriver d, String from, String to) {
        edit(d, from, CalendarApp.setField("event-title", to));
    }

    static void edit(WebDriver d, String title, String change) {
        CalendarApp.waitInFrame(d, title + " on the grid", "[...document.querySelectorAll('[data-search-event-id]')]"
                + ".some(el => el.textContent.includes('" + title + "'))", 30_000);
        CalendarApp.openPopover(d, title);
        CalendarApp.inFrame(d, CalendarApp.click("popover-edit") + "return 1;");
        change(d, change);
    }

    static void change(WebDriver d, String change) {
        CalendarApp.waitInFrame(d, "the event dialog", "document.getElementById('event-modal-backdrop').classList.contains('open')", 30_000);
        CalendarApp.inFrame(d, change + "return 1;");
        CalendarApp.save(d, "event-save", "event-modal-backdrop");
    }

    /** Answers the question with that title, which is to be on screen, or to come before the save is made. */
    static void answer(WebDriver d, String title, boolean yes) {
        int load = press(d, title, yes);
        if (yes)
            return;
        // what is stored is read again and drawn, and nothing more is written
        d.waitForScript("the calendar to be read again", "window.__cal.loadToken > " + load, 30_000);
        CalendarApp.waitInFrame(d, "all of it", "document.querySelector('[data-pending]').dataset.pending === '0'", 60_000);
        forget();
    }

    static int press(WebDriver d, String title, boolean yes) {
        d.waitForScript("a question or the save", ASKS + " || " + SETTLED, 30_000);
        Object asked = d.script("return " + ASKS + " ? window.__cal.confirm_message : null;");
        if (! title.equals(asked))
            throw new AssertionError("Saved without \"" + title + "\", asked: " + asked);
        d.waitForScript("the dialog", "document.getElementById('confirm-header-id')", 30_000);
        String button = "[...document.querySelectorAll('.pg-dialog__actions button')].find(b => b.textContent.trim() == '" + (yes ? "Yes" : "No") + "')";
        d.waitForScript("nothing to lie over the button", "(() => { const b = " + button + ", r = b.getBoundingClientRect();"
                + " return b.contains(document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2)); })()", 10_000);
        return ((Number) d.script(button + ".click(); return window.__cal.loadToken;")).intValue();
    }

    static void settle(WebDriver d) {
        d.waitForScript("a question or the save", ASKS + " || " + SETTLED, 60_000);
        Object asked = d.script("return " + ASKS + " ? window.__cal.confirm_message : null;");
        if (asked != null)
            throw new AssertionError("Asked: " + asked);
    }

    /** Waits out the seconds for which the page goes by the last state of the account it read. */
    static void forget() {
        WebDriver.sleep(8_000);
    }

    static void put(String directory, String id, String text) {
        elsewhere.writeInternal(Paths.get(directory, id + ".ics"), text.getBytes(StandardCharsets.UTF_8), null).join();
    }

    static List<String> names(String directory) {
        try {
            return elsewhere.dirInternal(Paths.get(directory), null).join();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    static void stored(String directory, String id, String... expected) {
        String text = null;
        // the other session, too, goes by what it read last for a few seconds
        for (int i = 0; i < 10; i++) {
            text = names(directory).contains(id + ".ics") ? new String(elsewhere.readInternal(Paths.get(directory, id + ".ics"), null).join(), StandardCharsets.UTF_8) : "nothing";
            if (Arrays.stream(expected).allMatch(text::contains))
                return;
            WebDriver.sleep(1_000);
        }
        throw new AssertionError("The stored entry isn't as it should be, with " + List.of(expected) + ":\n" + text);
    }

    static LocalDate dayOf(String title) {
        return day.plusDays(TITLES.indexOf(title));
    }

    static String event(String title, String... lines) {
        String at = dayOf(title).toString().replace("-", "");
        List<String> all = new ArrayList<>(List.of("DTSTART:" + at + "T100000Z", "DTEND:" + at + "T110000Z"));
        all.addAll(List.of(lines));
        return CalendarClockChangeTest.vevent(title, title, all.toArray(new String[0]));
    }

    static String task(String title, String... lines) {
        return event(title, lines).replace("VEVENT", "VTODO").replaceAll("DTSTART:.*\r\n", "")
                .replaceAll("DTEND:.*\r\n", "STATUS:NEEDS-ACTION\r\n");
    }
}
