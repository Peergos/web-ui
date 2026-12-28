import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.user.UserContext;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Address Book's contact card: labels, the quick actions, export and copy, the menus, the fields
 *  added on request, and the letters down a phone's list.
 *
 *  What is saved is read back over the api, line by line: a label taken off or added, a prefix
 *  or a nickname, changes its own line and no other, and a save with nothing changed keeps
 *  every line. What leaves the app - a number to call, an address to write to, a website, a
 *  .vcf file - is read where Peergos opens or saves it, and an export is the stored text itself.
 *
 *  Usage: java -cp ../server/Peergos.jar AddressBookCardTest.java [engine] [peergos url]
 */
public class AddressBookCardTest {

    static final String CRLF = "\r\n";

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    static String card(String... lines) {
        return "BEGIN:VCARD" + CRLF + String.join(CRLF, lines) + CRLF + "END:VCARD" + CRLF;
    }

    /** A card's lines, but for its revision, which every save writes anew. */
    static Set<String> lines(String card) {
        return Arrays.stream(card.split(CRLF)).filter(l -> ! l.isEmpty() && ! l.startsWith("REV:")
                && ! l.equals("BEGIN:VCARD") && ! l.equals("END:VCARD")).collect(Collectors.toCollection(TreeSet::new));
    }

