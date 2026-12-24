import java.nio.file.*;
import java.util.*;

/** Deleting from Drive into the trash, and everything the trash then does.
 *
 *  A file and a folder go to the trash from Drive and leave their folder, and the toast's Undo puts
 *  one straight back; the trash lists them with where they were, dated as Drive dates files, and a
 *  long name doesn't push the buttons out of a laptop's or a phone's window, nor does the trash's
 *  size widen a phone's menu. A record that can't be read once is left as it is. Restore puts a
 *  file back byte for byte, even when its record wasn't read for the list, under a new name when
 *  its own is taken now, and makes its folder again when that has gone. Delete permanently and
 *  Empty trash remove items and their records for good. A shorter time asks before it deletes what
 *  is older than it, even when a record wasn't read; the setting is kept, a record left a day
 *  without its item, or damaged, is deleted when the trash is next read, and a setting that can't
 *  be read deletes nothing. A file's secret link stops working when the file goes to the trash.
 *
 *  Usage: java -cp ../server/Peergos.jar TrashTest.java [engine] [url]
 */
public class TrashTest {
    static final String RUN = Long.toString(System.currentTimeMillis() % 1_000_000);
    static final String FOLDER = "trash-" + RUN, GONE = "gone-" + RUN, SUB = "sub-" + RUN;
    static final String A = "a-" + RUN + ".bin", B = "b-" + RUN + ".bin", C = "c-" + RUN + ".bin",
            D = "d-" + RUN + ".bin", E = "e-" + RUN + ".bin";
    static final int SIZE = 70_000;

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
        Fixtures.Account me = Fixtures.account(url);
        List<String> commands = new ArrayList<>(List.of("mkdir " + FOLDER, "mkdir " + GONE, "cd " + FOLDER, "mkdir " + SUB));
        for (String name : List.of(A, B, D, E))
            commands.add("put " + Fixtures.patternFile(name, SIZE).toAbsolutePath());
        commands.addAll(List.of("cd " + SUB, "put " + Fixtures.patternFile(C, SIZE).toAbsolutePath(),
                "cd /" + me.name() + "/" + GONE, "put " + Fixtures.patternFile(A, SIZE).toAbsolutePath()));
        Fixtures.commands(jar, url, me.name(), me.password(), commands.toArray(new String[0]));
        String folder = "/" + me.name() + "/" + FOLDER;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-trash-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            Page.openPath(d, folder, FOLDER);
            Page.waitForInDrive(d, E, 120_000);

            // --- into the trash from Drive's menus ------------------------------------------------
            d.script("const vm = window.__drive; vm.picking = true; vm.selectedFiles = arguments[0].split('\\n')"
                    + ".map(n => vm.sortedFiles.find(f => f.getFileProperties().name === n)); return 1;", A + "\n" + SUB);
            d.waitForScript("the selection bar", "document.querySelector('.drive-selected .app-dropdown .app-button')", 30_000);
            d.click(d.find(".drive-selected .app-dropdown .app-button"));
            d.waitForScript("the selection's menu", "document.querySelector('#trash-files')", 30_000);
            d.click(d.find("#trash-files"));
            awaitGone(d, folder, A, SUB);
            awaitSpinnerDown(d);
            d.waitForScript("the toast", "[...document.querySelectorAll('[role=alert]')]"
                    + ".some(t => t.textContent.includes('2 items moved to the trash'))", 30_000);
            List<String> inTrash = namesIn(d, "/" + me.name() + "/.trash");
            if (inTrash.size() != 4 || inTrash.stream().filter(n -> n.matches("[0-9a-f]{32}\\.json")).count() != 2)
                throw new AssertionError("The trash should hold two items and their records: " + inTrash);
            System.out.println("  ok   a file and a folder went to the trash, each with its record");

