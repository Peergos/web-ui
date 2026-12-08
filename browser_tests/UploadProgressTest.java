import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** An upload's toast follows the upload: its percentage moves with the bytes, also while one big
 *  file is going up, and its "[n/total]" count is the one that goes with the percentage beside it.
 *
 *  The core uploads a batch's folders one after another, so when a folder holding a big file
 *  comes before folders of small ones, most of the upload is spent on its first file. The bar
 *  was held to the share of files through, (current + 1) / total, so it sat at 0% for as long
 *  as that file took - minutes for a file of a few GiB - and the upload looked stopped.
 *
 *  The toast's updates are queued and drawn one after another. Each one used to carry the title
 *  of the moment it was queued, while its percentage was read when it was drawn, so with small
 *  files going up faster than the toast drew them it showed an old count beside the current
 *  percentage - "[8/20]" at 100% - and the count jumped back whenever the once-a-second refresh,
 *  which shows the latest, came between them.
 *
 *  The test makes two uploads, each handed over as the directory picker would:
 *  - a folder with one big file at its top and small files in a subfolder: the percentage has
 *    to move while the big file goes up;
 *  - a folder of many small files, whose updates come faster than the toast draws them.
 *  In both, the percentage never goes back and reaches 100%, the count never goes back, the
 *  toast reads 100% only beside the full count, a counted title never comes back after the
 *  last word ("Completing upload..."), and every file is in the drive.
 *
 *  Usage: java -cp ../server/Peergos.jar UploadProgressTest.java [engine] [url]
 */
public class UploadProgressTest {
    static Fixtures.Account me;

    static final int BIG = Integer.getInteger("upload.big", 96 * 1024 * 1024);
    static final int SMALL_FILES = 19;
    // the second upload: enough small files that their updates come faster than the toast draws
    static final int MANY_FILES = Integer.getInteger("upload.many", 80);
    // the big file is nearly all of the bytes, so while it is going up the bar has to pass this;
    // held to the count it cannot pass 1 / (SMALL_FILES + 1), 5%
    static final int MOVED_AT_LEAST = 25;
    // what the client holds back before sending, bufferSize in NetworkAccess.buildBuffered
    static final int WRITE_BUFFER = 20 * 1024 * 1024;
    // part way through the big file: past its first flush, and short of its end by more than
    // the writes held back and a chunk
    static final int FROM_MIB = BIG / 5 >> 20, TO_MIB = (BIG - WRITE_BUFFER - 12 * 1024 * 1024) >> 20;
    static final Pattern COUNT = Pattern.compile("^\\[(\\d+)/(\\d+)\\]");

    record Seen(int pct, int sentMiB, String title) {}

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    public static void run(String[] args) throws Exception {
        if (TO_MIB <= FROM_MIB)
            throw new IllegalArgumentException("upload.big is too small to watch the big file part way: "
                    + (BIG >> 20) + " MiB, it needs at least 48");
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);

