import java.io.RandomAccessFile;
import java.nio.file.*;
import java.util.*;

/** Cancels an upload while its file is still being read, before any of it is sent.
 *
 *  Before an upload sends anything, every file is read and hashed, in sections handed to
 *  workers. The cancel used to be heard only between files, so the toast said the upload was
 *  cancelled while the page went on reading and hashing the rest of a big file - for a file of
 *  a few GiB on a slow disk or a phone, minutes of disk and CPU for nothing.
 *
 *  The test counts the sections the page hands its hashing workers. It picks a big file,
 *  cancels once the reading is under way, and checks that no more sections are handed over, that the cancel is not reported as a file that could not be read, and that a later
 *  upload still works. It does this with the SHA-256 sections new files use now, and again
 *  with the BLAKE3 ones of 4 MiB chunks, which go through the same kind of reader.
 *
 *  Usage: java [-Dhash=sha256|blake3] -cp ../server/Peergos.jar CancelWhileReadingTest.java [engine] [url]
 */
public class CancelWhileReadingTest {
    static Fixtures.Account me;

    // a sparse file, so the disk holds next to nothing; within the test server's 4 GiB quota
    static final long SIZE = Long.getLong("upload.size", 3L * 1024 * 1024 * 1024);
    // sections handed over before cancelling: the reading is well under way
    static final int CANCEL_AFTER = 20;
    // no section handed over for this long: the reading has stopped
    static final int QUIET_MILLIS = 3_000;
    // sha256, blake3 or both
    static final String HASH = System.getProperty("hash", "both");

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
        // a file of a few GiB has to come from disk: made in the page, it would all be in memory
        if (! Page.canDriveFilePicker(engine)) {
            System.out.println("SKIP this driver cannot hand the drive a file from disk");
            return;
        }
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);

        Path dir = Temp.directory("peergos-cancel-reading-");
        Path downloads = Temp.directory("peergos-cancel-reading-dl-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            watch(d);

            if (! HASH.equals("blake3"))
                cancelWhileReading(d, dir, "SHA-256", false);
            if (! HASH.equals("sha256"))
                cancelWhileReading(d, dir, "BLAKE3", true);

            List<String> root = Fixtures.listing(jar, url, me.name(), me.password());
            for (String name : root)
                if (name.startsWith("reading-"))
                    throw new AssertionError("A cancelled file is in the drive: " + root);
            System.out.println("  ok   neither cancelled file is in the drive");

            // and the page can still upload
            String next = "after-cancel-" + System.currentTimeMillis() + ".bin";
            Path nextSource = Fixtures.patternFile(next, 6 * 1024 * 1024);
            d.sendKeys(d.find("#uploadFileInput"), nextSource.toAbsolutePath().toString());
            Page.waitForInDrive(d, next, 300_000);
            Fixtures.awaitListing(jar, url, me.name(), me.password(), null, 120_000, next);
            System.out.println("  ok   a later upload lands");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    static void cancelWhileReading(WebDriver d, Path dir, String hash, boolean blake3) throws Exception {
        String name = "reading-" + hash.toLowerCase().replace("-", "") + "-" + System.currentTimeMillis() + ".bin";
        Path source = dir.resolve(name);
        try (RandomAccessFile f = new RandomAccessFile(source.toFile(), "rw")) {
            f.setLength(SIZE);
        }
        // the chunk size new files get decides the hash: 4 MiB chunks are hashed with BLAKE3
        if (blake3)
            d.script("const p = window.peergos.shared.user.fs.FileProperties;"
                    + "window.__chunkSize = p.chunkSizeForNewFiles;"
                    + "p.chunkSizeForNewFiles = () => 4 * 1024 * 1024; return 1;");
        long sections = (SIZE + chunk(blake3) - 1) / chunk(blake3);
        try {
            System.out.println("picking " + name + ", " + (SIZE >> 20) + " MiB, hashed with " + hash);
            d.script("window.__sections = 0; window.__blake3Sections = 0; window.__lastSectionAt = 0;"
                    + " window.__atCancel = null; window.__cancelWhen = " + CANCEL_AFTER + "; return 1;");
            d.sendKeys(d.find("#uploadFileInput"), source.toAbsolutePath().toString());
            // the page cancels, as the sections are handed over: a slow runner's driver polls past most of the file
            d.waitForScript("the file to be part way through reading, and cancelled", "window.__atCancel != null", 120_000);
            Object atCancel = d.script("return window.__atCancel");
            System.out.println("  cancelled after " + atCancel + " of the file's " + sections + " sections had been handed over");
            // with most of the file still to read, a reading that went on would show
            if (((Number) atCancel).longValue() > sections / 2)
                throw new IllegalStateException("The cancel came too late to tell whether the reading stops: after "
                        + atCancel + " of " + sections + " sections");
            d.waitForScript("the cancelled message", "[...document.querySelectorAll('.Vue-Toastification__toast')]"
                    + ".some(t => !t.dataset.before && t.innerText.includes('Upload cancelled'))", 30_000);
            d.waitForScript("the reading to stop",
                    "Date.now() - Math.max(window.__lastSectionAt, window.__cancelAt) > " + QUIET_MILLIS, 300_000);
            long more = ((Number) d.script("return window.__sections - window.__atCancel")).longValue();
            double seconds = more == 0 ? 0 :
                    ((Number) d.script("return (window.__lastSectionAt - window.__cancelAt) / 1000")).doubleValue();
            long mib = more * (chunk(blake3) >> 20);
            System.out.println("  after the cancel " + more + " more sections were handed over, "
                    + mib + " MiB, for " + seconds + " s");
            // a section already asked for was counted before the cancel
            if (more > 0)
                throw new AssertionError("The file was still read and hashed after the cancel: " + more
                        + " more sections, " + mib + " MiB, for " + seconds + " s");
            System.out.println("  ok   the reading stopped at the cancel");
            long blake3Sections = ((Number) d.script("return window.__blake3Sections")).longValue();
            long all = ((Number) d.script("return window.__sections")).longValue();
            if (blake3Sections != (blake3 ? all : 0))
                throw new IllegalStateException(blake3Sections + " of the " + all + " sections were hashed with BLAKE3, "
                        + "where this part of the test is for " + hash);

            if (Page.errorShown(d))
                throw new AssertionError("A cancel was reported as an error: " + Page.errorText(d));
            Object unreadable = d.script("return [...document.querySelectorAll('.Vue-Toastification__toast')]"
                    + ".map(t => t.innerText).find(t => t.includes('could not be read')) || null");
            if (unreadable != null)
                throw new AssertionError("The cancelled file was reported as one that could not be read: " + unreadable);
            System.out.println("  ok   no error, and the file is not said to be unreadable");
            d.waitForScript("the progress toast to go", "!document.querySelector('.app-progressbar')", 10_000);
        } finally {
            if (blake3)
                d.script("window.peergos.shared.user.fs.FileProperties.chunkSizeForNewFiles = window.__chunkSize; return 1;");
            Files.deleteIfExists(source);
        }
    }

    static long chunk(boolean blake3) {
        return (blake3 ? 4 : 5) * 1024 * 1024;
    }

    /** Counts the file sections the page hands its hashing workers, SHA-256 and BLAKE3 alike. */
    static void watch(WebDriver d) {
        d.script("if (!window.__sectionsWatched) {"
                + "  window.__sectionsWatched = true;"
                + "  const post = Worker.prototype.postMessage;"
                + "  Worker.prototype.postMessage = function(msg) {"
                + "    if (msg != null && typeof msg === 'object' && 'file' in msg && 'end' in msg) {"
                + "      window.__sections++; window.__lastSectionAt = Date.now();"
                + "      if ('chainingValue' in msg) window.__blake3Sections++;"
                + "      if (window.__cancelWhen && window.__sections >= window.__cancelWhen && document.querySelector('.progress__cancel')) {"
                + "        window.__cancelWhen = 0;"
                + "        setTimeout(() => {"
                // the last cancel's message may still be up, as a toast's time stops while the window has no focus
                + "          document.querySelectorAll('.Vue-Toastification__toast').forEach(t => t.dataset.before = '1');"
                + "          window.__atCancel = window.__sections; window.__cancelAt = Date.now();"
                + "          document.querySelector('.progress__cancel').click();"
                + "        });"
                + "      }"
                + "    }"
                + "    return post.apply(this, arguments);"
                + "  };"
                + "}"
                + "return 1;");
    }
}