            // the one-item menu, for a file linked from outside: the link stops working
            d.script("window.__link = null; const ctx = window.__drive.context;"
                    + "ctx.createSecretLink(arguments[0], false, java.util.Optional.empty(), '', '', false)"
                    + ".thenApply(p => { window.__link = p.toLinkString(ctx.signer.publicKeyHash); })"
                    + ".exceptionally(t => { window.__link = 'error: ' + t; });", folder + "/" + D);
            d.waitForScript("a link to " + D, "window.__link !== null", 60_000);
            if (! linkResolves(d))
                throw new AssertionError("The new link does not resolve before the trash: " + d.script("return '' + window.__link"));
            trashFromMenu(d, D);
            awaitGone(d, folder, D);
            awaitSpinnerDown(d);
            if (linkResolves(d))
                throw new AssertionError("A link to a file in the trash still opens it");
            System.out.println("  ok   the file menu's Move to trash, and the file's link went with it");

            // --- the trash lists them -------------------------------------------------------------
            d.waitForScript("the trash size under the storage bar",
                    "document.querySelector('.navigation-storage .trash-size')"
                    + " && ! document.querySelector('.navigation-storage .trash-size').textContent.startsWith('0 Bytes')", 60_000);
            Page.gotoView(d, "Trash", "confirmEmpty", "__trash");
            d.waitForScript("the trash listing", "window.__trash.loaded && window.__trash.entries.length == 3", 60_000);
            String rows = String.valueOf(d.script("return [...document.querySelectorAll('.trash-table tbody tr')]"
                    + ".map(r => r.querySelector('.trash-table__name').textContent.trim() + ' @ '"
                    + " + r.querySelector('.trash-table__path').textContent.trim()).join('\\n');"));
            for (String name : List.of(A, SUB, D))
                if (! rows.contains(name + " @ " + folder))
                    throw new AssertionError(name + " is not listed as from " + folder + ":\n" + rows);
            Object dated = d.script("return [...document.querySelectorAll('td.trash-table__date')]"
                    + ".every(c => /^\\d{4}-\\d{1,2}-\\d{1,2} \\d{2}:\\d{2}:\\d{2}$/.test(c.textContent.trim()));");
            if (! Boolean.TRUE.equals(dated))
                throw new AssertionError("The dates are not as Drive shows them: " + d.script("return [...document"
                        + ".querySelectorAll('td.trash-table__date')].map(c => c.textContent.trim()).join(', ')"));
            // what a screen reader says for each button: its own word, then the item
            Object named = d.script("return [...document.querySelectorAll('.trash-table tbody tr')].every(r => {"
                    + "  const name = r.querySelector('td.trash-table__name').textContent.trim();"
                    + "  return [...r.querySelectorAll('button')].every(b => (b.getAttribute('aria-labelledby') || '').split(' ')"
                    + "    .map(id => document.getElementById(id)).map(e => e ? e.textContent.trim() : '?').join(' ')"
                    + "    === b.textContent.trim() + ' ' + name); });");
            if (! Boolean.TRUE.equals(named))
                throw new AssertionError("A Restore or Delete button is not named with its item");
            System.out.println("  ok   the trash lists all three with the folder each came from, dated as Drive dates files,"
                    + " with each button named with its item");