    static String waitForCard(UserContext api, String book, String uid, String text) {
        long until = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < until) {
            Optional<String> c = AddressBookTest.stored(api, book).stream().filter(x -> x.contains("UID:" + uid + CRLF) && x.contains(text)).findFirst();
            if (c.isPresent())
                return c.get();
            WebDriver.sleep(1000);
        }
        throw new AssertionError("Nothing stored for " + uid + " with " + text + ": " + AddressBookTest.stored(api, book));
    }

    static Object inFrame(WebDriver d, String body, Object... args) {
        return AddressBookTest.inFrame(d, body, args);
    }

    static Object waitInFrame(WebDriver d, String what, String body, Object... args) {
        return AddressBookTest.waitInFrame(d, what, body, args);
    }

    static String quick(String label) {
        return "[...document.querySelectorAll('#detail .quick')].find(b => b.textContent.trim() === '" + label + "')";
    }

    // what leaves the page through Peergos: the links it follows, the files it saves, and the
    // windows it opens, each recorded rather than acted on
    static final String RECORD = "window.__links = []; window.__saved = []; window.__opened = [];"
            + " HTMLAnchorElement.prototype.click = function() { window.__links.push(this.href + ' ' + this.target + ' ' + this.download); };"
            + " const made = URL.createObjectURL; URL.createObjectURL = b => { b.text().then(t => window.__saved.push(t)); return made.call(URL, b); };"
            + " window.open = function() { window.__opened.push(Array.from(arguments).join(' ')); return null; }; return 1;";

    // what the page is wider than, or a text is cut off at: each named by where it is
    static final String OVERFLOW = "const out = [], root = document.documentElement;"
            + " if (root.scrollWidth > root.clientWidth) out.push('page ' + root.scrollWidth + '>' + root.clientWidth);"
            + " for (const pane of ['#books', '#list', '#detail', '#contacts']) { const p = document.querySelector(pane);"
            + "   if (p && p.offsetWidth > 0 && p.scrollWidth > p.clientWidth + 1) out.push(pane + ' ' + p.scrollWidth + '>' + p.clientWidth); }"
            + " const detail = document.getElementById('detail').getBoundingClientRect();"
            + " for (const e of document.querySelectorAll('#detail *')) { const r = e.getBoundingClientRect();"
            + "   if (r.width == 0 || r.height == 0) continue;"
            + "   if (r.right > detail.right + 1 || r.left < detail.left - 1) out.push((e.className || e.tagName) + ' ' + Math.round(r.left) + '-' + Math.round(r.right));"
            + "   if (['H1', 'TEXTAREA'].includes(e.tagName) || e.matches('.sub, .field-text > *, .field-label') || e.matches('.field-text a')) {"
            + "     if (e.scrollWidth > e.clientWidth + 1 && getComputedStyle(e).textOverflow != 'ellipsis') out.push('cut ' + (e.className || e.tagName) + ' ' + e.scrollWidth + '>' + e.clientWidth); } }"
            + " return out.slice(0, 6).join(', ');";

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Server own = given == null ? Server.start(Paths.get("..", "server").toAbsolutePath().normalize()) : null;
        String url = own != null ? own.url() : given;
        Crypto crypto = Builder.initCrypto();
        String me = "abcard" + (System.currentTimeMillis() % 100000);
        try {
            NoAppsYetTest.signUp(url, me, crypto);
            UserContext api = NewsFeedViewTest.signInApi(url, me, crypto);
            String dir = ".apps/contacts/data/default";
            String book = me + "/" + dir;
            String dana = card("VERSION:3.0", "UID:dana-1", "FN:Dana Example", "N:Example;Dana;;;", "ORG:Acme", "TITLE:Engineer",
                    "TEL;TYPE=CELL:+44 20 7946 0002", "EMAIL;TYPE=WORK:dana@example.org", "URL:https://example.org/dana",
                    "CATEGORIES:Work", "X-ABLABEL:kept", "CATEGORIES:Friends,Book club");
            String eve = card("VERSION:3.0", "UID:eve-1", "FN:Eve Sample", "N:Sample;Eve;;;", "NICKNAME:Evie", "CATEGORIES:Work",
                    "TEL;TYPE=WORK:+1 555 0101", "item1.X-CUSTOM;X-A=b:kept as it is");
            String frank = card("VERSION:3.0", "UID:frank-1", "FN:Frank Plain", "N:Plain;Frank;;;", "NOTE:No phone or email");
            String word = "Wolfeschlegelsteinhausenbergerdorff";
            String lengthy = card("VERSION:3.0", "UID:long-1", "FN:" + word + word, "N:" + word + word + ";;;;",
                    "ORG:" + "Supercalifragilistic".repeat(5), "TITLE:" + "Chief ".repeat(20).trim(), "TEL;TYPE=CELL:+44 20 7946 0003",
                    "EMAIL;TYPE=HOME:" + "a".repeat(80) + "@example.org", "URL:https://example.org/" + "b".repeat(120),
                    "ADR;TYPE=HOME:;;" + "Long Street ".repeat(12).trim() + ";Town;;AB1 2CD;United Kingdom", "NOTE:" + "c".repeat(300));
            AddressBookTest.store(api, dir, "dana-1.vcf", dana);
            AddressBookTest.store(api, dir, "eve-1.vcf", eve);
            AddressBookTest.store(api, dir, "frank-1.vcf", frank);
            AddressBookTest.store(api, dir, "long-1.vcf", lengthy);
            // enough under other letters for a phone's list to scroll
            String letters = "BCGHJKLMNOQRTUVYZ";
            for (char c : letters.toCharArray())
                AddressBookTest.store(api, dir, c + "-1.vcf", card("VERSION:3.0", "UID:" + c + "-1", "FN:" + c + "ina " + c + "oss", "N:" + c + "oss;" + c + "ina;;;"));
            int total = 4 + letters.length();

            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-abcard-"), headless)) {
                d.setWindowRect(1280, 900);
                NewsFeedViewTest.signIn(d, url, me);
                Page.gotoView(d, "Address Book", "saveCard", "__addressBook");
                waitInFrame(d, "the stored contacts", "return document.querySelectorAll('#contacts li.card').length == arguments[0] ? true : null", total);

                // the labels the book's contacts have, each with how many; one picked lists only those
                String rail = "return [...document.querySelectorAll('#labelList .list-row')].map(r => r.querySelector('.name').textContent + ' ' + r.querySelector('.count').textContent).join('|')";
                Object labels = waitInFrame(d, "the labels", rail + " || null");
                if (! "Book club 1|Friends 1|Work 2".equals(labels))
                    throw new AssertionError("Each label should be listed once, with how many contacts have it: " + labels);
                Object bookName = inFrame(d, "return document.getElementById('bookTitle').textContent");
                inFrame(d, "[...document.querySelectorAll('#labelList .list-row')].find(r => r.textContent.startsWith('Work')).click(); return 1;");
                Object picked = waitInFrame(d, "the label's contacts", "const n = [...document.querySelectorAll('#contacts li.card .names > div:first-child')].map(x => x.textContent).join('|');"
                        + " return document.getElementById('bookTitle').textContent == 'Work' ? n + ' ' + document.getElementById('bookCount').textContent : null");
                if (! "Dana Example|Eve Sample 2".equals(picked))
                    throw new AssertionError("A label should list only its contacts, under its name: " + picked);
                inFrame(d, "document.querySelector('#bookList .list-row[aria-current=\"true\"]').click(); return 1;");
                waitInFrame(d, "the whole book again", "return document.querySelectorAll('#contacts li.card').length == arguments[0]"
                        + " && document.getElementById('bookTitle').textContent == arguments[1] ? true : null", total, bookName);
                System.out.println("  ok   the labels are listed with their counts (" + labels + "), and one picked lists its contacts (" + picked + ")");

                // a contact with no number or email address has Call and Email, unavailable, where they always are
                inFrame(d, "selectContact('frank-1.vcf'); return 1;");
                Object frankQuick = waitInFrame(d, "Frank's card", "const q = [...document.querySelectorAll('#detail .quick')];"
                        + " return q.length ? q.map(b => b.textContent.trim() + (b.disabled ? '-' : '+')).join(' ') : null");
                if (! "Call- Email- Copy+".equals(frankQuick))
                    throw new AssertionError("Call and Email should be there, unavailable, without a number or an address, and no Website: " + frankQuick);
                System.out.println("  ok   without a number or an address Call and Email are there, unavailable (" + frankQuick + ")");

                // Call, Email and Website are opened by Peergos, built from the value; the website once asked about
                d.script(RECORD);
                inFrame(d, "selectContact('dana-1.vcf'); return 1;");
                waitInFrame(d, "Dana's card", "return " + quick("Website") + " ? true : null");
                inFrame(d, quick("Call") + ".click(); " + quick("Call") + ".click(); return 1;");
                d.waitForScript("the number to be called", "window.__links.length > 0", 10_000);
                WebDriver.sleep(500);
                Browsers.Engine browser = Browsers.engine(engine);
                boolean webHandlers = browser != Browsers.Engine.WEBKIT && browser != Browsers.Engine.SAFARI;
                String tab = webHandlers ? " _blank " : "  ";
                Object called = d.script("return window.__links.join('|')");
                if (! ("tel:+442079460002" + tab).equals(called))
                    throw new AssertionError("Call should open the number once, as only what a dialler takes: '" + called + "'");
                WebDriver.sleep(2100);
                inFrame(d, "document.querySelectorAll('#detail a.value-link')[1].click(); return 1;");
                d.waitForScript("the address to be written to", "window.__links.length > 1", 10_000);
                Object mailed = d.script("return window.__links[1]");
                Object frameAt = inFrame(d, "return location.pathname + location.hash");
                if (! ("mailto:dana@example.org" + tab).equals(mailed) || String.valueOf(frameAt).contains("mailto"))
                    throw new AssertionError("The email address's link should be opened by Peergos, the app staying where it is: '" + mailed + "' " + frameAt);
                // what the frame sends is only ever a number, an address, or an http(s) website
                WebDriver.sleep(2100);
                inFrame(d, "openOutside('mailto', 'x@example.org?bcc=y@example.org'); return 1;");
                d.waitForScript("a third link", "window.__links.length > 2", 10_000);
                WebDriver.sleep(2100);
                inFrame(d, "openOutside('tel', 'no digits'); openOutside('web', 'javascript:alert(1)'); openOutside('web', 'https://u:p@example.org/'); return 1;");
                WebDriver.sleep(1500);
                Object odd = d.script("return window.__links[2] + ' | ' + window.__links.length + ' ' + !!document.getElementById('confirm-body-id')");
                if (! ("mailto:x@example.org%3Fbcc%3Dy@example.org" + tab + " | 3 false").equals(odd))
                    throw new AssertionError("An address should carry nothing after it, and no other kind of link should open or be asked about: " + odd);
                inFrame(d, quick("Website") + ".click(); return 1;");
                d.waitForScript("Peergos' question about the website", "!!document.getElementById('confirm-body-id')", 30_000);
                // while it asks, nothing else the frame sends is opened
                WebDriver.sleep(2100);
                inFrame(d, "openOutside('tel', '123'); return 1;");
                WebDriver.sleep(1000);
                Object said = d.script("const said = document.getElementById('confirm-body-id').textContent.trim();"
                        + " [...document.querySelectorAll('.pg-dialog__actions button')].find(b => b.textContent.trim() === 'Yes').click(); return said;");
                d.waitForScript("the website to be opened", "window.__opened.length > 0", 10_000);
                Object site = said + " " + d.script("return window.__opened.join('|') + ' ' + window.__links.length");
                if (! "https://example.org/dana https://example.org/dana _blank noopener,noreferrer 3".equals(site))
                    throw new AssertionError("The website should be named, then opened in a tab of its own, and nothing else opened while asking: " + site);
                System.out.println("  ok   Call, Email and Website are opened by Peergos (" + called.toString().trim() + ", " + mailed.toString().trim() + ", the website once asked)");

                // a number goes as a dialler takes it, made in the frame as Call makes it: an extension after a
                // pause, a (0) after the country code and a note after the number left out; Peergos escapes its #,
                // as it would otherwise end the address, and so does the frame's link
                WebDriver.sleep(2100);
                inFrame(d, "openOutside('tel', dialString('*31# 0123')); return 1;");
                d.waitForScript("the code to be dialled", "window.__links.length > 3", 10_000);
                WebDriver.sleep(2100);
                inFrame(d, "openOutside('tel', dialString('+1 555 0100 ext. 12')); return 1;");
                d.waitForScript("the extension to be dialled", "window.__links.length > 4", 10_000);
                WebDriver.sleep(2100);
                inFrame(d, "openOutside('tel', dialString('+44 (0)20 7946 0958 (office)')); return 1;");
                d.waitForScript("the number from abroad to be dialled", "window.__links.length > 5", 10_000);
                Object dialled = d.script("return window.__links.slice(3).join('|')") + " " + inFrame(d, "return [outsideLink('tel', '*31# 0123').getAttribute('href'),"
                        + " dialString('+1 555 0100 x12'), dialString('Fax 555 0123'), dialString('555-1234 or 555-9999'), dialString('555-1234 (ext 12)'),"
                        + " dialString('555 0100, ext 12'), dialString('+1-555-555-5555;ext=5555'), dialString('+49-(0)30-123456'),"
                        + " dialString('0171 / 1234567'), dialString('1-800-FLOWERS'), dialString('555-0100H'), dialString('555 0100 p 12'), dialString('555.1234.EXT12'),"
                        + " dialString('\u0660\u0661\u0662\ud835\udfd8')].join(' ')");
                if (! ("tel:*31%230123" + tab + "|tel:+15550100,12" + tab + "|tel:+442079460958" + tab
                        + " tel:*31%230123 +15550100,12 5550123 5551234 5551234,12 5550100,12 +15555555555,5555 +4930123456"
                        + " 01711234567 18003569377 5550100 5550100,12 5551234,12 0120").equals(dialled))
                    throw new AssertionError("A # should be escaped, an extension or a p follow a pause, a (0) or a note be left out, a vanity number's letters and other scripts' digits be dialled: '" + dialled + "'");
                System.out.println("  ok   a number's # is escaped, an extension or a p follows a pause, a (0) after the country code or a note after the number is left out, and a vanity number's letters and other scripts' digits are dialled");

                // the card and the book exported as stored, under their names
                inFrame(d, AddressBookTest.CONTACT_MENU + AddressBookTest.item("Export as .vcf") + " return 1;");
                d.waitForScript("the card to be saved", "window.__saved.length > 0", 10_000);
                Object file = d.script("return window.__links[window.__links.length - 1].split(' ').pop()");
                // compared in the page: the drivers return a line break escaped
                Object exported = d.script("return window.__saved[0] === arguments[0] ? 'as stored' : window.__saved[0]", dana);
                if (! "Dana_Example.vcf".equals(file) || ! "as stored".equals(exported))
                    throw new AssertionError("The contact should be saved as it is stored, by its name: " + file + " " + exported);
                inFrame(d, AddressBookTest.BOOK_MENU + AddressBookTest.item("Export as .vcf") + " return 1;");
                d.waitForScript("the book to be saved", "window.__saved.length > 1", 10_000);
                Object bookFile = d.script("return window.__links[window.__links.length - 1].split(' ').pop()");
                List<String> each = AddressBookTest.stored(api, book);
                Object whole = d.script("const all = window.__saved[1];"
                        + " return arguments[0].every(c => all.includes(c)) && all.split('BEGIN:VCARD').length - 1 == arguments[0].length ? arguments[0].length : all.length", each);
                if (! (bookName + ".vcf").equals(bookFile) || ! (whole instanceof Number) || ((Number) whole).intValue() != total)
                    throw new AssertionError("The book should be saved as every contact in it, each as stored, by its name: " + bookFile + " " + each.size() + " " + whole);
                System.out.println("  ok   a contact and the whole book export as stored (" + file + ", " + bookFile + " of " + total + ")");

                // copied: the whole contact as text, or one value
                inFrame(d, "document.execCommand = function() { window.__copied = document.querySelector('textarea.offscreen').value; return true; }; return 1;");
                inFrame(d, quick("Copy") + ".click(); return 1;");
                Object copied = waitInFrame(d, "the contact copied", "return window.__copied && document.getElementById('status').textContent == 'Contact copied'"
                        + " ? window.__copied.split(String.fromCharCode(10)).join('|') : null");
                if (! "Dana Example|Engineer, Acme|Mobile: +44 20 7946 0002|Work email: dana@example.org|Website: https://example.org/dana".equals(copied))
                    throw new AssertionError("The contact should be copied as its name, then each detail named: " + copied);
                inFrame(d, "window.__copied = null; document.querySelector('#detail .field-row .copy').click(); return 1;");
                Object one = waitInFrame(d, "the number copied", "return window.__copied && document.getElementById('status').textContent == 'Copied' ? window.__copied : null");
                if (! "+44 20 7946 0002".equals(one))
                    throw new AssertionError("A value's copy button should copy that value: " + one);
                System.out.println("  ok   Copy copies the contact as text, and a value's button that value");

                // the menu by keyboard: the arrows go through it, and Escape closes it, back on its button
                if (AddressBookTest.canTypeInFrame(engine)) {
                    d.script("document.querySelector(arguments[0]).focus(); return 1;", AddressBookTest.FRAME);
                    d.switchToFrame(AddressBookTest.FRAME);
                    List<String> seen = new ArrayList<>();
                    try {
                        d.click(d.find(".detail-bar [aria-label=\"Export, move or delete\"]"));
                        String focused = "const a = document.activeElement; return a.classList.contains('menu-item') ? a.textContent.trim() : a.getAttribute('aria-label') + ' ' + a.getAttribute('aria-expanded') + ' ' + !!document.querySelector('.menu')";
                        seen.add(String.valueOf(d.script(focused)));
                        for (String key : List.of(DriveMenuKeyboardTest.DOWN, DriveMenuKeyboardTest.END, DriveMenuKeyboardTest.DOWN, DriveMenuKeyboardTest.UP, DriveMenuKeyboardTest.ESCAPE)) {
                            d.sendKeys(d.find(":focus"), key);
                            seen.add(String.valueOf(d.script(focused)));
                        }
                    } finally {
                        d.switchToTop();
                    }
                    String expected = "Export as .vcf|Copy contact as text|Delete contact|Export as .vcf|Delete contact|Export, move or delete false false";
                    if (! expected.equals(String.join("|", seen)))
                        throw new AssertionError("The menu should be gone through by its arrows, and Escape go back to its button: " + String.join("|", seen));
                    System.out.println("  ok   the menu is gone through by its arrows, and Escape closes it on its button");
                }

                // a label taken off goes from its line, and a new one joins the first: every other line stays
                inFrame(d, "[...document.querySelectorAll('#detail button')].find(b => b.textContent.trim() === 'Edit').click(); return 1;");
                Object chips = waitInFrame(d, "the labels in the form", "const c = [...document.querySelectorAll('#detail .chips .chip')].map(x => x.textContent).join('|'); return c || null");
                if (! "Work|Friends|Book club".equals(chips))
                    throw new AssertionError("The form should show each label once, from every line: " + chips);
                Object unsavedBefore = inFrame(d, "return document.querySelector('#detail .unsaved').hidden");
                inFrame(d, "document.querySelector('#detail [aria-label=\"Remove label Friends\"]').click();"
                        + " const i = document.querySelector('#detail .chip-input'); i.value = 'Family';"
                        + " i.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', bubbles: true})); return 1;");
                Object unsavedAfter = inFrame(d, "return document.querySelector('#detail .unsaved').hidden");
                if (! Boolean.TRUE.equals(unsavedBefore) || ! Boolean.FALSE.equals(unsavedAfter))
                    throw new AssertionError("Unsaved changes should show once there are some: " + unsavedBefore + " " + unsavedAfter);
                inFrame(d, "document.querySelector('#detail button[type=submit]').click(); return 1;");
                String danaSaved = waitForCard(api, book, "dana-1", "Family");
                Set<String> danaWanted = new TreeSet<>(lines(dana));
                danaWanted.remove("CATEGORIES:Work");
                danaWanted.remove("CATEGORIES:Friends,Book club");
                danaWanted.addAll(List.of("CATEGORIES:Work,Family", "CATEGORIES:Book club"));
                if (! lines(danaSaved).equals(danaWanted))
                    throw new AssertionError("Only the label lines should change: " + lines(danaSaved) + " not " + danaWanted);
                Object relabelled = waitInFrame(d, "the labels again", "const l = (() => { " + rail + " })(); return l.includes('Family') ? l : null");
                if (! "Book club 1|Family 1|Work 2".equals(relabelled))
                    throw new AssertionError("The labels listed should follow the change: " + relabelled);
                System.out.println("  ok   a label taken off and one added change only the label lines (" + firstLine(danaSaved, "CATEGORIES:") + ")");

                // saved with nothing changed, a card keeps every line, those the form doesn't show included
                inFrame(d, "selectContact('eve-1.vcf'); return 1;");
                waitInFrame(d, "Eve's card", "const h = document.querySelector('#detail h1'); return h && h.textContent == 'Eve Sample' ? true : null");
                inFrame(d, "[...document.querySelectorAll('#detail button')].find(b => b.textContent.trim() === 'Edit').click(); return 1;");
                waitInFrame(d, "Eve's form", "return document.querySelector('#detail [name=given]') ? true : null");
                Object toggled = inFrame(d, "const u = document.querySelector('#detail .unsaved'), t = document.querySelector('#detail [name=title]');"
                        + " t.value = 'Boss'; t.dispatchEvent(new Event('input')); const shown = ! u.hidden;"
                        + " t.value = ''; t.dispatchEvent(new Event('input')); return shown + ' ' + ! u.hidden");
                if (! "true false".equals(toggled))
                    throw new AssertionError("Unsaved changes should show while there are some, and go when they are undone: " + toggled);
                inFrame(d, "document.querySelector('#detail button[type=submit]').click(); return 1;");
                String eveSaved = waitForCard(api, book, "eve-1", "REV:");
                if (! lines(eveSaved).equals(lines(eve)))
                    throw new AssertionError("A save with nothing changed should keep every line: " + lines(eveSaved) + " not " + lines(eve));
                System.out.println("  ok   a save with nothing changed keeps every line (" + lines(eve).size() + ")");

                // a prefix and suffix, and nicknames, added as fields of their own
                inFrame(d, "selectContact('frank-1.vcf'); return 1;");
                waitInFrame(d, "Frank's card again", "const h = document.querySelector('#detail h1'); return h && h.textContent == 'Frank Plain' ? true : null");
                inFrame(d, "[...document.querySelectorAll('#detail button')].find(b => b.textContent.trim() === 'Edit').click(); return 1;");
                waitInFrame(d, "Frank's form", "return document.querySelector('#detail .add-field') ? true : null");
                Object offered = inFrame(d, "document.querySelector('#detail .add-field').click();"
                        + " return [...document.querySelectorAll('.menu-item')].map(b => b.textContent.trim()).join('|')");
                if (! "Nickname|Name prefix and suffix|Birthday|Website|Labels".equals(offered))
                    throw new AssertionError("Add field should offer what the contact hasn't got yet: " + offered);
                inFrame(d, AddressBookTest.item("Name prefix and suffix")
                        + " for (const [k, v] of [['prefix', 'Dr.'], ['suffix', 'Jr.']]) { const f = document.querySelector('#detail [name=' + k + ']'); f.value = v; f.dispatchEvent(new Event('input')); }"
                        + " document.querySelector('#detail .add-field').click();" + AddressBookTest.item("Nickname")
                        + " const n = document.querySelector('#detail [name=nick]'); n.value = 'Frankie, Big F'; n.dispatchEvent(new Event('input'));"
                        + " document.querySelector('#detail button[type=submit]').click(); return 1;");
                String frankSaved = waitForCard(api, book, "frank-1", "NICKNAME");
                Set<String> frankWanted = new TreeSet<>(List.of("VERSION:3.0", "UID:frank-1", "N:Plain;Frank;;Dr.;Jr.", "FN:Dr. Frank Plain Jr.",
                        "NOTE:No phone or email", "NICKNAME:Frankie,Big F"));
                if (! lines(frankSaved).equals(frankWanted))
                    throw new AssertionError("A prefix, suffix and nicknames should be saved in the name and a list: " + lines(frankSaved) + " not " + frankWanted);
                Object frankShown = waitInFrame(d, "Frank's card saved", "const h = document.querySelector('#detail h1');"
                        + " const nick = [...document.querySelectorAll('#detail .field-row')].find(r => r.querySelector('.field-label').textContent == 'Nickname');"
                        + " return h && nick ? h.textContent + ' / ' + nick.querySelector('.field-text > div').textContent : null");
                if (! "Dr. Frank Plain Jr. / Frankie, Big F".equals(frankShown))
                    throw new AssertionError("The card should show the whole name and the nicknames: " + frankShown);
                System.out.println("  ok   a prefix, suffix and nicknames added as fields are saved (" + firstLine(frankSaved, "N:") + ", " + firstLine(frankSaved, "NICKNAME:") + ")");

                // long words and addresses wrap: nothing is wider than the window, nor cut off, at any width
                List<String> widths = new ArrayList<>();
                for (int width : new int[] {1280, 1024, 390}) {
                    d.setWindowRect(width, 900);
                    Object inner = d.waitUntil("the window at " + width, () -> {
                        Object w = d.scriptQuiet("return innerWidth");
                        return w instanceof Number && Math.abs(((Number) w).intValue() - width) < 120 || width < 500 && w instanceof Number && ((Number) w).intValue() < 520 ? w : null;
                    }, 10_000);
                    inFrame(d, "selectContact('long-1.vcf'); return 1;");
                    waitInFrame(d, "the long card", "const h = document.querySelector('#detail h1'); return h && h.textContent.startsWith(arguments[0]) ? true : null", word);
                    WebDriver.sleep(300);
                    Object over = inFrame(d, OVERFLOW);
                    if (! "".equals(over))
                        throw new AssertionError("The long card at " + inner + "px should fit: " + over);
                    inFrame(d, "[...document.querySelectorAll('#detail button')].find(b => b.textContent.trim() === 'Edit').click(); return 1;");
                    waitInFrame(d, "the long form", "return document.querySelector('#detail [name=given]') ? true : null");
                    WebDriver.sleep(300);
                    Object overForm = inFrame(d, OVERFLOW);
                    if (! "".equals(overForm))
                        throw new AssertionError("The long form at " + inner + "px should fit: " + overForm);
                    inFrame(d, "document.querySelector('#detail .cancel').click(); return 1;");
                    widths.add(String.valueOf(inner));
                }
                System.out.println("  ok   a card of long words fits, and nothing is cut off, at " + String.join(", ", widths) + "px");

                // on a phone, the letters down the list's edge take it to theirs
                inFrame(d, "closeDetail(); return 1;");
                Object index = waitInFrame(d, "the letters", "const i = document.getElementById('azIndex');"
                        + " return i.offsetHeight > 0 ? [...i.children].map(s => s.textContent).join('') : null");
                if (! "BCEGHJKLMNOPQRSTUVWYZ".equals(index))
                    throw new AssertionError("The letters should be those the list has: " + index);
                d.switchToFrame(AddressBookTest.FRAME);
                try {
                    d.click(d.find("#azIndex span:nth-child(" + (index.toString().indexOf('M') + 1) + ")"));
                } finally {
                    d.switchToTop();
                }
                waitInFrame(d, "the list to move", "return document.getElementById('contacts').scrollTop > 0 ? true : null");
                WebDriver.sleep(300);
                Object at = inFrame(d, "const list = document.getElementById('contacts');"
                        + " const heading = [...list.querySelectorAll('li.letter')].find(l => l.textContent == 'M');"
                        + " const first = heading.nextElementSibling, top = list.getBoundingClientRect().top;"
                        + " const under = first.getBoundingClientRect().top - top - heading.offsetHeight;"
                        + " const shown = document.elementFromPoint(list.getBoundingClientRect().left + 20, top + 2);"
                        + " return first.querySelector('.names div').textContent + ' under ' + shown.textContent + (Math.abs(under) <= 2 ? '' : ', ' + under + 'px off')");
                if (! "Mina Moss under M".equals(at))
                    throw new AssertionError("A letter should bring its first contact to the top, under it: " + at);
                // and are left out where they don't all fit, as above the keyboard
                d.setWindowRect(390, 450);
                waitInFrame(d, "the letters left out", "return document.getElementById('azIndex').hidden ? true : null");
                inFrame(d, "selectContact('long-1.vcf'); return 1;");
                waitInFrame(d, "a contact", "return document.getElementById('app').classList.contains('show-detail') ? true : null");
                Object afterBack = inFrame(d, "closeDetail(); return document.getElementById('azIndex').hidden");
                if (! Boolean.TRUE.equals(afterBack))
                    throw new AssertionError("The letters should stay left out on going back from a contact: " + afterBack);
                d.setWindowRect(390, 900);
                waitInFrame(d, "the letters back", "return document.getElementById('azIndex').offsetHeight > 0 ? true : null");
                System.out.println("  ok   on a phone the letters are those the list has (" + index + "), one takes the list to its contacts, and they are left out where they don't fit");

                // sorted as phones' own contacts are: by last name, or by first name as picked in the
                // book's menu; a file of several by its first contact, an accented letter under its
                // plain one, and a name that doesn't start with a letter last, under #
                AddressBookSafetyTest.elsewhere(d, "window.__addressBook.writeContactCard('default', 'sort-1.vcf', 'BEGIN:VCARD\\r\\nVERSION:3.0\\r\\nUID:sort-1\\r\\nFN:Bob \\u00C9gal\\r\\nN:\\u00C9gal;Bob;;;\\r\\nEND:VCARD\\r\\n').then(() => window.__addressBook.writeContactCard('default', 'sort-2.vcf', 'BEGIN:VCARD\\r\\nVERSION:3.0\\r\\nUID:sort-2\\r\\nFN:Cy Earl\\r\\nN:Earl;Cy;;;\\r\\nEND:VCARD\\r\\n')).then(() => window.__addressBook.writeContactCard('default', 'sort-3.vcf', 'BEGIN:VCARD\\r\\nVERSION:3.0\\r\\nUID:sort-3\\r\\nFN:42 Club\\r\\nORG:42 Club\\r\\nEND:VCARD\\r\\n')).then(() => window.__addressBook.writeContactCard('default', 'sort-4.vcf', 'BEGIN:VCARD\\r\\nVERSION:3.0\\r\\nUID:sort-4\\r\\nFN:Al Zane\\r\\nN:Zane;Al;;;\\r\\nEND:VCARD\\r\\nBEGIN:VCARD\\r\\nVERSION:3.0\\r\\nUID:sort-5\\r\\nFN:Kai Berg\\r\\nN:Berg;Kai;;;\\r\\nEND:VCARD\\r\\n'))");
                inFrame(d, "openBook('default'); return 1;");
                waitInFrame(d, "the added contacts", "return document.querySelectorAll('#contacts li.card').length == arguments[0] ? true : null", total + 4);
                String grouped = "const g = l => { const h = [...document.querySelectorAll('#contacts li.letter')].find(x => x.textContent == l), out = [];"
                        + " for (let n = h && h.nextElementSibling; n && n.classList.contains('card'); n = n.nextElementSibling) out.push(n.querySelector('.names div').textContent);"
                        + " return out.join(','); };"
                        + " const got = [...document.getElementById('azIndex').children].map(s => s.textContent).join('') + ' ' + arguments[0].map(g).join(' ');"
                        + " return got == arguments[1] ? 'same' : got";
                Object byLast = inFrame(d, grouped, List.of("E", "Z", "#"), "BCEGHJKLMNOPQRSTUVWYZ# Cy Earl,Bob \u00C9gal,Dana Example Al Zane and 1 more,Zina Zoss 42 Club");
                if (! "same".equals(byLast))
                    throw new AssertionError("By last name, with # last and an accented letter under its plain one: " + byLast);
                Object choice = inFrame(d, "document.getElementById('bookMenuButton').click();"
                        + " const g = document.querySelector('.menu [role=group][aria-label=\"Sort by\"]');"
                        + " return g ? [...g.querySelectorAll('[role=menuitemradio]')].map(b => b.textContent.trim() + ' ' + b.getAttribute('aria-checked')).join('|') : null");
                if (! "First name false|Last name true".equals(choice))
                    throw new AssertionError("The book's menu should offer the sort as a choice, last name picked: " + choice);
                inFrame(d, AddressBookTest.item("First name") + " return 1;");
                Object byFirst = inFrame(d, grouped, List.of("A", "B", "C", "#"), "ABCDEFGHJKLMNOQRTUVWYZ# Al Zane and 1 more Bina Boss,Bob \u00C9gal Cina Coss,Cy Earl 42 Club");
                Object kept = inFrame(d, "return localStorage.getItem('addressbook.sort')");
                if (! "same".equals(byFirst) || ! "first".equals(kept))
                    throw new AssertionError("By first name, and remembered: " + byFirst + ", " + kept);
                System.out.println("  ok   sorted by last name or, as picked, by first, with # last and an accented letter under its plain one");

                // searched as phones' own contacts are: any field a person reads, a letter with or without
                // its accent, a number with or without its spaces
                String search = "const s = document.getElementById('search'); s.value = arguments[0]; s.dispatchEvent(new Event('input'));"
                        + " return [...document.querySelectorAll('#contacts li.card .names > div:first-child')].map(n => n.textContent).join(',')";
                List<String> found = new ArrayList<>();
                for (String query : List.of("egal", "egal, bob", "2079460002", "+44 (20) 7946-0002", "engineer", "book club", "no phone"))
                    found.add(query + "=" + inFrame(d, search, query));
                inFrame(d, search, "");
                if (! String.join("|", found).equals("egal=Bob \u00C9gal|egal, bob=Bob \u00C9gal|2079460002=Dana Example|+44 (20) 7946-0002=Dana Example|engineer=Dana Example|book club=Dana Example|no phone=Dr. Frank Plain Jr."))
                    throw new AssertionError("Search should look in every field, accents and a number's spacing aside: " + found);
                System.out.println("  ok   search looks in every field, with or without accents, and a number however it is spaced");

                // a contact made while a label is picked has it, so it is listed there
                inFrame(d, "pickLabel('Work'); newContact(); return 1;");
                waitInFrame(d, "the new contact's form", "return document.querySelector('#detail [name=given]') ? true : null");
                Object newLabels = inFrame(d, "return [...document.querySelectorAll('#detail .chips .chip')].map(c => c.textContent.trim()).join(',')");
                // an Enter or a comma that ends composing a character, in Japanese say, saves nothing and adds no label;
                // Safari sends that Enter with isComposing false and keyCode 229
                Object composed = inFrame(d, "const key = (k, composing) => { const e = new KeyboardEvent('keydown', {key: k, isComposing: composing, bubbles: true, cancelable: true});"
                        + " if (! composing) Object.defineProperty(e, 'keyCode', {get: () => 229}); return e; };"
                        + " const n = document.querySelector('#detail [name=given]'), l = document.querySelector('#detail .chip-input'); l.value = 'Fam';"
                        + " const events = [[n, key('Enter', true)], [n, key('Enter', false)], [l, key('Enter', false)], [l, key(',', true)]];"
                        + " events.forEach(([t, e]) => t.dispatchEvent(e)); l.value = '';"
                        + " return events.map(([t, e]) => e.defaultPrevented).join(',') + ' ' + document.querySelectorAll('#detail .chips .chip').length");
                inFrame(d, "[...document.querySelectorAll('#detail button')].find(b => b.textContent.trim() === 'Cancel').click(); pickLabel(null); return 1;");
                if (! "Work".equals(newLabels) || ! "false,false,false,false 1".equals(composed))
                    throw new AssertionError("A new contact should have the label picked, and a key that ends composing a character should do nothing: " + newLabels + " / " + composed);
                System.out.println("  ok   a new contact made under a label has it, and a key that ends composing a character saves nothing");

                // names last name first, as Google's contacts offer, where a name has both; the order stays the sort's
                String listed = "return [...document.querySelectorAll('#contacts li.card .names > div:first-child')].map(x => x.textContent)"
                        + ".filter(t => /Dana|Club|Zane/.test(t)).join('|') + ' ' + localStorage.getItem('addressbook.names')";
                inFrame(d, "document.getElementById('bookMenuButton').click();" + AddressBookTest.item("Last name first") + " return 1;");
                Object lastFirst = inFrame(d, listed);
                inFrame(d, "document.getElementById('bookMenuButton').click();" + AddressBookTest.item("First name first") + " return 1;");
                Object firstFirst = inFrame(d, listed);
                if (! "Al Zane and 1 more|Example, Dana|42 Club last".equals(lastFirst) || ! "Al Zane and 1 more|Dana Example|42 Club first".equals(firstFirst))
                    throw new AssertionError("Last name first where a name has both, and back: " + lastFirst + " / " + firstFirst);
                System.out.println("  ok   names are listed last name first, as picked, where a name has both");

                // a delete can be undone from the message that says so, and puts the file back as it was stored
                // the cards written in the page reach this test's own reader a few seconds later
                AddressBookTest.waitFor("the added cards to be read here", () -> AddressBookTest.stored(api, book).stream().filter(x -> x.contains("UID:sort-")).count() == 4);
                String cyBefore = AddressBookTest.stored(api, book).stream().filter(x -> x.contains("UID:sort-2")).findFirst().orElseThrow();
                inFrame(d, "selectContact('sort-2.vcf'); return 1;");
                waitInFrame(d, "Cy's card", "const h = document.querySelector('#detail h1'); return h && h.textContent === 'Cy Earl' ? true : null");
                inFrame(d, AddressBookTest.DELETE_CONTACT + " return 1;");
                AddressBookSafetyTest.answer(d, "Delete Cy Earl?", "Yes");
                Object undoSaid = waitInFrame(d, "the Undo", "const s = document.getElementById('status'); return s.style.display != 'none' && s.querySelector('button') ? s.textContent : null");
                Object gone = inFrame(d, "return ! [...document.querySelectorAll('#contacts li.card')].some(r => r.textContent.includes('Cy Earl'))");
                inFrame(d, "document.querySelector('#status button').click(); return 1;");
                waitInFrame(d, "Cy's card again", "const h = document.querySelector('#detail h1'); return h && h.textContent === 'Cy Earl' ? true : null");
                AddressBookTest.waitFor("Cy's card stored again", () -> AddressBookTest.stored(api, book).contains(cyBefore));
                if (! "Deleted Cy EarlUndo".equals(undoSaid) || ! Boolean.TRUE.equals(gone))
                    throw new AssertionError("The delete should say so, with Undo: " + undoSaid + " " + gone);
                // and once another contact has been opened, Undo puts the file back without taking that one's place
                inFrame(d, AddressBookTest.DELETE_CONTACT + " return 1;");
                AddressBookSafetyTest.answer(d, "Delete Cy Earl?", "Yes");
                waitInFrame(d, "the Undo", "const s = document.getElementById('status'); return s.style.display != 'none' && s.querySelector('button') ? true : null");
                inFrame(d, "selectContact('sort-1.vcf'); document.querySelector('#status button').click(); return 1;");
                AddressBookTest.waitFor("Cy's card stored again", () -> AddressBookTest.stored(api, book).contains(cyBefore));
                waitInFrame(d, "Cy listed again", "return [...document.querySelectorAll('#contacts li.card')].some(r => r.textContent.includes('Cy Earl')) ? true : null");
                Object stillOpen = inFrame(d, "return document.querySelector('#detail h1').textContent");
                if (! "Bob \u00C9gal".equals(stillOpen))
                    throw new AssertionError("Undo should leave the contact opened since on screen: " + stillOpen);
                System.out.println("  ok   a delete is undone from its message, the file back as it was stored, and what was opened since stays open");

                // a photo picked is stored in the card as a JPEG, the square in its middle at 512 pixels; the card's other
                // lines stay as they were, and taking the photo off leaves the card as it was before
                String bobBefore = AddressBookTest.stored(api, book).stream().filter(x -> x.contains("UID:sort-1")).findFirst().orElseThrow();
                String editBob = "selectContact('sort-1.vcf'); [...document.querySelectorAll('#detail button')].find(b => b.textContent.trim() === 'Edit').click(); return 1;";
                inFrame(d, editBob);
                waitInFrame(d, "Bob's form", "return document.querySelector('#detail .photo-field') ? true : null");
                Object photoButtons = inFrame(d, "return [...document.querySelectorAll('#detail .photo-field button')].map(b => b.textContent.trim()).join('|')");
                // a picture, picked, and saved straight away where asked
                String pick = "const t = new DataTransfer(); t.items.add(new File([Uint8Array.from(atob(arguments[0]), x => x.charCodeAt(0))], 'photo.png', {type: 'image/png'}));"
                        + " const i = document.querySelector('#detail input[type=file]'); i.files = t.files; i.dispatchEvent(new Event('change'));"
                        + " if (arguments[1]) document.querySelector('#detail button[type=submit]').click(); return 1;";
                // how far the picture got, for when it never shows, as in Safari on macOS
                inFrame(d, "const steps = window.__photo = [], read = contactPicture;"
                        + " addEventListener('error', e => steps.push('error ' + e.message));"
                        + " addEventListener('change', e => steps.push('change files=' + (e.target.files || []).length), true);"
                        + " contactPicture = f => { steps.push('picked ' + f.type + ' ' + f.size); const p = read(f);"
                        + " p.then(u => steps.push('read ' + u.slice(0, 22)), e => steps.push('failed ' + e)); return p; }; return 1;");
                inFrame(d, pick, picture(0xc0392b), false);
                try {
                    waitInFrame(d, "the picture in the form", "const i = document.querySelector('#detail .photo-field img'); return i && i.src.startsWith('data:image/jpeg') ? true : null");
                } catch (IllegalStateException e) {
                    throw new IllegalStateException(e.getMessage() + ", which got as far as: " + inFrame(d, "return window.__photo.join(', ')"), e);
                }
                Object unsavedPhoto = inFrame(d, "return ! document.querySelector('#detail .unsaved').hidden && [...document.querySelectorAll('#detail .photo-field button')].map(b => b.textContent.trim()).join('|')");
                // another, saved before it is read: the save waits for it
                inFrame(d, pick, picture(0x2350c0), true);
                String withPhoto = waitForCard(api, book, "sort-1", "PHOTO;ENCODING=b;TYPE=JPEG:");
                Object pictured = waitInFrame(d, "the photo on the card", "const i = document.querySelector('#detail .detail-head img.avatar'); if (! (i && i.complete && i.naturalWidth)) return null;"
                        + " const c = document.createElement('canvas'); c.width = c.height = 1; const g = c.getContext('2d', {willReadFrequently: true}); g.drawImage(i, 256, 256, 1, 1, 0, 0, 1, 1);"
                        + " const p = g.getImageData(0, 0, 1, 1).data; return i.naturalWidth + 'x' + i.naturalHeight + (p[2] > p[0] ? ' blue' : ' red')");
                Set<String> otherLines = lines(withPhoto);
                otherLines.removeIf(l -> l.startsWith(" ") || l.startsWith("PHOTO"));
                if (! "Add photo".equals(photoButtons) || ! "Change photo|Remove photo".equals(unsavedPhoto) || ! "512x512 blue".equals(pictured) || ! otherLines.equals(lines(bobBefore)))
                    throw new AssertionError("A photo should be offered, picked, and stored at 512 pixels with the other lines kept: "
                            + photoButtons + " / " + unsavedPhoto + " / " + pictured + " / " + otherLines + " vs " + lines(bobBefore));
                // a browser that gives an empty picture, as Safari can: the save says so and keeps the photo there was
                String photo = "const i = document.querySelector('#detail .detail-head img.avatar'); return i ? i.src : null";
                Object photoBefore = waitInFrame(d, "the photo on the card", photo);
                inFrame(d, editBob);
                waitInFrame(d, "Bob's form", "return document.querySelector('#detail .photo-field img') ? true : null");
                inFrame(d, "window.__toDataURL = HTMLCanvasElement.prototype.toDataURL; HTMLCanvasElement.prototype.toDataURL = () => 'data:,';"
                        + " document.getElementById('status').textContent = ''; " + pick, picture(0xc0392b), true);
                Object savedEmpty = waitInFrame(d, "the save to be done", "const s = document.getElementById('status').textContent; return s.startsWith('Saved') ? s : null");
                inFrame(d, "HTMLCanvasElement.prototype.toDataURL = window.__toDataURL; return 1;");
                Object photoAfter = waitInFrame(d, "the card after the save", photo);
                if (! "Saved, without the new picture: it couldn't be read".equals(savedEmpty) || ! photoBefore.equals(photoAfter))
                    throw new AssertionError("An empty picture should leave the photo as it was: " + savedEmpty + " / " + photoAfter);
                inFrame(d, editBob);
                waitInFrame(d, "Bob's form", "return document.querySelector('#detail .photo-field img') ? true : null");
                inFrame(d, "[...document.querySelectorAll('#detail .photo-field button')].find(b => b.textContent.trim() === 'Remove photo').click();"
                        + " document.querySelector('#detail button[type=submit]').click(); return 1;");
                AddressBookTest.waitFor("the photo taken off", () -> AddressBookTest.stored(api, book).stream()
                        .anyMatch(x -> x.contains("UID:sort-1") && ! x.contains("PHOTO") && lines(x).equals(lines(bobBefore))));
                System.out.println("  ok   a photo is picked, stored as a 512-pixel JPEG with the card's other lines kept, waited for by a save, and taken off again");
            }
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** A PNG in one colour, in base64. Made here, as canvas.toBlob gave null in Safari on macOS. */
    static String picture(int colour) throws Exception {
        BufferedImage image = new BufferedImage(900, 600, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 600; y++)
            for (int x = 0; x < 900; x++)
                image.setRGB(x, y, colour);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return Base64.getEncoder().encodeToString(png.toByteArray());
    }

    static String firstLine(String card, String prefix) {
        return AddressBookTest.firstLine(card, prefix);
    }
}
