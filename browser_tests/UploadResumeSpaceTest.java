import java.nio.file.*;

/** An upload cut off part way, by the page going away, resumes when the same file is uploaded to the
 *  same place again, and what it stored is already counted in the space used. So with less space free
 *  than the whole file but enough for the rest of it, the upload has to go ahead rather than be refused
 *  for want of space, and finish the file from where it stopped: byte for byte, with nothing of the
 *  first attempt left over in the space used.
 *
 *  Usage: java -cp ../server/Peergos.jar UploadResumeSpaceTest.java [engine] [url]
 */
public class UploadResumeSpaceTest {

    static final int SIZE = 60 * 1024 * 1024;

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    static void signIn(WebDriver d, String url, Fixtures.Account me) {
        d.navigate(url + "/");
        d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
        Page.login(d, me.name(), me.password());
        Page.gotoDrive(d);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");

        Server own = given == null ? Server.start(serverDir) : null;
        String upstream = own != null ? own.url() : given;
        Fixtures.Account me = Fixtures.account(upstream);
        Proxy proxy = new Proxy(0, java.net.URI.create(upstream));
        proxy.start();
        String url = "http://localhost:" + proxy.port();

        String name = "resumed-" + System.currentTimeMillis() + ".bin";
        Path source = Fixtures.patternFile(name, SIZE);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-resume-space-"), headless)) {
            signIn(d, url, me);
            long before = CancelUploadTest.usage(d);

            // slow enough to leave the page while the file is part way up
            proxy.configure(150, 0, 0);
            CancelUploadTest.upload(d, engine, source, name, SIZE);
            // part way by what the server holds: the bar also counts hashing and what is buffered
            d.waitUntil("a part of the file to be stored", () -> CancelUploadTest.usage(d) - before >= 15 * 1024 * 1024 ? true : null, 300_000);
            d.navigate("about:blank");
            proxy.configure(0, 0, 0);

            signIn(d, url, me);
            long used = CancelUploadTest.usage(d);
            long stored = used - before;
            if (stored < 10 * 1024 * 1024)
                throw new IllegalStateException("Too little of the file was stored to test with: " + stored);
            // less free than the whole file, more than the rest of it
            long quota = used + SIZE - stored / 2;
            d.script("const vm = window.__drive;"
                    + "vm.context.getQuota = () => peergos.shared.util.Futures.of(arguments[0]);"
                    + "vm.$store.commit('SET_QUOTA', arguments[0]); vm.$store.commit('SET_USAGE', arguments[1]); return 1;", quota, used);
            System.out.println("  stored " + stored + " of " + SIZE + ", free " + (quota - used));

            CancelUploadTest.upload(d, engine, source, name, SIZE);
            Object end = d.waitUntil("the upload to finish or be refused", () -> d.scriptQuiet(
                    "if ([...document.querySelectorAll('.Vue-Toastification__toast')].some(t => t.innerText.includes('exceeds available space')))"
                            + "  return 'refused for want of space';"
                            + "return window.__drive.sortedFiles.some(f => f.getFileProperties().name === arguments[0]) ? 'listed' : null;", name), 300_000);
            if (! "listed".equals(end))
                throw new AssertionError("An upload that resumes needs only the rest of its file, but it was " + end);
            System.out.println("  ok   with room for the rest of the file, the upload goes ahead");

            Path back = Temp.directory("peergos-resume-space-back-").resolve(name);
            Fixtures.download(jar, upstream, me.name(), me.password(), name, back);
            if (Files.mismatch(source, back) != -1)
                throw new AssertionError("The resumed upload's bytes differ from the file's");
            long after = CancelUploadTest.usage(d);
            // a fresh start would have left the first attempt's chunks behind as well
            if (after - before > SIZE + stored / 2)
                throw new AssertionError("The upload started again rather than resuming: " + (after - before)
                        + " used for a file of " + SIZE + ", of which " + stored + " was stored already");
            System.out.println("  ok   it resumed: the file reads back byte for byte, and only once in the space used");
            System.out.println("PASS");
        } finally {
            proxy.stop();
            if (own != null)
                own.close();
        }
    }
}