            // --- a long name and folder are cut short, and the buttons stay in the window ----------
            d.setWindowRect(1100, 800);
            d.script("const e = window.__trash.entries[0]; window.__kept = [e.name, e.folder];"
                    + "e.name = 'n'.repeat(150) + '.txt'; e.folder = '/' + 'folder-'.repeat(40); return 1;");
            d.waitForScript("the long name", "document.querySelector('td.trash-table__name').textContent.trim().length > 150", 10_000);
            Object inside = d.script("const b = [...document.querySelectorAll('.trash-table__restore, .trash-table__delete')];"
                    + "return b.length == 6 && b.every(x => x.getBoundingClientRect().right <= window.innerWidth);");
            // and on a phone, where each row is a little grid: the name shows, and the date stays clear of the buttons
            d.setWindowRect(520, 900);
            d.waitForScript("a phone's width", "window.innerWidth < 600", 10_000);
            Object phone = d.script("const rows = [...document.querySelectorAll('.trash-table tbody tr')];"
                    + "return rows.length == 3 && rows.every(r => { const box = c => r.querySelector(c).getBoundingClientRect();"
                    + "  return box('td.trash-table__name').width > 100 && box('td.trash-table__path').width > 100"
                    + "    && box('td.trash-table__date').right <= box('td.trash-table__action').left + 1"
                    + "    && box('td.trash-table__action').right <= window.innerWidth; });");
            // the panel is as wide as its content here, and the trash figure under the storage bar adds nothing to that
            Object nav = d.script("const nav = document.querySelector('.app-navigation'), line = document.querySelector('.navigation-storage .trash-size');"
                    + "if (! line) return 'no trash figure'; const w = nav.getBoundingClientRect().width;"
                    + "line.style.display = 'none'; const w0 = nav.getBoundingClientRect().width; line.style.display = '';"
                    + "return Math.abs(w - w0) <= 1 ? 'same' : w + ' px with it, ' + w0 + ' px without';");
            d.script("const e = window.__trash.entries[0]; e.name = window.__kept[0]; e.folder = window.__kept[1]; return 1;");
            d.setWindowRect(Browsers.WIDTH, Browsers.HEIGHT);
            if (! Boolean.TRUE.equals(inside))
                throw new AssertionError("Restore or Delete is outside a 1100 px window beside a long name");
            if (! Boolean.TRUE.equals(phone))
                throw new AssertionError("On a phone a row hides its name or folder, or its date runs under the buttons");
            if (! "same".equals(nav))
                throw new AssertionError("On a phone the trash figure widens the navigation panel: " + nav);
            System.out.println("  ok   a long name and folder are cut short, the rows fit a 1100 px window and a phone,"
                    + " and the trash figure doesn't widen a phone's navigation panel");

            // --- a record that can't be read once is left as it is, and counted the next time -------
            // compared in the page: the drivers hand back JSON text with its quotes escaped
            d.script("window.__rec = null; const vm = window.__trash; const e = vm.entries.find(x => x.name === arguments[0]);"
                    + "window.__subId = e.id; window.__subRecord = JSON.stringify({name: e.name, folder: e.folder,"
                    + "  deleted: e.deleted.toISOString(), size: null});"
                    + "vm.getTrashFolder(false).then(t => vm.writeTrashFile(t, e.id + '.json', JSON.parse(window.__subRecord)))"
                    + ".then(() => { window.__rec = 'ok'; }, t => { window.__rec = 'error: ' + t; }); return 1;", SUB);
            d.waitForScript("the folder's record without a size", "window.__rec !== null", 60_000);
            if (! "ok".equals(d.script("return window.__rec")))
                throw new AssertionError("Could not write the folder's record: " + d.script("return window.__rec"));
            reloadWithUnreadRecord(d, (String) d.script("return window.__subId"), 3);
            readRecord(d, d.script("return window.__subId") + ".json");
            if (! Boolean.TRUE.equals(d.script("return window.__json === window.__subRecord")))
                throw new AssertionError("A record read once without success was written over: " + d.script("return window.__json"));
            reload(d, 3);
            d.waitForScript("the folder counted", "window.__trash.entries.find(x => x.name === '" + SUB + "').size != null", 60_000);
            readRecord(d, d.script("return window.__subId") + ".json");
            if (! Boolean.TRUE.equals(d.script("const r = JSON.parse(window.__json), was = JSON.parse(window.__subRecord);"
                    + "return r.name === was.name && r.folder === was.folder && r.deleted === was.deleted && typeof r.size === 'number';")))
                throw new AssertionError("The folder's record after counting: " + d.script("return window.__json"));
            System.out.println("  ok   a record that could not be read once was left as it was, and counted the next time");

            // --- restore: back where it was, byte for byte, though its record wasn't read for the list
            String aId = (String) d.script("return window.__trash.entries.find(x => x.name === arguments[0]).id", A);
            reloadWithUnreadRecord(d, aId, 3);
            // listed by its id, as nothing else is known
            clickRow(d, aId, ".trash-table__restore");
            awaitTrash(d, "the restore", 2);
            checkBytes(d, folder + "/" + A);
            System.out.println("  ok   restored " + A + " to its folder with the same bytes, though its record was not read for the list");

