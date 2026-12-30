import java.nio.file.*;
import java.time.*;
import java.time.format.*;
import java.util.*;

/** Creates an event the way a person does - through the app's own dialog - and reads back what
 *  was stored for it.
 *
 *  The assertion is on the file in the store, not on the grid: the app can show an event it never
 *  managed to write, and the point of a calendar is that another client reads the same .ics. The
 *  event is then found again after a full reload, which is the only proof that what came back off
 *  disk is what went in.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarEventTest.java [engine] [url]
 */
public class CalendarEventTest {
    static Fixtures.Account me;

    static final String TITLE = "Quarterly review";
    static final String WHERE = "Room 2, upstairs";
    static final String LINK = "https://example.com/agenda_(draft)";

    /** What blocks finds of Week's titles, once it finds them shown or after 10 s: FullCalendar places
     *  its blocks again once it has measured its slots, and a slow engine can be seen before. */
    static Object weekTitles(WebDriver d, String blocks) {
        long end = System.currentTimeMillis() + 10_000;
        Object titles = CalendarApp.inFrame(d, blocks, TITLE);
        while (! "shown".equals(titles) && System.currentTimeMillis() < end) {
            WebDriver.sleep(250);
            titles = CalendarApp.inFrame(d, blocks, TITLE);
        }
        return titles;
    }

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

