import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** A file's Details gives its SHA-256 on request, the same as sha256sum gives for the file.
 *
 *  The hash is read from the file's contents in the page, so it is checked against the
 *  local file for:
 *  - an empty file;
 *  - a small one;
 *  - one over two of the 5 MiB chunks files are stored in, of random bytes, so that a chunk
 *    read twice, out of order or cut short changes the hash;
 *  - a row the listing has not filled in yet, which says its file is empty until asked;
 *  - a bigger file, sparse so the disk holds next to nothing, with random bytes every 256 MiB
 *    and at its end. Run on its own, the test makes it more than 2 GiB, a size that no longer
 *    fits a 32-bit int: the SHA-256 the core offers (FileWrapper.getContentHash) passes it as
 *    one in the browser, and fails. In the suite it is 256 MiB, to keep the run short.
 *  Copy puts the hash on the clipboard. A read that fails says so, and Calculate can be tried
 *  again, whether it fails at the start or partway through the file. Cancel, and closing the
 *  dialog, stop the reading: from the click on nothing more is hashed, and soon nothing more is
 *  asked for, far less than the rest of the file, with nothing left waiting. Calculate after
 *  Cancel starts again.
 *
 *  Usage: java [-Dhash.big=bytes] [-Dhash.inSuite=true] -cp ../server/Peergos.jar FileDetailsHashTest.java [engine] [url]
 */
public class FileDetailsHashTest {
    static Fixtures.Account me;

    // past 2^31 bytes, within the test server's 4 GiB quota
    static final long BIG = Long.getLong("hash.big", 2560L * 1024 * 1024);
    // the bigger file when the test runs in the suite
    static final long IN_SUITE = 256L * 1024 * 1024;
    static final int MARK = 64 * 1024;
    // the size files are stored and read in
    static final long CHUNK = 5L * 1024 * 1024;
    // more than can be read after the reading is stopped
    static final int AFTER_STOP_CHUNKS = 15;
    // read before the reading is stopped: 8 chunks, more than it reads ahead
    static final long READ_BEFORE_STOP = 40L * 1024 * 1024;
    // no request for this long: the reading has stopped
    static final int QUIET_MILLIS = 3_000;
    static final int STOP_WITHIN_MILLIS = 30_000;
    static final Pattern PERCENT = Pattern.compile("(\\d+)%");

