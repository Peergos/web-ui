import java.nio.file.*;

/** A browser file read from past 2 GiB and past 4 GiB, as resuming an upload does.
 *
 *  The offset comes from GWT as two signed 32-bit halves. Taken as the low half alone, an
 *  offset past 2 GiB went negative and one past 4 GiB lost its high half, so a big file's
 *  interrupted upload, resumed, stored bytes from the wrong place and said nothing. The files
 *  here are built from one 64 MiB part, so nothing that big is held.
 *
 *  Usage: java -cp ../server/Peergos.jar FileReaderSeekTest.java [engine] [url]
 */
public class FileReaderSeekTest {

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
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-seek-"), headless)) {
            d.navigate(url.endsWith("/") ? url : url + "/");
            d.waitForScript("the app", "typeof browserio !== 'undefined' && typeof peergos !== 'undefined'"
                    + " && !!peergos.shared && !!document.querySelector('input[name=username]')", 120_000);
            // 8 bytes after n parts, read from where they start, the offset split as GWT splits a long
            d.script("window.__seek = null; const part = new Blob([new Uint8Array(64 * 1024 * 1024)]);"
                    + " const after = n => { const parts = []; for (let i = 0; i < n; i++) parts.push(part);"
                    + "   parts.push(new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8]));"
                    + "   const r = new browserio.JSFileReader(new Blob(parts)), res = peergos.shared.util.Serialize.newByteArray(8);"
                    + "   const off = n * 64 * 1024 * 1024;"
                    + "   return new Promise(ok => r.seek(Math.floor(off / 4294967296), off | 0).thenCompose(() => r.readIntoArray(res, 0, 8))"
                    + "     .thenApply(() => ok(off + ': ' + Array.from(res).join(','))).exceptionally(e => ok(off + ': failed ' + e))); };"
                    + " Promise.all([after(33), after(65)]).then(v => window.__seek = v.join(' | ')).catch(e => window.__seek = 'error ' + e);"
                    + " return 1;");
            d.waitForScript("the reads", "window.__seek !== null", 120_000);
            String got = String.valueOf(d.script("return window.__seek"));
            String want = (33L << 26) + ": 1,2,3,4,5,6,7,8 | " + (65L << 26) + ": 1,2,3,4,5,6,7,8";
            if (! got.equals(want))
                throw new AssertionError("Reading a file past 2 GiB and past 4 GiB: wanted " + want + ", got " + got);
            System.out.println("  ok   a file reads from past 2 GiB and past 4 GiB");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }
}