        // Tomorrow, so the event is in the month the grid opens on and the day it lands on is
        // never yesterday by the time the assertions run.
        LocalDate day = LocalDate.now().plusDays(1);
        String date = day.format(DateTimeFormatter.ISO_LOCAL_DATE);

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);
        Path downloads = Temp.directory("peergos-calendar-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            System.out.println("calendar open");

            CalendarApp.newEntry(d, "add-menu-event", "event-modal-backdrop");
            CalendarApp.inFrame(d,
                    CalendarApp.setField("event-title", TITLE)
                            + CalendarApp.setField("event-location", WHERE)
                            + CalendarApp.setField("event-description", "Agenda (" + LINK + ").")
                            + CalendarApp.setField("event-start-date", date)
                            + CalendarApp.setField("event-start-time", "10:00")
                            + CalendarApp.setField("event-end-date", date)
                            + CalendarApp.setField("event-end-time", "11:00")
                            + "return 1;");
            // leaving a changed form asks first, over the form, and Cancel goes back to it
            CalendarApp.inFrame(d, CalendarApp.click("event-cancel") + "return 1;");
            CalendarApp.waitInFrame(d, "the question over the form, where Discard is",
                    "(() => { let ok = document.getElementById('confirm-ok'), r = ok.getBoundingClientRect();"
                            + " return r.width > 0 && document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2) === ok; })()", 10_000);
            CalendarApp.inFrame(d, CalendarApp.click("confirm-cancel") + "return 1;");
            CalendarApp.waitInFrame(d, "the form again, as it was",
                    "!document.getElementById('confirm-modal-backdrop').classList.contains('open')"
                            + " && document.getElementById('event-modal-backdrop').classList.contains('open')"
                            + " && document.getElementById('event-title').value === " + CalendarApp.quote(TITLE), 10_000);
            System.out.println("  ok   leaving a changed form asks first, over the form");
            CalendarApp.save(d, "event-save", "event-modal-backdrop");

            String calendar = CalendarApp.directoryOf(d, me.name());
            String month = calendar + "/" + day.getYear() + "/" + day.getMonthValue();
            String filename = CalendarApp.awaitFileSaying(d, month, "SUMMARY:" + TITLE);
            System.out.println("stored as " + month + "/" + filename);
            if (! filename.endsWith(".ics"))
                throw new AssertionError("Stored under a name no other client would read: " + filename);

            String ics = CalendarApp.read(d, month, filename);
            CalendarApp.assertHas(ics, "BEGIN", "VCALENDAR");
            CalendarApp.assertHas(ics, "SUMMARY", TITLE);
            // RFC 5545 escapes the comma; a client reading this back must see one location.
            CalendarApp.assertHas(ics, "LOCATION", "Room 2\\, upstairs");
            CalendarApp.assertTimeIs(ics, "DTSTART", day.atTime(10, 0));
            CalendarApp.assertTimeIs(ics, "DTEND", day.atTime(11, 0));
            CalendarApp.assertContains(ics, "END:VCALENDAR");

            // Everything above could still be a page that never let go of its own state.
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            CalendarApp.waitInFrame(d, "the event to come back from the store",
                    "Array.from(document.querySelectorAll('[data-search-event-id]'))"
                            + ".some(e => e.textContent.indexOf(" + CalendarApp.quote(TITLE) + ") !== -1)",
                    60_000);
            System.out.println("  ok   on the grid again after a reload");

            // The frame's sandbox opens no windows, so the host opens a link in the description,
            // and says where it goes first. What it opens is read off window.open: the driver has
            // no call for another tab.
            CalendarApp.openPopover(d, TITLE);
            CalendarApp.inFrame(d, "let link = document.querySelector('#popover-description a');"
                    + "if (!link || link.textContent !== arguments[0])"
                    + "  throw new Error('no link for the address in ' + document.getElementById('popover-description').textContent);"
                    + "link.click(); return 1;", LINK);
            d.waitForScript("Peergos' question about the link", "!!document.getElementById('confirm-body-id')", 30_000);
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "return document.getElementById('event-popover').classList.contains('open');")))
                throw new AssertionError("The details should stay open under the host's question about their link");
            Object opened = d.script("let opened = [];"
                    + "window.open = function() { opened.push(Array.from(arguments).join(' ')); return null; };"
                    + "let said = document.getElementById('confirm-body-id').textContent.trim();"
                    + "Array.from(document.querySelectorAll('.pg-dialog__actions button'))"
                    + "  .find(b => b.textContent.trim() === 'Yes').click();"
                    + "return said === arguments[0] && opened.join('|') === arguments[0] + ' _blank noopener,noreferrer'"
                    + "  ? 'opened' : said + ' / ' + opened.join('|');", LINK);
            if (! "opened".equals(opened))
                throw new AssertionError("The host should name the address, then open it in a tab of its own: " + opened);
            CalendarApp.inFrame(d, "hostSend({type: 'openLink', url: 'javascript:alert(1)'});"
                    + "hostSend({type: 'openLink', url: 'file:///etc/hosts'}); return 1;");
            WebDriver.sleep(1500);
            if (! Boolean.FALSE.equals(d.script("return !!document.getElementById('confirm-header-id')")))
                throw new AssertionError("Only http and https addresses should get as far as a question");
            // Nor does an address with a name or password in it, which a description shows as text.
            // The full stops and brackets that end a sentence come off an address in one pass,
            // however many there are.
            CalendarApp.inFrame(d, "hostSend({type: 'openLink', url: 'https://user:secret@example.com/'}); return 1;");
            WebDriver.sleep(1500);
            if (! Boolean.FALSE.equals(d.script("return !!document.getElementById('confirm-header-id')")))
                throw new AssertionError("An address with a name or password in it should not get as far as a question");
            Object drawn = CalendarApp.inFrame(d, "let el = document.createElement('div');"
                    + "fillWithLinks(el, 'See https://user:secret@example.com/x, then (https://example.org/a_(b)).');"
                    + "let links = Array.from(el.querySelectorAll('a')).map(a => a.textContent).join(' ');"
                    + "let started = performance.now();"
                    + "fillWithLinks(el, 'http://a' + ')'.repeat(40000));"
                    + "return links + ' | ' + el.querySelector('a').textContent + ' | ' + (performance.now() - started < 2000 ? 'at once' : 'slowly');");
            if (! "https://example.org/a_(b) | http://a | at once".equals(drawn))
                throw new AssertionError("A description's links should be its plain addresses, without what ends the sentence: " + drawn);
            // One question at a time: an address asked for while another's is on screen does not take its place.
            CalendarApp.inFrame(d, "hostSend({type: 'openLink', url: 'https://first.example/'}); return 1;");
            d.waitForScript("the question about the first address", "!!document.getElementById('confirm-body-id')", 30_000);
            CalendarApp.inFrame(d, "hostSend({type: 'openLink', url: 'https://second.example/'}); return 1;");
            WebDriver.sleep(1500);
            Object asked = d.script("let said = document.getElementById('confirm-body-id').textContent.trim();"
                    + "Array.from(document.querySelectorAll('.pg-dialog__actions button')).find(b => b.textContent.trim() === 'No').click();"
                    + "return said;");
            if (! "https://first.example/".equals(asked))
                throw new AssertionError("A second address should not replace the question on screen: " + asked);
            d.waitForScript("the question to go", "!document.getElementById('confirm-header-id')", 10_000);
            System.out.println("  ok   a link in the description is opened by the host, after asking");

            // "Email event" as text is a draft in the mail app, which is the host's to open as well.
            // This account has no Email app, so the app asks what to send first.
            d.script("window.__mail = []; window.__mailTab = [];"
                    + "HTMLAnchorElement.prototype.click = function() {"
                    + "  window.__mail.push(this.href); window.__mailTab.push(this.target + ' ' + this.rel); }; return 1;");
            CalendarApp.openPopover(d, TITLE);
            CalendarApp.inFrame(d, CalendarApp.click("popover-email") + "return 1;");
            CalendarApp.waitInFrame(d, "the question of what to email",
                    "document.getElementById('email-choice-modal-backdrop').classList.contains('open')", 10_000);
            CalendarApp.inFrame(d, CalendarApp.click("email-choice-confirm") + "return 1;");
            d.waitForScript("the host to open a draft", "window.__mail.length > 0", 10_000);
            Object draft = d.script("let m = window.__mail.join('|');"
                    + "return m.startsWith('mailto:?subject=' + encodeURIComponent(arguments[0]) + '&body=')"
                    + "  && m.includes(encodeURIComponent(arguments[1])) && ! m.includes('|') ? 'draft' : m;",
                    TITLE, WHERE);
            if (! "draft".equals(draft))
                throw new AssertionError("The host should open one draft, to nobody, with the entry's details: " + draft);
            // A browser that lets a web page be its mail handler would hand that page the Peergos tab,
            // so there the draft asks for a tab of its own. WebKit has no such handlers.
            Browsers.Engine browser = Browsers.engine(engine);
            boolean webHandlers = browser != Browsers.Engine.WEBKIT && browser != Browsers.Engine.SAFARI;
            Object tab = d.script("return window.__mailTab.join('|');");
            if (! (webHandlers ? "_blank noopener noreferrer" : " ").equals(tab))
                throw new AssertionError("The draft should ask for a tab of its own only where a web page can be the mail"
                        + " handler (" + webHandlers + " here): '" + tab + "'");
            // Whatever the frame sends, the draft has one line of subject, the line breaks RFC 6068 asks for
            // and a length a mail app takes, and a second one asked for straight after is not opened.
            WebDriver.sleep(2100);
            d.script("window.__mail = []; return 1;");
            CalendarApp.inFrame(d, "hostSend({type: 'openMail', subject: 'one\\r\\ntwo', body: 'a\\nb\\n' + 'x'.repeat(5000)});"
                    + "hostSend({type: 'openMail', subject: 'second', body: 'second'}); return 1;");
            d.waitForScript("the host to open a second draft", "window.__mail.length > 0", 10_000);
            WebDriver.sleep(500);
            Object bounded = d.script("let m = window.__mail.join('|');"
                    + "return m.startsWith('mailto:?subject=one%20two&body=a%0D%0Ab%0D%0Axxx') && m.endsWith('x...')"
                    + "  && m.length < 2048 && ! m.includes('|') ? 'bounded' : m.slice(0, 120) + ' (' + m.length + ')';");
            if (! "bounded".equals(bounded))
                throw new AssertionError("A draft should be bounded in what it says and how often: " + bounded);
            // The length is the address's own: Greek is six characters a letter there. A cut falls between
            // characters, and half of a surrogate pair, which no address can carry, is left out.
            WebDriver.sleep(2100);
            d.script("window.__mail = []; return 1;");
            CalendarApp.inFrame(d, "hostSend({type: 'openMail', subject: '\\u03b1'.repeat(100),"
                    + " body: '\\ud83d' + '\\u03b2 \\u03b3\\n'.repeat(2000)}); return 1;");
            d.waitForScript("the host to open a draft in Greek", "window.__mail.length > 0", 10_000);
            Object greek = d.script("let m = window.__mail.join('|'), whole = true;"
                    + "try { decodeURIComponent(m); } catch (e) { whole = false; }"
                    + "return m.startsWith('mailto:?subject=' + '%CE%B1'.repeat(50) + '...&body=' + '%CE%B2%20%CE%B3%0D%0A'.repeat(80))"
                    + "  && m.endsWith('%CE%B3...') && whole && m.length < 2048 ? 'bounded' : m.slice(0, 120) + ' (' + m.length + ')';");
            if (! "bounded".equals(greek))
                throw new AssertionError("A draft in Greek should be as long an address as any other, cut between characters: " + greek);
            System.out.println("  ok   Email event as text opens a draft through the host");

            // Android's Back is a step back in history here. It closes the "+N" list of a day that
            // holds more than its cell shows, alone and with the details of one of its entries. The
            // list stays in the window, however long a title in it.
            for (int i = 1; i <= 8; i++)
                CalendarApp.write(d, month, "crowd-" + i + ".ics", String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
                        "PRODID:-//browser test//EN", "BEGIN:VEVENT", "UID:crowd-" + i, "DTSTAMP:20260101T090000Z",
                        "DTSTART;VALUE=DATE:" + day.format(DateTimeFormatter.BASIC_ISO_DATE),
                        "DTEND;VALUE=DATE:" + day.plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE),
                        "SUMMARY:Crowd " + i + (i == 8 ? " " + "with a long title ".repeat(30) : ""),
                        "END:VEVENT", "END:VCALENDAR", ""));
            CalendarApp.write(d, month, "fifty.ics", String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
                    "PRODID:-//browser test//EN", "BEGIN:VEVENT", "UID:fifty", "DTSTAMP:20260101T090000Z",
                    "DTSTART:" + day.format(DateTimeFormatter.BASIC_ISO_DATE) + "T140000",
                    "DTEND:" + day.format(DateTimeFormatter.BASIC_ISO_DATE) + "T145000",
                    "SUMMARY:Fifty minutes", "END:VEVENT", "END:VCALENDAR", ""));
            CalendarEmptyTest.refresh(d);
            CalendarApp.monthView(d);
            String more = "Array.from(document.querySelectorAll('#calendar [role=\"gridcell\"] *'))"
                    + ".find(e => e.children.length === 0 && /^\\+\\d/.test(e.textContent.trim()))";
            String list = "document.querySelector('.pg-more-list:not([hidden])')";
            String details = "document.getElementById('event-popover').classList.contains('open')";
            CalendarApp.waitInFrame(d, "a day with more than it shows", more, 30_000);
            CalendarApp.inFrame(d, more + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the list of the day's entries", list, 10_000);
            Object inside = CalendarApp.inFrame(d, "let r = " + list + ".getBoundingClientRect();"
                    + "return r.left >= 0 && r.right <= window.innerWidth ? 'inside'"
                    + "  : Math.round(r.left) + '..' + Math.round(r.right) + ' of ' + window.innerWidth;");
            if (! "inside".equals(inside))
                throw new AssertionError("A day's \"+N\" list should stay in the window with a long title in it: " + inside);
            CalendarApp.inFrame(d, "history.back(); return 1;");
            CalendarApp.waitInFrame(d, "Back to take the list away, with no step left to go back over",
                    "!document.querySelector('.pg-more-list') && !!(history.state && history.state.calendarRoot)", 10_000);
            CalendarApp.inFrame(d, more + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the list again", list, 10_000);
            CalendarApp.inFrame(d, "document.querySelector('.pg-more-list [data-search-event-id]').click(); return 1;");
            CalendarApp.waitInFrame(d, "the details of an entry in the list", details, 10_000);
            CalendarApp.inFrame(d, "history.back(); return 1;");
            CalendarApp.waitInFrame(d, "Back to close the details and take the list under them away",
                    "!document.querySelector('.pg-more-list') && !" + details, 10_000);
            System.out.println("  ok   Back closes the \"+N\" list, alone and under the details of one of its entries, and the list stays in the window");

            // Week gives a timed block whole lines of its title: an hour has room for one under its time,
            // and a shorter block shows its title alone, at any width. Tomorrow is in this week or the next.
            String fifty = "Array.from(document.querySelectorAll('#calendar [data-event-all-day=\"0\"]'))"
                    + ".find(b => b.textContent.indexOf('Fifty minutes') !== -1)";
            CalendarApp.inFrame(d, "Array.from(document.querySelectorAll('#calendar [role=\"tab\"]'))"
                    + ".find(t => t.textContent.trim() === 'Week').click(); return 1;");
            try {
                CalendarApp.waitInFrame(d, "tomorrow in this week", "!!" + fifty, 5_000);
            } catch (IllegalStateException nextWeek) {
                CalendarApp.nextPeriod(d);
                CalendarApp.waitInFrame(d, "tomorrow in the week after", "!!" + fifty, 30_000);
            }
            String blocks = "let block = text => Array.from(document.querySelectorAll('#calendar [data-event-all-day=\"0\"]'))"
                    + "  .find(b => b.textContent.indexOf(text) !== -1);"
                    + "let hour = block(arguments[0]), title = hour.querySelector('.pg-event-title'), style = getComputedStyle(title);"
                    + "let line = title.clientHeight - parseFloat(style.paddingTop) - parseFloat(style.paddingBottom);"
                    + "let time = getComputedStyle(hour.querySelector('.pg-event-time')).display !== 'none';"
                    + "let fifty = block('Fifty minutes'), short = fifty.querySelector('.pg-event-title').clientHeight;"
                    // measured once the hour from 10 to 11 fills the grid's 10 to 11, as the grid is now, but for the
                    // theme's insets: a block placed for a wider grid, or before the grid was measured, would pass
                    + "let at = t => document.querySelector('#calendar [data-time=\"' + t + ':00:00\"]').getBoundingClientRect().top;"
                    + "let box = hour.getBoundingClientRect();"
                    + "let placed = box.top >= at(10) && box.bottom <= at(11) && at(11) - at(10) - box.height <= 10;"
                    + "return placed && line >= 17 && time && short >= 12 && fifty.classList.contains('pg-short') ? 'shown'"
                    + "  : 'an hour ' + line + 'px' + (time ? '' : ' without its time') + ', fifty minutes ' + short + 'px'"
                    + "  + (placed ? '' : ', the hour drawn at ' + Math.round(box.top) + '..' + Math.round(box.bottom) + ' over ' + Math.round(at(10)) + '..' + Math.round(at(11)));";
            Object titles = weekTitles(d, blocks);
            if (! "shown".equals(titles))
                throw new AssertionError("Week should show an hour's time and a line of its title, and a shorter entry's title: " + titles);
            // the theme's half hour is smaller in a narrower Week
            String week = "document.querySelector('" + CalendarApp.FRAME + "')";
            d.script(week + ".style.maxWidth = '800px'; return 1;");
            CalendarApp.waitInFrame(d, "the frame to be 800px wide", "window.innerWidth === 800", 20_000);
            titles = weekTitles(d, blocks);
            d.script(week + ".style.maxWidth = ''; return 1;");
            if (! "shown".equals(titles))
                throw new AssertionError("A Week 800px wide should show an hour's time and a line of its title, and a shorter entry's title: " + titles);
            CalendarApp.monthView(d);
            System.out.println("  ok   Week shows the title of an hour and of fifty minutes");

            int width = ((Number) d.script("return window.outerWidth;")).intValue();
            int height = ((Number) d.script("return window.outerHeight;")).intValue();

            // With the calendar list open in a narrower window, a week's first day is too narrow for its
            // week number and a centred date side by side: the date moves past the number.
            d.setWindowRect(1000, height);
            CalendarApp.waitInFrame(d, "a narrower window", "window.innerWidth <= 1000", 20_000);
            CalendarApp.inFrame(d, "if (document.getElementById('sidebar').classList.contains('collapsed'))"
                    + "  document.getElementById('sidebar-toggle-button').click(); return 1;");
            CalendarApp.waitInFrame(d, "the list open, and a first day too narrow for both side by side",
                    "document.getElementById('sidebar').getAnimations().length === 0"
                            + " && document.querySelector('#calendar [role=\"gridcell\"][data-date]').getBoundingClientRect().width < 126", 10_000);
            Object clear = CalendarApp.inFrame(d, "let weeks = 0, under = [];"
                    + "for (let row of document.querySelectorAll('#calendar [role=\"row\"]')) {"
                    + "  let badge = row.querySelector(':scope > [aria-hidden=\"true\"][aria-label]'),"
                    + "      date = row.querySelector('[role=\"gridcell\"] [data-day-number]');"
                    + "  if (! badge || ! date) continue;"
                    + "  let b = badge.getBoundingClientRect(), n = date.getBoundingClientRect(); weeks++;"
                    + "  if (b.right > n.left && n.right > b.left && b.bottom > n.top && n.bottom > b.top) under.push(date.textContent);"
                    + "}"
                    + "return weeks > 0 && under.length === 0 ? 'clear' : weeks + ' weeks, under the number: ' + under.join(' ');");
            if (! "clear".equals(clear))
                throw new AssertionError("A week's number should not lie over its first date with the calendar list open: " + clear);
            d.setWindowRect(width, height);
            CalendarApp.waitInFrame(d, "the wide window again", "window.innerWidth > 1000", 20_000);
            System.out.println("  ok   a week number keeps clear of the first date with the calendar list open");

            // At a phone's width the + is by the right edge, and its menu opens on the screen, not off it;
            // a week number opens the phone's week, 3 days. The width is what the browser gives: Firefox
            // goes no narrower than about 500px.
            CalendarApp.openPopover(d, TITLE);
            d.setWindowRect(400, 800);
            CalendarApp.waitInFrame(d, "the phone's toolbar",
                    "window.innerWidth <= 700 && !!document.getElementById('view-menu-button').offsetParent", 20_000);
            if (! Boolean.FALSE.equals(CalendarApp.inFrame(d, "return document.getElementById('event-popover').classList.contains('open');")))
                throw new AssertionError("Details placed for the wide layout should close when the window becomes a phone's width");
            Object menu = CalendarApp.inFrame(d, "let add = document.getElementById('toolbar-add-button'); add.click();"
                    + "let m = document.getElementById('add-menu').getBoundingClientRect();"
                    + "let fits = m.width > 0 && m.left >= 0 && m.right <= window.innerWidth"
                    + "  && document.documentElement.scrollWidth <= window.innerWidth;"
                    + "add.click();"
                    + "return fits ? 'fits' : Math.round(m.left) + '..' + Math.round(m.right) + ' of ' + window.innerWidth;");
            if (! "fits".equals(menu))
                throw new AssertionError("The + menu should open within a phone's screen: " + menu);
            CalendarApp.inFrame(d, CalendarApp.click("view-menu-button")
                    + "document.querySelector('#view-menu [data-view=\"timeGridDay\"]').click(); return 1;");
            String weekLink = "Array.from(document.querySelectorAll('#calendar [role=\"link\"]'))"
                    + ".find(e => /^W\\s?\\d+$/.test(e.textContent.trim()))";
            CalendarApp.waitInFrame(d, "Day and its week number",
                    "document.getElementById('calendar').dataset.view === 'timeGridDay' && " + weekLink, 10_000);
            CalendarApp.inFrame(d, weekLink + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the week number to open 3 days, as the menu names it",
                    "document.getElementById('calendar').dataset.view === 'timeGrid3Day'"
                            + " && document.getElementById('view-menu-label').textContent === '3 days'", 10_000);
            // A week across the new year is named by its months in a phone's title, which its days
            // overrun: a year whose 1st of January is a Wednesday has one.
            int year = LocalDate.now().getYear();
            while (LocalDate.of(year + 1, 1, 1).getDayOfWeek() != DayOfWeek.WEDNESDAY)
                year++;
            CalendarApp.inFrame(d, CalendarApp.click("view-menu-button")
                    + "document.querySelector('#view-menu [data-view=\"listWeek\"]').click(); return 1;");
            CalendarApp.waitInFrame(d, "Agenda on a phone", "document.getElementById('calendar').dataset.view === 'listWeek'", 10_000);
            CalendarApp.gotoMonth(d, year + "-12-01");
            String phoneTitle = "document.getElementById('phone-title')";
            for (int i = 0; i < 6 && ! Boolean.TRUE.equals(CalendarApp.inFrame(d,
                    "return " + phoneTitle + ".textContent.indexOf('" + (year + 1) + "') !== -1;")); i++) {
                CalendarApp.nextPeriod(d);
                WebDriver.sleep(300);
            }
            Object named = CalendarApp.inFrame(d, "let t = " + phoneTitle + ";"
                    + "return /^\\D+" + year + "\\D+" + (year + 1) + "$/.test(t.textContent.trim()) && t.scrollWidth <= t.clientWidth"
                    + "  ? 'fits' : t.textContent + ' in ' + t.clientWidth + 'px';");
            if (! "fits".equals(named))
                throw new AssertionError("A phone's title should name a week across the new year by its months, and fit: " + named);
            // a day's "+N" list, a sheet on a phone, goes as the details do when the window widens
            CalendarApp.inFrame(d, CalendarApp.click("view-menu-button")
                    + "document.querySelector('#view-menu [data-view=\"dayGridMonth\"]').click(); return 1;");
            CalendarApp.gotoMonth(d, date);
            CalendarApp.waitInFrame(d, "a day with more than it shows on a phone", more, 30_000);
            CalendarApp.inFrame(d, more + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the list of the day's entries on a phone", list, 10_000);
            d.setWindowRect(width, height);
            CalendarApp.waitInFrame(d, "the wide window again, with the list closed", "window.innerWidth > 700 && !" + list, 20_000);
            System.out.println("  ok   on a phone the + menu stays on the screen, a week number opens 3 days, the new year's week is named by its months and the \"+N\" list closes as it widens");

            // The host lays the frame out in its own time, and a frame that starts before it has has no
            // width, or less than it will: the app comes up as it would on a phone. Given its width, it is
            // this wide window's calendar after all: Month, every view in the toolbar, the calendar list
            // where it fits. Each time as the first time, with no view it was left on to open on.
            String frame = "document.querySelector('" + CalendarApp.FRAME + "')";
            for (int start : new int[] {0, 300}) {
                // narrowed first: a frame loaded again starts at the width it had
                d.script(frame + ".style.maxWidth = '" + start + "px'; return 1;");
                CalendarApp.waitInFrame(d, "the frame to be " + start + "px wide", "window.innerWidth === " + start, 20_000);
                CalendarApp.inFrame(d, "window.pgBefore = true; localStorage.removeItem('calendar.view'); return 1;");
                d.script("let f = " + frame + "; f.src = f.src; return 1;");
                CalendarApp.waitInFrame(d, "the app to start again in a frame " + start + "px wide",
                        "!window.pgBefore && window.innerWidth === " + start
                                + " && document.getElementById('calendar').dataset.view === 'listWeek'", 60_000);
                d.script(frame + ".style.maxWidth = ''; return 1;");
                CalendarApp.waitInFrame(d, "the frame started " + start + "px wide, given its width, to show the month, every view and the calendar list",
                        "window.innerWidth > 700 && document.getElementById('calendar').dataset.view === 'dayGridMonth'"
                                + " && ['Year', 'Month', 'Week', 'Day', 'Agenda'].every(name =>"
                                + "   Array.from(document.querySelectorAll('#calendar button')).some(b => b.textContent.trim() === name))"
                                + " && document.getElementById('sidebar').classList.contains('collapsed') === (window.innerWidth < 1200)",
                        20_000);
            }
            System.out.println("  ok   a frame that starts before the host has sized it is the wide window's calendar once it has");

            // Firefox keeps a new size to itself until it paints the frame: a calendar that starts in between is
            // no phone's. 900px, as above 1200 the open calendar list has Firefox look at the size first.
            if (engine.equals("firefox")) {
                for (int after = 0; after < 60; after += 10) {
                    d.script(frame + ".style.maxWidth = '300px'; return 1;");
                    CalendarApp.waitInFrame(d, "the frame to be 300px wide", "window.innerWidth === 300", 20_000);
                    CalendarApp.inFrame(d, "window.pgBefore = true; localStorage.removeItem('calendar.view'); return 1;");
                    d.script("let f = " + frame + "; f.style.transform = 'translateX(-9999px)';"
                            + " requestAnimationFrame(() => requestAnimationFrame(() => { f.src = f.src;"
                            + "   setTimeout(() => f.style.maxWidth = '900px', arguments[0]); })); return 1;", after);
                    CalendarApp.waitInFrame(d, "the app to start again out of sight",
                            "!window.pgBefore && document.getElementById('calendar').dataset.view", 60_000);
                    d.script(frame + ".style.transform = ''; return 1;");
                    CalendarApp.waitInFrame(d, "a frame given its width " + after + "ms into its load, out of sight, to show the month and no phone's bar",
                            "window.innerWidth === 900 && document.getElementById('calendar').dataset.view === 'dayGridMonth'"
                                    + " && !(document.getElementById('view-menu-button') || {}).offsetParent", 20_000);
                }
                d.script(frame + ".style.maxWidth = ''; return 1;");
                System.out.println("  ok   so is one whose width comes before Firefox first paints it");
            }

            // Used, or turned as a phone is, before it is given its width, it stays as it was left.
            // A turn is faked: no driver turns a screen. Firefox's driver can't change what the page sees.
            List<String> uses = new ArrayList<>(List.of("document.body.dispatchEvent(new PointerEvent('pointerdown', {bubbles: true}))"));
            if (! engine.equals("firefox"))
                uses.add("let was = (screen.orientation || {}).type || '';"
                        + "Object.defineProperty(screen, 'orientation', {configurable: true,"
                        + "  get: () => ({type: was.indexOf('portrait') === 0 ? 'landscape-primary' : 'portrait-primary'})})");
            for (String use : uses) {
                d.script(frame + ".style.maxWidth = '300px'; return 1;");
                CalendarApp.waitInFrame(d, "the frame to be 300px wide", "window.innerWidth === 300", 20_000);
                CalendarApp.inFrame(d, "window.pgBefore = true; localStorage.removeItem('calendar.view'); return 1;");
                d.script("let f = " + frame + "; f.src = f.src; return 1;");
                CalendarApp.waitInFrame(d, "the app to start again in a frame 300px wide",
                        "!window.pgBefore && window.innerWidth === 300 && document.getElementById('calendar').dataset.view === 'listWeek'", 60_000);
                CalendarApp.inFrame(d, use + "; return 1;");
                d.script(frame + ".style.maxWidth = ''; return 1;");
                CalendarApp.waitInFrame(d, "the frame to be given its width", "window.innerWidth > 700", 20_000);
                WebDriver.sleep(1500);
                Object left = CalendarApp.inFrame(d, "return document.getElementById('calendar').dataset.view;");
                if (! "listWeek".equals(left))
                    throw new AssertionError("A calendar used or turned before the frame had its width should stay as it was left,"
                            + " after " + use + ": " + left);
            }
            System.out.println("  ok   a calendar used" + (uses.size() > 1 ? " or turned" : "") + " before the host has sized its frame stays as it was left");

            // An entry the host shows by then, as it does for a reminder, is shown again once it has its width.
            d.script(frame + ".style.maxWidth = '300px'; return 1;");
            CalendarApp.waitInFrame(d, "the frame to be 300px wide", "window.innerWidth === 300", 20_000);
            CalendarApp.inFrame(d, "window.pgBefore = true; localStorage.removeItem('calendar.view'); return 1;");
            d.script("let f = " + frame + "; f.src = f.src; return 1;");
            CalendarApp.waitInFrame(d, "the app to start again in a frame 300px wide",
                    "!window.pgBefore && window.innerWidth === 300 && document.getElementById('calendar').dataset.view === 'listWeek'", 60_000);
            String shown = "document.getElementById('event-popover').classList.contains('open')"
                    + " && document.getElementById('event-popover').textContent.indexOf('Fifty minutes') !== -1";
            d.script(frame + ".contentWindow.postMessage({type: 'showEntry', id: 'fifty',"
                    + " at: new Date(arguments[0], arguments[1], arguments[2], 14).getTime()}, '*'); return 1;",
                    day.getYear(), day.getMonthValue() - 1, day.getDayOfMonth());
            CalendarApp.waitInFrame(d, "the entry the host showed", shown, 30_000);
            d.script(frame + ".style.maxWidth = ''; return 1;");
            CalendarApp.waitInFrame(d, "the entry the host showed, shown again in the month once the frame has its width",
                    "window.innerWidth > 700 && document.getElementById('calendar').dataset.view === 'dayGridMonth' && " + shown, 20_000);
            CalendarApp.inFrame(d, "document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true})); return 1;");
            System.out.println("  ok   an entry the host shows before it has sized the frame is shown again once it has");
            CalendarApp.waitInFrame(d, "the details closed", "!document.getElementById('event-popover').classList.contains('open')", 10_000);
            // A refresh pressed while a save is still on its way reads the store once it has landed:
            // read before, the entry is gone until the refresh after. The save is held 3 s here.
            d.script("const vm = window.__cal, write = vm.updateCalendarEvent;"
                    + " vm.updateCalendarEvent = function(c, item) { vm.updateCalendarEvent = write; const f = peergos.shared.util.Futures.incomplete();"
                    + " setTimeout(() => write.call(vm, c, item).thenApply(r => { f.complete(r); return null; })"
                    + ".exceptionally(t => { f.completeExceptionally(t); return null; }), 3000); return f; }; return 1;");
            String refreshed = "Saved just before a refresh";
            CalendarApp.newEntry(d, "add-menu-event", "event-modal-backdrop");
            CalendarApp.inFrame(d, CalendarApp.setField("event-title", refreshed)
                    + CalendarApp.setField("event-start-date", date) + CalendarApp.setField("event-start-time", "10:00")
                    + CalendarApp.setField("event-end-date", date) + CalendarApp.setField("event-end-time", "11:00") + "return 1;");
            CalendarApp.save(d, "event-save", "event-modal-backdrop");
            CalendarApp.inFrame(d, "window.__reloaded = false; new MutationObserver(() => window.__reloaded = true)"
                    + ".observe(document.getElementById('load-progress'), {attributes: true, attributeFilter: ['data-pending']});"
                    + " document.getElementById('overflow-refresh-button').click(); return 1;");
            CalendarApp.waitInFrame(d, "the refresh", "window.__reloaded && document.getElementById('load-progress').dataset.pending === '0'", 60_000);
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "return Array.from(document.querySelectorAll('[data-search-event-id]'))"
                    + ".some(e => e.textContent.indexOf(" + CalendarApp.quote(refreshed) + ") !== -1);")))
                throw new AssertionError("An entry saved just before a refresh is gone after it");
            System.out.println("  ok   a refresh waits for a save still on its way");

            // A load can land under an open form, as when an import that was cancelled ends: the save
            // replaces the entry it drew again, rather than leaving that one beside the edited one.
            CalendarApp.openPopover(d, refreshed);
            CalendarApp.inFrame(d, CalendarApp.click("popover-edit") + "return 1;");
            CalendarApp.waitInFrame(d, "the form", "document.getElementById('event-modal-backdrop').classList.contains('open')", 10_000);
            String edited = "Edited across a load";
            CalendarApp.inFrame(d, CalendarApp.setField("event-title", edited) + "window.__reloaded = false;"
                    + " document.getElementById('overflow-refresh-button').click(); return 1;");
            CalendarApp.waitInFrame(d, "the load under the form", "window.__reloaded && document.getElementById('load-progress').dataset.pending === '0'", 60_000);
            CalendarApp.save(d, "event-save", "event-modal-backdrop");
            Object left = CalendarApp.inFrame(d, "let shown = Array.from(document.querySelectorAll('[data-search-event-id]')).map(e => e.textContent);"
                    + " return [" + CalendarApp.quote(refreshed) + ", " + CalendarApp.quote(edited) + "].map(t => shown.filter(s => s.indexOf(t) !== -1).length).join();");
            if (! "0,1".equals(left))
                throw new AssertionError("Saving a form a load landed under should leave the edited entry alone, not (old,edited) " + left);
            System.out.println("  ok   an entry saved from a form that a load landed under is there once");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }
}