        Path downloads = Temp.directory("peergos-upload-progress-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);

            // 1. a big file first
            String folder = "progress-" + System.currentTimeMillis();
            int files = SMALL_FILES + 1;
            System.out.println("uploading " + folder + ": " + (BIG >> 20) + " MiB at the top, "
                    + SMALL_FILES + " small files in a subfolder");
            watch(d);
            handOver(d, folder, BIG, "small/", SMALL_FILES);
            awaitUpload(d, jar, url, folder, "small", SMALL_FILES);
            Fixtures.awaitListing(jar, url, me.name(), me.password(), folder, 300_000, "big.bin", "small");
            System.out.println("  ok   all " + files + " files are in the drive");
            List<Seen> seen = seen(d);
            StringBuilder trace = new StringBuilder();
            for (Seen s : seen)
                trace.append(trace.length() == 0 ? "" : ", ").append(s.pct()).append("% at ").append(s.sentMiB()).append(" MiB");
            System.out.println("  percentage shown, with the MiB sent by then: " + trace);

            int midway = -1;
            for (Seen s : seen)
                if (s.sentMiB() >= FROM_MIB && s.sentMiB() <= TO_MIB)
                    midway = Math.max(midway, s.pct());
            if (midway < 0)
                throw new AssertionError("No percentage was seen while " + FROM_MIB + " to " + TO_MIB
                        + " MiB of the big file were going up: " + trace);
            if (midway < MOVED_AT_LEAST)
                throw new AssertionError("While the big file was going up the bar got no further than "
                        + midway + "%, though that file is nearly all of the upload");
            System.out.println("  ok   the bar reached " + midway + "% while the big file was going up");
            checkToast(seen, files);

            // 2. many small files
            String many = "many-" + System.currentTimeMillis();
            System.out.println("uploading " + many + ": " + MANY_FILES + " small files");
            watch(d);
            handOver(d, many, 0, "", MANY_FILES);
            awaitUpload(d, jar, url, many, null, MANY_FILES);
            System.out.println("  ok   all " + MANY_FILES + " files are in the drive");
            checkToast(seen(d), MANY_FILES);
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** Keeps every change of the toast's percentage or title, and every quarter of a second in
     *  between, each with the bytes the page had sent by then.
     *
     *  The title can't say which file is going up: that is what is being tested. The bytes sent
     *  can, give or take the writes the client holds back (up to WRITE_BUFFER) before sending
     *  them: the big file goes first, so until what has been sent is that much short of its
     *  size, it is still going up. */
    static void watch(WebDriver d) {
        d.script("if (window.__seen == null) {"
                + "  const send = XMLHttpRequest.prototype.send;"
                + "  XMLHttpRequest.prototype.send = function(body) {"
                + "    if (body instanceof FormData) { for (const [k, v] of body.entries()) window.__sent += v.size || 0; }"
                + "    else if (body != null) window.__sent += body.byteLength || body.size || 0;"
                + "    return send.apply(this, arguments); };"
                + "  const record = force => {"
                + "    const p = document.querySelector('.app-progressbar .progress__pct');"
                + "    const t = document.querySelector('.app-progressbar .progress__title');"
                + "    if (p == null || t == null) return;"
                + "    const s = [parseInt(p.innerText), window.__sent, t.innerText.trim()];"
                + "    const last = window.__seen[window.__seen.length - 1];"
                + "    if (force || last == null || last[0] != s[0] || last[2] != s[2]) window.__seen.push(s); };"
                + "  new MutationObserver(() => record(false)).observe(document.body,"
                + "    {subtree: true, childList: true, characterData: true});"
                + "  let tick = 0;"
                + "  setInterval(() => record(++tick % 10 == 0), 25);"
                + "}"
                + "window.__sent = 0; window.__seen = []; return 1;");
    }

    static List<Seen> seen(WebDriver d) {
        Object raw = d.script("return window.__seen.map(s => s[0] + ' ' + s[1] + ' ' + s[2]);");
        List<Seen> seen = new ArrayList<>();
        for (Object o : (List<?>) raw) {
            String[] parts = String.valueOf(o).split(" ", 3);
            seen.add(new Seen(Integer.parseInt(parts[0]), (int) (Long.parseLong(parts[1]) >> 20), parts[2]));
        }
        return seen;
    }

    /** The percentage never goes back and reaches 100%; the count never goes back; and 100% is
     *  shown only beside the full count. */
    static void checkToast(List<Seen> seen, int files) {
        StringBuilder titles = new StringBuilder();
        String lastTitle = null;
        for (Seen s : seen) {
            if (! s.title().equals(lastTitle))
                titles.append(titles.length() == 0 ? "" : ", ").append(s.pct()).append("% ").append(s.title());
            lastTitle = s.title();
        }
        int lastPct = -1, lastCount = -1;
        String done = null;
        for (Seen s : seen) {
            if (s.pct() < lastPct)
                throw new AssertionError("The percentage went back from " + lastPct + "% to " + s.pct() + "%: " + titles);
            lastPct = s.pct();
            Matcher m = COUNT.matcher(s.title());
            if (! m.find()) {
                // once counting, a title without a count is the last word
                if (lastCount >= 0)
                    done = s.title();
                continue;
            }
            if (done != null)
                throw new AssertionError("The toast went back from \"" + done + "\" to \"" + s.title() + "\": " + titles);
            int count = Integer.parseInt(m.group(1));
            if (count < lastCount)
                throw new AssertionError("The count went back from [" + lastCount + "/" + files + "] to \""
                        + s.title() + "\": " + titles);
            lastCount = count;
            if (s.pct() >= 100 && count < files)
                throw new AssertionError("The toast read 100% beside \"" + s.title() + "\": " + titles);
        }
        if (lastPct != 100)
            throw new AssertionError("The bar never reached 100%: " + titles);
        System.out.println("  toast: " + titles);
        System.out.println("  ok   the percentage and the count never went back, 100% came with ["
                + files + "/" + files + "], and the last word stayed");
    }

    /** Waits for every file to be in the drive and the toast to have gone, with no error. */
    static void awaitUpload(WebDriver d, Path jar, String url, String folder, String sub, int small) {
        Page.waitForInDrive(d, folder, 300_000);
        List<String> names = new ArrayList<>();
        for (int i = 1; i <= small; i++)
            names.add(String.format("s%02d.txt", i));
        Fixtures.awaitListing(jar, url, me.name(), me.password(), sub == null ? folder : folder + "/" + sub,
                300_000, names.toArray(new String[0]));
        try {
            d.waitForScript("the progress toast to go", "!document.querySelector('.app-progressbar')", 60_000);
        } catch (RuntimeException e) {
            throw new AssertionError("The progress toast is still up after the upload: " + Page.inFlight(d));
        }
        if (Page.errorShown(d))
            throw new AssertionError("The upload reported an error: " + Page.errorText(d));
    }

    /** The flat list the directory picker hands over: the big file first, if there is one, as a
     *  picker lists the top of a folder before its subfolders, then the small files. */
    static void handOver(WebDriver d, String folder, int big, String sub, int small) {
        d.script("const dir = arguments[0], big = arguments[1], sub = arguments[2], n = arguments[3];"
                + "function pattern(len) { const a = new Uint8Array(len);"
                + "  for (let i = 0; i < len; i++) a[i] = (i * 31 + 7) & 0xff; return a; }"
                + "function mk(relPath, data) {"
                + "  const parts = relPath.split('/');"
                + "  const f = new File([data], parts[parts.length - 1]);"
                + "  Object.defineProperty(f, 'webkitRelativePath', {value: relPath});"
                + "  return f;"
                + "}"
                + "const files = big > 0 ? [mk(dir + '/big.bin', pattern(big))] : [];"
                + "for (let i = 1; i <= n; i++)"
                + "  files.push(mk(dir + '/' + sub + 's' + String(i).padStart(2, '0') + '.txt', pattern(1000 + i)));"
                + "window.__drive.uploadFiles({target: {files: files}});"
                + "return 1;", folder, big, sub, small);
    }
}