            // its name is taken now: it comes back beside the new one
            trashFromScript(d, me, FOLDER, B);
            Fixtures.commands(jar, url, me.name(), me.password(), "cd " + FOLDER,
                    "put " + Fixtures.patternFile(B, 10).toAbsolutePath());
            // the page keeps the root pointer it read for 7 s, and a write over that is refused
            WebDriver.sleep(8000);
            reload(d, 3);
            clickRow(d, B, ".trash-table__restore");
            awaitTrash(d, "the restore", 2);
            String clash = B.replace(".bin", " (1).bin");
            checkBytes(d, folder + "/" + clash);
            // the keyboard carries on from the row that took its place
            d.waitForScript("the focus on the next row", "document.activeElement"
                    + " && document.activeElement.classList.contains('trash-table__restore')", 10_000);
            System.out.println("  ok   restored beside a file that took its name, as " + clash + ", with the focus on the next row");

            // its folder has gone: it is made again. Its record has gone too, as another device's restore or clear-out
            // leaves it after this list was read, and the restore still says nothing went wrong
            trashFromScript(d, me, GONE, A);
            deleteFromScript(d, me, GONE);
            reload(d, 3);
            d.script("window.__rec = null; const vm = window.__trash; vm.$toast.clear();"
                    + "const e = vm.entries.find(x => x.name === arguments[0]);"
                    + "vm.deleteFromTrash(vm.trash, [], [e.record]).then(() => { window.__rec = 'ok'; }, t => { window.__rec = 'error: ' + t; });"
                    + "return 1;", A);
            d.waitForScript("the record deleted", "window.__rec !== null", 60_000);
            if (! "ok".equals(d.script("return window.__rec")))
                throw new AssertionError("Could not delete the record of " + A + ": " + d.script("return window.__rec"));
            clickRow(d, A, ".trash-table__restore");
            awaitTrash(d, "the restore", 2);
            checkBytes(d, "/" + me.name() + "/" + GONE + "/" + A);
            Object errors = d.script("return [...document.querySelectorAll('[role=alert]')].map(t => t.textContent.trim())"
                    + ".filter(t => t.startsWith('Trash error')).join('; ');");
            if (! "".equals(errors))
                throw new AssertionError("The restore worked, but said: " + errors);
            System.out.println("  ok   restored into a folder that had been deleted, which was made again, though its record had gone");

            // --- delete permanently --------------------------------------------------------------
            clickRow(d, SUB, ".trash-table__delete");
            confirmYes(d);
            awaitTrash(d, "the delete", 1);
            if (namesIn(d, "/" + me.name() + "/.trash").size() != 2)
                throw new AssertionError("Delete permanently left something of " + SUB + ": " + namesIn(d, "/" + me.name() + "/.trash"));
            System.out.println("  ok   deleted " + SUB + " permanently, with its record");

            // --- the setting, and what is older than it ----------------------------------------------
            // an item ten days in the trash, which the 30 day default keeps
            String oldId = (String) d.script("return window.__trash.entries[0].id");
            writeRecord(d, oldId + ".json", 10);
            // a shorter time asks first, also when that record wasn't read for the list: No keeps the item and the setting
            reloadWithUnreadRecord(d, oldId, 1);
            chooseDays(d, "7");
            answer(d, "No");
            d.waitForScript("the setting put back", "!document.querySelector('.pg-dialog')"
                    + " && document.querySelector('#trash-days').value == '30' && window.__trash.days == 30", 30_000);
            reload(d, 1);
            // and Yes deletes it
            chooseDays(d, "7");
            answer(d, "Yes");
            d.waitForScript("the setting saved", "window.__trash.loaded && !window.__trash.showSpinner && window.__trash.days == 7"
                    + " && window.__trash.entries.length == 0", 60_000);
            System.out.println("  ok   a shorter time asks first, though a record was not read: No kept the item and the setting, Yes deleted the item");
            // records whose item never came: kept for a day, as the item may still be on its way from another device
            String fresh = "a".repeat(32) + ".json", stale = "b".repeat(32) + ".json";
            writeRecord(d, fresh, 0);
            writeRecord(d, stale, 2);
            // and a damaged one, which has no date and nothing on its way
            writeTrashJson(d, "c".repeat(32) + ".json", "null");
            reload(d, 0);
            if (! String.valueOf(d.script("return '' + window.__trash.days")).equals("7"))
                throw new AssertionError("The setting was not kept: " + d.script("return '' + window.__trash.days"));
            List<String> kept = namesIn(d, "/" + me.name() + "/.trash");
            if (! kept.equals(List.of(fresh, "settings.json")))
                throw new AssertionError("Expected only the setting and the fresh record: " + kept);
            System.out.println("  ok   the setting is kept, and records left a day without their item, or damaged, were deleted on the next read");
            // a day on, Empty trash takes it with the rest
            writeRecord(d, fresh, 2);