    public static void main(String[] args) throws Exception {
        try {
            run(args, ! Boolean.getBoolean("hash.inSuite"));
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    public static void run(String[] args) throws Exception {
        run(args, true);
    }

    /** With overTwoGiB false the bigger file is IN_SUITE bytes. */
    public static void run(String[] args, boolean overTwoGiB) throws Exception {
        long bigSize = overTwoGiB ? BIG : IN_SUITE;
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        if (overTwoGiB && BIG <= (1L << 31) + MARK)
            throw new IllegalArgumentException("hash.big has to be over 2 GiB: " + BIG);
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);

        Path dir = Temp.directory("peergos-details-hash-");
        Random random = new Random(42);
        Path empty = write(dir.resolve("empty.bin"), new byte[0]);
        Path small = write(dir.resolve("small.bin"), bytes(random, 100_000));
        Path chunks = write(dir.resolve("chunks.bin"), bytes(random, 12 * 1024 * 1024 + 3));
        Path big = dir.resolve("big.bin");
        try (RandomAccessFile f = new RandomAccessFile(big.toFile(), "rw")) {
            f.setLength(bigSize);
            // every 256 MiB, across the 2 GiB mark, and at the end
            List<Long> marks = new ArrayList<>();
            for (long at = 0; at < bigSize - MARK; at += 256L * 1024 * 1024)
                marks.add(at);
            if (bigSize > (1L << 31) + MARK)
                marks.add((1L << 31) - MARK / 2);
            marks.add(bigSize - MARK);
            for (long at : marks) {
                f.seek(at);
                f.write(bytes(random, MARK));
            }
        }
        String folder = "hashes-" + System.currentTimeMillis();
        System.out.println("uploading " + folder + ", with a file of " + (bigSize >> 20) + " MiB");
        long t0 = System.currentTimeMillis();
        Fixtures.uploadInto(jar, url, me.name(), me.password(), folder, List.of(empty, small, chunks, big));
        System.out.println("  uploaded in " + (System.currentTimeMillis() - t0) / 1000 + " s");

        Path downloads = Temp.directory("peergos-details-hash-dl-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            Page.openPath(d, "/" + me.name() + "/" + folder + "/", folder);
            watchRequests(d);
            // The rows filled in: a row still loading is checked on its own below. Its file is looked up
            // by path, which right after signing in has been seen to find nothing, now and then.
            d.waitForScript("the listing to be filled in", "(window.__drive.files || []).length == 4"
                    + " && window.__drive.files.every(f => ! f.isWrapper)", 60_000);

            for (Path p : List.of(empty, small, chunks)) {
                String name = p.getFileName().toString();
                open(d, name);
                String shown = calculate(d, name, 120_000);
                check(name, shown, sha256(p));
                close(d);
            }

            // Copy puts it on the clipboard
            open(d, "small.bin");
            calculate(d, "small.bin", 120_000);
            d.script("window.__copied = null;"
                    + "navigator.clipboard.writeText = t => { window.__copied = t; return Promise.resolve(); };"
                    + "return 1;");
            click(d, "Copy");
            Object copied = d.waitUntil("the hash to be copied", () -> d.scriptQuiet("return window.__copied"), 10_000);
            check("small.bin, copied", String.valueOf(copied), sha256(small));
            close(d);

            // a read that fails says so, and Calculate can be tried again
            open(d, "small.bin");
            d.script("const f = window.__drive.selectedFiles[0];"
                    + "window.__read = f.getVersionInputStream;"
                    + "f.getVersionInputStream = function() { throw new Error('a read that fails, from the test'); };"
                    + "return 1;");
            click(d, "Calculate");
            d.waitForScript("the error", "(() => { const " + row(d) + ";"
                    + " return row != null && row.querySelector('.pg-errorbox') != null"
                    + " && row.innerText.includes(\"Couldn't read the file\"); })()", 30_000);
            System.out.println("  ok   a failed read says so: " + hashText(d).replace('\n', ' '));
            d.script("const f = window.__drive.selectedFiles[0]; f.getVersionInputStream = window.__read; return 1;");
            check("small.bin, after a failed read", calculate(d, "small.bin", 120_000), sha256(small));
            close(d);

            // a read that fails partway through the file, after its first chunk was hashed
            open(d, "chunks.bin");
            d.script("const f = window.__drive.selectedFiles[0];"
                    + "window.__read = f.getVersionInputStream;"
                    + "f.getVersionInputStream = function() {"
                    + "  return window.__read.apply(this, arguments).thenApply(r => {"
                    + "    let reads = 0;"
                    + "    return {readIntoArray: function(b, o, l) {"
                    + "      if (++reads < 2) return r.readIntoArray(b, o, l);"
                    + "      const failed = peergos.shared.util.Futures.incomplete();"
                    + "      failed.completeExceptionally(java.lang.Throwable.of(new Error('a read that fails partway, from the test')));"
                    + "      return failed;"
                    + "    }};"
                    + "  });"
                    + "};"
                    + "return 1;");
            long hashedBefore = counts(d)[2];
            click(d, "Calculate");
            d.waitForScript("the error partway", "(() => { const " + row(d) + ";"
                    + " return row != null && row.querySelector('.pg-errorbox') != null"
                    + " && row.innerText.includes(\"Couldn't read the file\"); })()", 30_000);
            long hashedPartway = counts(d)[2] - hashedBefore;
            if (hashedPartway <= 0 || hashedPartway >= Files.size(chunks))
                throw new AssertionError("The read was to fail partway, after " + hashedPartway + " bytes of " + Files.size(chunks));
            System.out.println("  ok   a read that fails partway says so, after " + hashedPartway + " bytes");
            d.script("const f = window.__drive.selectedFiles[0]; f.getVersionInputStream = window.__read; return 1;");
            check("chunks.bin, after a read that failed partway", calculate(d, "chunks.bin", 120_000), sha256(chunks));
            close(d);

            // a row the listing has not filled in yet: built as the listing builds them
            d.script("const n = arguments[0]; const drive = window.__drive;"
                    + "const caps = drive.currentDir.getChildrenCapabilities(drive.context.crypto.hasher, drive.context.network);"
                    + "window.__standIn = null;"
                    + "caps.thenApply(c => { const cap = c.toArray().find(x => x.name_0.name_0 === n);"
                    + "  cap.name = function() { return this.name_0.name_0; };"
                    + "  window.__standIn = drive.buildCapWrapper(cap, drive.getPath); });"
                    + "return 1;", "chunks.bin");
            d.waitUntil("a stand-in for chunks.bin", () -> d.scriptQuiet("return window.__standIn != null ? true : null"), 30_000);
            Object sizeShown = d.script("const w = window.__standIn;"
                    + "window.__drive.selectedFiles = [w]; window.__drive.viewFileDetails();"
                    + "return w.isWrapper ? w.getFileProperties().sizeLow() : null;");
            if (! (sizeShown instanceof Number) || ((Number) sizeShown).longValue() != 0)
                throw new IllegalStateException("The stand-in was not one: it gives a size of " + sizeShown);
            d.waitForScript("the details of the stand-in", "document.querySelector('.pg-dialog[aria-label=\"chunks.bin\"]') != null", 10_000);
            check("chunks.bin, from a row not yet filled in", calculate(d, "chunks.bin", 120_000), sha256(chunks));
            if (d.script("return window.__standIn.isWrapper") != Boolean.FALSE)
                throw new AssertionError("The stand-in was hashed without being asked for its file");
            close(d);

            // closing the dialog, and Cancel, stop the reading; Calculate after Cancel starts again
            startThenStop(d, bigSize, "closing the dialog", () -> close(d));
            startThenStop(d, bigSize, "Cancel", () -> {
                click(d, "Cancel");
                d.waitForScript("Calculate to be offered again", "(() => { const " + row(d) + ";"
                        + " return row != null && [...row.querySelectorAll('button')].some(b => b.textContent.trim() === 'Calculate'); })()", 10_000);
            });
            // how long the page goes without a turn while it hashes, to paint or to take a click: for the
            // record, not checked, as it depends on the machine
            d.script("const beat = {max: 0, last: performance.now(), on: true}; window.__beat = beat;"
                    + "const ch = new MessageChannel();"
                    + "ch.port1.onmessage = () => { const now = performance.now(); beat.max = Math.max(beat.max, now - beat.last);"
                    + "  beat.last = now; if (beat.on) ch.port2.postMessage(null); else ch.port1.close(); };"
                    + "ch.port2.postMessage(null); return 1;");
            long started = System.currentTimeMillis();
            String shown = calculate(d, "big.bin", 1_800_000);
            long seconds = Math.max(1, (System.currentTimeMillis() - started) / 1000);
            Object longest = d.script("window.__beat.on = false; return Math.round(window.__beat.max);");
            System.out.println("  big.bin read and hashed in " + seconds + " s, "
                    + (bigSize >> 20) / seconds + " MiB/s; the page went at most " + longest + " ms without a turn");
            check("big.bin, calculated again after Cancel", shown, sha256(big));
            close(d);

            if (Page.errorShown(d))
                throw new AssertionError("An error was shown: " + Page.errorText(d));
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** Starts the calculation on big.bin, lets it get going, stops it, and checks that the reading stopped. */
    static void startThenStop(WebDriver d, long size, String how, Runnable stop) {
        if (d.script("return document.querySelector('.pg-dialog[aria-label=\"big.bin\"]') != null") != Boolean.TRUE)
            open(d, "big.bin");
        long[] atStart = counts(d);
        click(d, "Calculate");
        int percent = (int) Math.max(2, (READ_BEFORE_STOP * 100 + size - 1) / size);
        d.waitUntil("the calculation to get going", () -> {
            Matcher m = PERCENT.matcher(hashText(d));
            return m.find() && Integer.parseInt(m.group(1)) >= percent ? true : null;
        }, 300_000);
        long stoppedAt = System.currentTimeMillis();
        stop.run();
        // the requests made, and the bytes hashed, by the time of the click that stopped it, as the page counted them
        long[] clicked = Arrays.stream(String.valueOf(d.script("return window.__atClick")).split(" "))
                .mapToLong(Long::parseLong).toArray();
        long atClick = clicked[0];
        long requestsBefore = atClick - atStart[0];
        long hashedBefore = clicked[1] - atStart[2];
        // what is counted has to be how the file is read, and what it hashes
        if (requestsBefore < READ_BEFORE_STOP / CHUNK)
            throw new IllegalStateException("Only " + requestsBefore + " requests were seen while " + percent + "% of the file was read");
        if (hashedBefore < percent * size / 100)
            throw new IllegalStateException("Only " + hashedBefore + " bytes were seen hashed while " + percent + "% of the file was read");
        // The requests of a chunk, as measured: too many if anything, as those of the chunks read
        // ahead are in it. After the click that stops it come the chunk being read and those read
        // ahead, at most 5: well under AFTER_STOP_CHUNKS. The rest of the file is at least twice that.
        double perChunk = requestsBefore / Math.max(1.0, (double) hashedBefore / CHUNK);
        long allowed = (long) Math.ceil(perChunk * AFTER_STOP_CHUNKS);
        long restChunks = (size - hashedBefore) / CHUNK;
        if (restChunks < 2 * AFTER_STOP_CHUNKS)
            throw new IllegalStateException("The file is too small to tell: " + restChunks + " chunks are left after the stop");

        long last = atClick, changedAt = System.currentTimeMillis();
        while (System.currentTimeMillis() - changedAt < QUIET_MILLIS) {
            if (System.currentTimeMillis() - stoppedAt > STOP_WITHIN_MILLIS)
                throw new AssertionError("The file was still being read " + STOP_WITHIN_MILLIS / 1000 + " s after " + how
                        + ": " + (last - atClick) + " requests by then");
            WebDriver.sleep(250);
            long now = ((Number) d.script("return window.__requests")).longValue();
            if (now != last) {
                last = now;
                changedAt = System.currentTimeMillis();
            }
        }
        long more = last - atClick;
        System.out.println("  " + requestsBefore + " requests while " + percent + "% was read; after " + how + ", "
                + more + " more (" + AFTER_STOP_CHUNKS + " chunks would be " + allowed + ", the rest of the file "
                + restChunks + " chunks), then none for " + QUIET_MILLIS / 1000 + " s");
        System.out.println("    before the stop: " + paths(d, atStart[0], atClick) + "; after: " + paths(d, atClick, last));
        if (more > allowed)
            throw new AssertionError("The file was still being read after " + how + ": " + more
                    + " requests, more than " + AFTER_STOP_CHUNKS + " chunks take (" + allowed + ")");
        long inFlight = counts(d)[1];
        if (inFlight > atStart[1])
            throw new AssertionError("After " + how + " and " + QUIET_MILLIS / 1000 + " s without a new request, "
                    + inFlight + " were still waiting for an answer, where " + atStart[1] + " were before Calculate");
        // from the click on, what is still read is not hashed
        long hashedAfter = counts(d)[2] - clicked[1];
        if (hashedAfter != 0)
            throw new AssertionError(hashedAfter + " bytes were hashed after " + how);
        System.out.println("  ok   " + how + " stops the reading: none waiting, nothing hashed after it");
    }

    /** The requests made, those still waiting for their answer (any the page has waiting anyway,
     *  apart from the reading), and the bytes hashed, all at one moment. */
    static long[] counts(WebDriver d) {
        Object r = d.script("return [window.__requests, window.__inFlight, window.__hashed].join(' ');");
        return Arrays.stream(String.valueOf(r).split(" ")).mapToLong(Long::parseLong).toArray();
    }

    static void open(WebDriver d, String name) {
        // in one go, so a refresh of the listing can't come between
        Object found = d.script("const n = arguments[0];"
                + "const f = (window.__drive.files || []).find(x => x.getName() === n);"
                + "if (f) { window.__drive.selectedFiles = [f]; window.__drive.viewFileDetails(); }"
                + "return !!f;", name);
        if (! Boolean.TRUE.equals(found))
            throw new IllegalStateException("No entry called " + name + " in " + Page.driveListing(d));
        d.waitForScript("the details of " + name,
                "document.querySelector('.pg-dialog[aria-label=\"" + name + "\"]') != null", 10_000);
        if (d.script("const " + row(d) + "; return row != null;") != Boolean.TRUE)
            throw new AssertionError("The details of " + name + " have no SHA-256: "
                    + d.script("return document.querySelector('.pg-dialog').innerText"));
    }

    static void close(WebDriver d) {
        d.script("document.querySelector('.pg-dialog .pg-dialog__close').click(); return 1;");
        d.waitForScript("the details to close", "!document.querySelector('.pg-dialog .pg-facts')", 10_000);
    }

    /** Clicks Calculate and waits for the hash. */
    static String calculate(WebDriver d, String name, long timeoutMillis) {
        click(d, "Calculate");
        try {
            Object shown = d.waitUntil("the SHA-256 of " + name, () -> d.scriptQuiet(
                    "const " + row(d) + "; const c = row && row.querySelector('.file-details__digest'); return c ? c.textContent.trim() : null;"),
                    timeoutMillis);
            return String.valueOf(shown);
        } catch (IllegalStateException e) {
            throw new IllegalStateException(e.getMessage() + "; the page then: " + state(d), e);
        }
    }

    static void click(WebDriver d, String label) {
        Object clicked = d.script("const " + row(d) + ";"
                + "const b = row && [...row.querySelectorAll('button')].find(x => x.textContent.trim() === arguments[0]);"
                + "if (b) { b.click(); return true; } return false;", label);
        if (! Boolean.TRUE.equals(clicked))
            throw new AssertionError("No " + label + " beside the SHA-256: " + hashText(d));
    }

    static String hashText(WebDriver d) {
        return String.valueOf(d.script("const " + row(d) + "; return row ? row.innerText : null;"));
    }

    /** `row = ` the SHA-256 entry of the open details, or null. */
    static String row(WebDriver d) {
        return "row = [...document.querySelectorAll('.pg-dialog .pg-facts__item')]"
                + ".find(i => i.querySelector('dt') && i.querySelector('dt').textContent.trim() === 'SHA-256')";
    }

    static void check(String what, String shown, String expected) {
        if (! expected.equals(shown))
            throw new AssertionError("The SHA-256 of " + what + " is shown as " + shown + ", sha256sum gives " + expected);
        System.out.println("  ok   " + what + ": " + shown);
    }

    /** Counts the requests the page makes, which is how it reads a file, those still waiting for
     *  their answer, and the bytes the page hashes; and keeps what it logs, for a failure to show. */
    static void watchRequests(WebDriver d) {
        d.script("if (!window.__requestsWatched) {"
                + "  window.__requestsWatched = true; window.__requests = 0; window.__inFlight = 0;"
                + "  window.__hashed = 0; window.__logs = [];"
                + "  const open = XMLHttpRequest.prototype.open;"
                + "  window.__paths = [];"
                + "  const seen = url => {"
                + "    window.__requests++;"
                + "    try { window.__paths.push(new URL(String(url), location.href).pathname.split('/').slice(-2).join('/')); } catch (e) { window.__paths.push('?'); }"
                + "  };"
                + "  XMLHttpRequest.prototype.open = function(method, url) { seen(url); return open.apply(this, arguments); };"
                + "  const send = XMLHttpRequest.prototype.send;"
                + "  XMLHttpRequest.prototype.send = function() {"
                + "    window.__inFlight++;"
                + "    this.addEventListener('loadend', () => window.__inFlight--, {once: true});"
                + "    try { return send.apply(this, arguments); } catch (e) { window.__inFlight--; throw e; }"
                + "  };"
                + "  const f = window.fetch;"
                + "  window.fetch = function() {"
                + "    seen(arguments[0] && arguments[0].url ? arguments[0].url : arguments[0]); window.__inFlight++;"
                + "    const p = f.apply(this, arguments);"
                + "    p.then(() => window.__inFlight--, () => window.__inFlight--);"
                + "    return p;"
                + "  };"
                + "  const hasher = Object.getPrototypeOf(new sha256stream([]));"
                + "  const update = hasher.update;"
                + "  hasher.update = function(data, n) {"
                + "    window.__hashed += n !== undefined ? n : data.length;"
                + "    return update.apply(this, arguments);"
                + "  };"
                + "  document.addEventListener('click', () => window.__atClick = window.__requests + ' ' + window.__hashed, true);"
                + "  for (const level of ['log', 'error']) {"
                + "    const log = console[level];"
                + "    console[level] = function() {"
                + "      try {"
                + "        window.__logs.push(Array.from(arguments).map(a => { try { return String(a); } catch (e) { return '?'; } })"
                + "            .join(' ').slice(0, 300));"
                + "        if (window.__logs.length > 40) window.__logs.shift();"
                + "      } catch (e) {}"
                + "      return log.apply(this, arguments);"
                + "    };"
                + "  }"
                + "}"
                + "return 1;");
    }

    /** The requests from one count to another, by the end of their path. */
    static Object paths(WebDriver d, long from, long to) {
        return d.script("const n = {}; for (const p of window.__paths.slice(arguments[0], arguments[1])) n[p] = (n[p] || 0) + 1;"
                + "return JSON.stringify(n);", from, to);
    }

    /** What the page shows and holds, for a failure to say. */
    static String state(WebDriver d) {
        return String.valueOf(d.scriptQuiet("const " + row(d) + ";"
                + "const dialog = document.querySelector('.pg-dialog'); const drive = window.__drive;"
                + "return JSON.stringify({"
                + "  dialog: dialog ? dialog.getAttribute('aria-label') : null,"
                + "  row: row ? row.innerText : null,"
                + "  showFileDetails: drive.showFileDetails,"
                + "  selected: drive.selectedFiles.map(f => f.getName() + (f.isWrapper ? ' (stand-in)' : '')),"
                + "  listed: (drive.files || []).map(f => f.getName() + (f.isWrapper ? ' (stand-in)' : '')),"
                + "  path: drive.getPath,"
                + "  log: (window.__logs || []).slice(-15)"
                + "});"));
    }

    static byte[] bytes(Random random, int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return b;
    }

    static Path write(Path p, byte[] b) throws IOException {
        Files.write(p, b);
        return p;
    }

    static String sha256(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[1 << 20];
        try (InputStream in = Files.newInputStream(p)) {
            for (int n; (n = in.read(buf)) > 0; )
                md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }
}
