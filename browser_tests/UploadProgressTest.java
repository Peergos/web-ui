import java.nio.file.*;
import java.util.*;

/** The percentage of a folder upload moves with its bytes, also while one big file is going up.
 *
 *  The core uploads a batch's folders one after another, so when a folder holding a big file
 *  comes before folders of small ones, most of the upload is spent on its first file. The bar
 *  was held to the share of files through, (current + 1) / total, so it sat at 0% for as long
 *  as that file took - minutes for a file of a few GiB - and the upload looked stopped.
 *
 *  The test hands the drive a folder with one big file at its top and small files in a
 *  subfolder, as the directory picker would, and watches the toast's percentage throughout:
 *  it has to move while the big file goes up, never go back, and reach 100%. Then every file
 *  has to be in the drive.
 *
 *  Usage: java -cp ../server/Peergos.jar UploadProgressTest.java [engine] [url]
 */
public class UploadProgressTest {
    static Fixtures.Account me;

    static final int BIG = Integer.getInteger("upload.big", 96 * 1024 * 1024);
    static final int SMALL_FILES = 19;
    // the big file is nearly all of the bytes, so while it is going up the bar has to pass this;
    // held to the count it cannot pass 1 / (SMALL_FILES + 1), 5%
    static final int MOVED_AT_LEAST = 25;
    // what the client holds back before sending, bufferSize in NetworkAccess.buildBuffered
    static final int WRITE_BUFFER = 20 * 1024 * 1024;
    // part way through the big file: past its first flush, and short of its end by more than
    // the writes held back and a chunk
    static final int FROM_MIB = BIG / 5 >> 20, TO_MIB = (BIG - WRITE_BUFFER - 12 * 1024 * 1024) >> 20;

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

        String folder = "progress-" + System.currentTimeMillis();
        int files = SMALL_FILES + 1;
        Path downloads = Temp.directory("peergos-upload-progress-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);

            // The toast's title can't say which file is going up: its updates are queued and can
            // land after later files are through. The bytes the page has sent can, give or take
            // the writes it holds back (up to WRITE_BUFFER) before sending them: the big file goes
            // first, so until what has been sent is that much short of its size, it is still going
            // up. The percentage is kept with the bytes sent by then, each time it changes and
            // every quarter of a second in between.
            d.script("window.__sent = 0;"
                    + "const send = XMLHttpRequest.prototype.send;"
                    + "XMLHttpRequest.prototype.send = function(body) {"
                    + "  if (body instanceof FormData) { for (const [k, v] of body.entries()) window.__sent += v.size || 0; }"
                    + "  else if (body != null) window.__sent += body.byteLength || body.size || 0;"
                    + "  return send.apply(this, arguments); };"
                    + "window.__seen = []; window.__tick = 0;"
                    + "window.__watch = setInterval(() => {"
                    + "  const p = document.querySelector('.app-progressbar .progress__pct');"
                    + "  if (p == null) return;"
                    + "  const pct = parseInt(p.innerText);"
                    + "  const last = window.__seen[window.__seen.length - 1];"
                    + "  if (last == null || last[0] != pct || ++window.__tick % 10 == 0) window.__seen.push([pct, window.__sent]);"
                    + "}, 25); return 1;");

            System.out.println("uploading " + folder + ": " + (BIG >> 20) + " MiB at the top, "
                    + SMALL_FILES + " small files in a subfolder");
            handOverFolder(d, folder);

            Page.waitForInDrive(d, folder, 300_000);
            List<String> small = new ArrayList<>();
            for (int i = 1; i <= SMALL_FILES; i++)
                small.add(String.format("s%02d.txt", i));
            Fixtures.awaitListing(jar, url, me.name(), me.password(), folder, 300_000, "big.bin", "small");
            Fixtures.awaitListing(jar, url, me.name(), me.password(), folder + "/small", 300_000,
                    small.toArray(new String[0]));
            System.out.println("  ok   all " + files + " files are in the drive");
            try {
                d.waitForScript("the progress toast to go", "!document.querySelector('.app-progressbar')", 60_000);
            } catch (RuntimeException e) {
                throw new AssertionError("The progress toast is still up after the upload: " + Page.inFlight(d));
            }
            if (Page.errorShown(d))
                throw new AssertionError("The upload reported an error: " + Page.errorText(d));

            Object raw = d.script("clearInterval(window.__watch);"
                    + "return window.__seen.map(s => s[0] + ' ' + s[1]);");
            List<int[]> seen = new ArrayList<>();
            for (Object o : (List<?>) raw) {
                String[] parts = String.valueOf(o).split(" ");
                seen.add(new int[] {Integer.parseInt(parts[0]), (int) (Long.parseLong(parts[1]) >> 20)});
            }
            StringBuilder trace = new StringBuilder();
            for (int[] s : seen)
                trace.append(trace.length() == 0 ? "" : ", ").append(s[0]).append("% at ").append(s[1]).append(" MiB");
            System.out.println("  percentage shown, with the MiB sent by then: " + trace);

            int from = FROM_MIB, to = TO_MIB;
            int midway = -1, last = -1;
            for (int[] s : seen) {
                if (s[0] < last)
                    throw new AssertionError("The percentage went back from " + last + "% to " + s[0] + "%: " + trace);
                last = s[0];
                if (s[1] >= from && s[1] <= to)
                    midway = Math.max(midway, s[0]);
            }
            if (last != 100)
                throw new AssertionError("The bar never reached 100%: " + trace);
            if (midway < 0)
                throw new AssertionError("No percentage was seen while " + from + " to " + to
                        + " MiB of the big file were going up: " + trace);
            if (midway < MOVED_AT_LEAST)
                throw new AssertionError("While the big file was going up the bar got no further than "
                        + midway + "%, though that file is nearly all of the upload");
            System.out.println("  ok   the bar reached " + midway + "% while the big file was going up,"
                    + " never went back, and reached 100%");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** The flat list the directory picker hands over, the big file first as a picker lists the
     *  top of a folder before its subfolders. */
    private static void handOverFolder(WebDriver d, String folder) {
        d.script("const dir = arguments[0], big = arguments[1], n = arguments[2];"
                + "function pattern(len) { const a = new Uint8Array(len);"
                + "  for (let i = 0; i < len; i++) a[i] = (i * 31 + 7) & 0xff; return a; }"
                + "function mk(relPath, data) {"
                + "  const parts = relPath.split('/');"
                + "  const f = new File([data], parts[parts.length - 1]);"
                + "  Object.defineProperty(f, 'webkitRelativePath', {value: relPath});"
                + "  return f;"
                + "}"
                + "const files = [mk(dir + '/big.bin', pattern(big))];"
                + "for (let i = 1; i <= n; i++)"
                + "  files.push(mk(dir + '/small/s' + String(i).padStart(2, '0') + '.txt', pattern(1000 + i)));"
                + "window.__drive.uploadFiles({target: {files: files}});"
                + "return 1;", folder, BIG, SMALL_FILES);
    }
}