            // --- empty trash -----------------------------------------------------------------------
            trashFromScript(d, me, FOLDER, E);
            trashFromScript(d, me, FOLDER, clash);
            reload(d, 2);
            // a setting that can't be read deletes nothing, where the 30 day default would
            writeRecord(d, d.script("return window.__trash.entries[0].id") + ".json", 400);
            writeTrashJson(d, "settings.json", "{\"days\": \"seven\"}");
            reload(d, 2);
            System.out.println("  ok   with a setting that can't be read, nothing expired");
            writeTrashJson(d, "settings.json", "{\"days\": 7}");
            d.script("window.__trash.$toast.clear(); return 1;");
            d.click(d.find("#empty-trash"));
            confirmYes(d);
            d.waitForScript("the empty trash", "window.__trash.loaded && !window.__trash.showSpinner && window.__trash.entries.length == 0"
                    + " && document.querySelector('.trash-view .pg-empty')", 60_000);
            List<String> left = namesIn(d, "/" + me.name() + "/.trash");
            if (! left.equals(List.of("settings.json")))
                throw new AssertionError("Empty trash left " + left);
            System.out.println("  ok   Empty trash deleted everything but the setting, and says the trash is empty");

            // not gotoDrive: it looks for downloadFile, which the trash view has too
            Page.gotoView(d, "Drive", "updateCurrentDirectory", "__drive");
            Page.openPath(d, "/" + me.name(), me.name());
            Page.waitForInDrive(d, FOLDER, 120_000);
            if (Page.driveListing(d).contains(".trash"))
                throw new AssertionError("The trash folder shows in the home folder: " + Page.driveListing(d));
            System.out.println("  ok   the trash folder itself does not show in Drive");

            // the toast's Undo puts a folder straight back, with what is in it
            d.script("window.__trash = null; window.__drive.$toast.clear(); return 1;");
            String home = "/" + me.name();
            trashFromMenu(d, GONE);
            awaitGone(d, home, GONE);
            // clicked once the toast has slid into place, or the click can land beside the button and close the toast
            d.waitForScript("the toast's Undo in place", "(b => b != null && ! b.closest('.Vue-Toastification__toast')"
                    + ".classList.contains('Vue-Toastification__bounce-enter-active'))(document.querySelector('.toast-action__button'))", 30_000);
            // pressed while the Drive is still busy, Undo waits for it rather than running beside it
            awaitSpinnerDown(d);
            d.script("window.__drive.showSpinner = true; return 1;");
            d.click(d.find(".toast-action__button"));
            WebDriver.sleep(3000);
            if (namesIn(d, home).contains(GONE))
                throw new AssertionError("Undo put " + GONE + " back while the Drive was busy");
            d.script("window.__drive.showSpinner = false; return 1;");
            d.waitUntil(GONE + " back in " + home, () -> namesIn(d, home).contains(GONE), 60_000);
            awaitSpinnerDown(d);
            d.waitForScript("the toast saying where it went", "[...document.querySelectorAll('[role=alert]')]"
                    + ".some(t => t.textContent.includes('Restored " + GONE + " to " + home + "'))", 30_000);
            checkBytes(d, home + "/" + GONE + "/" + A);
            if (! namesIn(d, home + "/.trash").equals(List.of("settings.json")))
                throw new AssertionError("Undo left something in the trash: " + namesIn(d, home + "/.trash"));
            Page.waitForInDrive(d, GONE, 60_000);
            System.out.println("  ok   Undo on the toast put a folder back with the same bytes, said where, and left nothing of it in the trash");

            // two picked, the second deleted from elsewhere meanwhile: the first goes, and the toast says so beside the error
            d.script("const vm = window.__drive; vm.$toast.clear(); vm.picking = true; vm.selectedFiles = arguments[0].split('\\n')"
                    + ".map(n => vm.sortedFiles.find(f => f.getFileProperties().name === n)); return 1;", GONE + "\n" + FOLDER);
            deleteFromScript(d, me, FOLDER);
            d.waitForScript("the selection bar", "document.querySelector('.drive-selected .app-dropdown .app-button')", 30_000);
            d.click(d.find(".drive-selected .app-dropdown .app-button"));
            d.waitForScript("the selection's menu", "document.querySelector('#trash-files')", 30_000);
            d.click(d.find("#trash-files"));
            d.waitForScript("the error and the toast", "window.__drive.showError && [...document.querySelectorAll('[role=alert]')]"
                    + ".some(t => t.textContent.includes('Moved to the trash'))", 60_000);
            if (namesIn(d, "/" + me.name()).contains(GONE))
                throw new AssertionError(GONE + " did not go to the trash before the failure");
            System.out.println("  ok   after a failure part way, the toast says what went to the trash before it");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    static boolean linkResolves(WebDriver d) {
        d.script("window.__resolves = null; const ctx = window.__drive.context;"
                + "try { peergos.shared.user.UserContext.fromSecretLinkV2(window.__link,"
                + "  () => peergos.shared.util.Futures.of(''), ctx.network, ctx.crypto)"
                + "  .thenApply(c => c.getEntryPath()).thenApply(p => { window.__resolves = true; })"
                + "  .exceptionally(t => { window.__resolves = false; }); } catch (e) { window.__resolves = false; } return 1;");
        d.waitForScript("the link answer", "window.__resolves !== null", 60_000);
        return Boolean.TRUE.equals(d.script("return window.__resolves"));
    }

    /** Sends a file to the trash with the drive's own method, from the trash view. */
    static void trashFromScript(WebDriver d, Fixtures.Account me, String folder, String name) {
        d.script("window.__moved = null; const vm = window.__trash; const ctx = vm.context; const dir = arguments[0];"
                + "ctx.getByPath(dir).thenApply(p => p.get().getChild(arguments[1], ctx.crypto.hasher, ctx.network)"
                + "  .thenApply(c => vm.moveToTrash(c.get(), p.get(), dir.split('/').filter(n => n.length > 0))"
                + "    .then(() => { window.__moved = 'ok'; }, t => { window.__moved = 'error: ' + t; })))"
                + ".exceptionally(t => { window.__moved = 'error: ' + t; });",
                "/" + me.name() + "/" + folder, name);
        d.waitForScript(name + " in the trash", "window.__moved !== null", 60_000);
        Object moved = d.script("return window.__moved");
        if (! "ok".equals(moved))
            throw new AssertionError("Could not move " + name + " to the trash: " + moved);
    }

    /** Writes a record dated this many days ago, for an item or, as a move that has not finished leaves, for none. */
    static void writeRecord(WebDriver d, String name, int daysAgo) {
        writeTrashJson(d, name, "{\"name\": \"lost.txt\", \"folder\": \"/\", \"size\": 1, \"deleted\": \""
                + java.time.Instant.now().minus(java.time.Duration.ofDays(daysAgo)) + "\"}");
    }

    static void writeTrashJson(WebDriver d, String name, String json) {
        d.script("window.__rec = null; const vm = window.__trash;"
                + "vm.getTrashFolder(false).then(t => vm.writeTrashFile(t, arguments[0], JSON.parse(arguments[1])))"
                + ".then(() => { window.__rec = 'ok'; }, t => { window.__rec = 'error: ' + t; }); return 1;", name, json);
        d.waitForScript("the file " + name, "window.__rec !== null", 60_000);
        Object written = d.script("return window.__rec;");
        if (! "ok".equals(written))
            throw new AssertionError("Could not write " + name + ": " + written);
    }

    /** Reads the record into window.__json, as JSON text. */
    static void readRecord(WebDriver d, String name) {
        d.script("window.__json = null; const vm = window.__trash;"
                + "vm.getTrashFolder(false).then(t => vm.trashCall(t.getChild(arguments[0], vm.context.crypto.hasher, vm.context.network)))"
                + ".then(o => vm.readTrashFile(o.get())).then(r => { window.__json = JSON.stringify(r); },"
                + "  t => { window.__json = 'error: ' + t; }); return 1;", name);
        d.waitForScript("the record " + name, "window.__json !== null", 60_000);
        if (String.valueOf(d.script("return window.__json")).startsWith("error: "))
            throw new AssertionError("Could not read " + name + ": " + d.script("return window.__json"));
    }

    /** Picks a time from the select, as a person would. */
    static void chooseDays(WebDriver d, String days) {
        d.script("const s = document.querySelector('#trash-days'); s.value = arguments[0];"
                + "s.dispatchEvent(new Event('change')); return 1;", days);
    }

    /** Reads the trash again and waits for the number of items expected. */
    static void reload(WebDriver d, int expected) {
        d.script("window.__trash.load(); return 1;");
        awaitTrash(d, expected + " in the trash", expected);
    }

    /** Waits for the trash view to settle on this many items; if it does not, says what it shows. */
    static void awaitTrash(WebDriver d, String what, int expected) {
        try {
            d.waitForScript(what, "window.__trash.loaded && !window.__trash.showSpinner"
                    + " && window.__trash.entries.length == " + expected, 60_000);
        } catch (IllegalStateException e) {
            throw new IllegalStateException(e.getMessage() + "; " + d.scriptQuiet("const vm = window.__trash; return JSON.stringify({"
                    + "entries: vm.entries.map(e => e.name), spinner: vm.showSpinner, loaded: vm.loaded,"
                    + "toasts: [...document.querySelectorAll('[role=alert]')].map(t => t.textContent.trim())})"), e);
        }
    }

    /** Reads the trash again with this item's record failing to read once, as over a bad connection. */
    static void reloadWithUnreadRecord(WebDriver d, String id, int expected) {
        d.script("const vm = window.__trash; window.__read = vm.readTrashFile; let failed = false;"
                + "vm.readTrashFile = f => { if (! failed && f.getName() === arguments[0] + '.json') {"
                + "  failed = true; return Promise.reject(new Error('not this time')); } return window.__read(f); }; return 1;", id);
        reload(d, expected);
        d.script("window.__trash.readTrashFile = window.__read; return 1;");
    }

    /** Move to trash from the item's own menu in Drive. */
    static void trashFromMenu(WebDriver d, String name) {
        Object marked = d.script("document.querySelectorAll('[data-trash-test]').forEach(e => e.removeAttribute('data-trash-test'));"
                + "const row = [...document.querySelectorAll('.drive-grid .grid-card, table tbody tr')]"
                + ".find(r => r.textContent.includes(arguments[0]));"
                + "const b = row && row.querySelector('.card__menu, .table__menu');"
                + "if (! b) return false; b.setAttribute('data-trash-test', 'menu'); return true;", name);
        if (! Boolean.TRUE.equals(marked))
            throw new AssertionError("No menu button for " + name);
        d.click(d.find("[data-trash-test=menu]"));
        d.waitForScript("the file menu", "document.querySelector('#trash-file')", 30_000);
        d.click(d.find("#trash-file"));
    }

    static void clickRow(WebDriver d, String name, String button) {
        Object clicked = d.script("const r = [...document.querySelectorAll('.trash-table tbody tr')]"
                + ".find(r => r.querySelector('.trash-table__name').textContent.trim() === arguments[0]);"
                + "if (! r) return false; r.querySelector(arguments[1]).click(); return true;", name, button);
        if (! Boolean.TRUE.equals(clicked))
            throw new AssertionError("No row for " + name + " in the trash");
    }

    static void confirmYes(WebDriver d) {
        answer(d, "Yes");
    }

    static void answer(WebDriver d, String button) {
        d.waitForScript("the question", "document.querySelector('.pg-dialog')", 30_000);
        Object clicked = d.script("const b = [...document.querySelectorAll('.pg-dialog button')]"
                + ".find(x => x.textContent.trim() === arguments[0]); if (b) { b.click(); return true; } return false;", button);
        if (! Boolean.TRUE.equals(clicked))
            throw new AssertionError("No " + button + " in the question");
    }

    /** Reads the file in the page and checks it is Fixtures.patternFile's SIZE bytes. */
    static void checkBytes(WebDriver d, String path) {
        d.script("window.__bytes = null; const ctx = (window.__trash || window.__drive).context;"
                + "ctx.getByPath(arguments[0]).thenApply(o => { const f = o.get(); const p = f.getFileProperties();"
                + "  return f.getInputStream(ctx.network, ctx.crypto, p.sizeHigh(), p.sizeLow(), x => {}).thenApply(r => {"
                + "    const size = p.sizeLow(); const data = convertToByteArray(new Int8Array(size)); let read = 0;"
                + "    const next = () => read == size ? Promise.resolve() : new Promise((ok, no) =>"
                + "      r.readIntoArray(data, read, size - read).thenApply(n => { read += n; ok(); }).exceptionally(no)).then(next);"
                + "    next().then(() => { let bad = -1;"
                + "      for (let i = 0; i < size; i++) if ((data[i] & 0xff) != ((i * 31 + 7) & 0xff)) { bad = i; break; }"
                + "      window.__bytes = 'size ' + size + (bad < 0 ? ' ok' : ' differs at ' + bad); },"
                + "      t => { window.__bytes = 'error: ' + t; }); }); })"
                + ".exceptionally(t => { window.__bytes = 'error: ' + t; });", path);
        d.waitForScript("the bytes of " + path, "window.__bytes !== null", 60_000);
        String bytes = String.valueOf(d.script("return window.__bytes"));
        if (! bytes.equals("size " + SIZE + " ok"))
            throw new AssertionError(path + ": " + bytes);
    }

    static void deleteFromScript(WebDriver d, Fixtures.Account me, String name) {
        d.script("window.__deleted = null; const ctx = (window.__trash || window.__drive).context;"
                + "ctx.getByPath(arguments[0]).thenApply(root => root.get().getChild(arguments[1], ctx.crypto.hasher, ctx.network)"
                + "  .thenApply(c => peergos.shared.user.fs.FileWrapper.deleteChildren(root.get(), peergos.client.JsUtil.asList([c.get()]),"
                + "    peergos.client.PathUtils.directoryToPath([arguments[0].substring(1)]), ctx)"
                + "    .thenApply(x => { window.__deleted = 'ok'; })))"
                + ".exceptionally(t => { window.__deleted = 'error: ' + t; });", "/" + me.name(), name);
        d.waitForScript(name + " deleted", "window.__deleted !== null", 60_000);
        if (! "ok".equals(d.script("return window.__deleted")))
            throw new AssertionError("Could not delete " + name + ": " + d.script("return window.__deleted"));
    }

    static void awaitGone(WebDriver d, String folder, String... names) {
        d.waitUntil(String.join(" and ", names) + " to leave " + folder, () -> {
            List<String> left = namesIn(d, folder);
            return Arrays.stream(names).noneMatch(left::contains);
        }, 60_000);
    }

    static void awaitSpinnerDown(WebDriver d) {
        d.waitForScript("the spinner down", "!window.__drive.showSpinner", 60_000);
    }

    /** What a folder holds now, read from the store rather than from a view. */
    static List<String> namesIn(WebDriver d, String path) {
        d.script("window.__names = null; const ctx = (window.__trash || window.__drive).context;"
                + "ctx.getByPath(arguments[0]).thenApply(o => o.get().getChildren(ctx.crypto.hasher, ctx.network)"
                + "  .thenApply(kids => { window.__names = kids.toArray([]).map(f => String(f.getName())).sort(); }))"
                + ".exceptionally(t => { window.__names = ['error: ' + t]; });", path);
        d.waitForScript("a listing of " + path, "window.__names !== null", 60_000);
        List<String> names = new ArrayList<>();
        for (Object name : (List<?>) d.script("return window.__names;"))
            names.add(String.valueOf(name));
        return names;
    }
}
