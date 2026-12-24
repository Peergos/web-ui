import java.io.RandomAccessFile;
import java.nio.file.*;
import java.util.*;

/** Uploads two files of which one can no longer be read - gone from the disk after it was picked, as
 *  a temporary or syncing file in a large folder can be - and checks the upload still finishes and
 *  says so.
 *
 *  Every file is hashed before any is uploaded, and one that failed to read stopped that chain
 *  with nothing reported: no file was uploaded and the transfer just stood still, which is how a
 *  large folder upload "stopped after analysis without warning".
 *
 *  Then the same with two gone after they were hashed, which stopped the upload at the first of
 *  them, with none of the files behind it sent. And one cut shorter meanwhile, which Firefox and
 *  WebKit read without a word, and which was stored at its old length, ending in zeros.
 *
 *  Last, a picture gone between its last byte and its thumbnail: nothing ended that upload, and
 *  nothing else could be written behind it.
 *
 *  Usage: java -cp ../server/Peergos.jar UploadUnreadableFileTest.java [engine] [url]
 */
public class UploadUnreadableFileTest {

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
        if (! Page.canDriveFilePicker(engine)) {
            System.out.println("SKIP this driver cannot hand the drive a file from disk");
            return;
        }
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        Fixtures.Account me = Fixtures.account(url);
        // the larger is read second, as an upload reads its files smallest first: well after the delete
        Path readable = Fixtures.patternFile("readable.bin", 16 * 1024 * 1024);
        Path gone = Temp.directory("peergos-unreadable-").resolve("gone.txt");
        Files.write(gone, new byte[17 * 1024 * 1024]);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-unreadable-dl-"), headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);

            // the drive hears of the files only once one is gone: gone after its hash is read, it fails the whole upload.
            // Their sizes are read before that, as Chromium has a file already gone as an empty one
            d.script("document.addEventListener('change', e => { [...e.target.files].forEach(f => f.size);"
                    + " e.stopImmediatePropagation(); }, {capture: true, once: true});");
            d.sendKeys(d.find("#uploadFileInput"), readable.toAbsolutePath() + "\n" + gone.toAbsolutePath());
            Files.delete(gone);
            d.script("document.querySelector('#uploadFileInput').dispatchEvent(new Event('change'));");

            try {
                Fixtures.awaitListing(jar, url, me.name(), me.password(), null, 120_000, "readable.bin");
            } catch (Exception | AssertionError e) {
                throw new AssertionError("The file that could be read was not uploaded within two minutes; "
                        + state(d));
            }
            System.out.println("  ok   the file that could be read was uploaded");
            d.waitForScript("word of the file that could not be read",
                    "[...document.querySelectorAll('.Vue-Toastification__toast--error')].some(t => t.innerText.includes('gone.txt'))", 30_000);
            System.out.println("  ok   the upload says which file it could not read: " + toasts(d));

            goneOnceHashed(d, jar, url, me);
            goneBeforeItsThumbnail(d, jar, url, me);
            System.out.println("PASS");
        } catch (IllegalStateException e) {
            throw new AssertionError(e.getMessage());
        } finally {
            if (own != null)
                own.close();
        }
    }

    private static void goneOnceHashed(WebDriver d, Path jar, String url, Fixtures.Account me) throws Exception {
        d.script("document.querySelectorAll('.Vue-Toastification__toast--error').forEach(t => t.click());");
        Path dir = Temp.directory("peergos-unreadable-");
        Map<String, Integer> sizes = new LinkedHashMap<>();
        sizes.put("small.txt", 3_000);
        sizes.put("small-gone.txt", 5_000);
        sizes.put("middle.bin", 6 * 1024 * 1024);
        sizes.put("large-gone.bin", 7 * 1024 * 1024);
        sizes.put("shorter-gone.bin", 8 * 1024 * 1024);
        sizes.put("last.bin", 9 * 1024 * 1024);
        for (String name : sizes.keySet())
            Files.copy(Fixtures.patternFile(name, sizes.get(name)), dir.resolve(name));
        // one of them replaces a file already there
        Path old = Temp.directory("peergos-unreadable-old-").resolve("small.txt");
        Files.writeString(old, "before");
        d.sendKeys(d.find("#uploadFileInput"), old.toAbsolutePath().toString());
        Page.waitForInDrive(d, "small.txt", 60_000);
        d.waitForScript("the first upload to end", "! document.querySelector('.app-progressbar')", 60_000);
        // every file is hashed before the first is sent, and there it waits until the two are gone
        d.script("const vm = window.__drive, send = vm.bulkUpload;"
                + "vm.bulkUpload = params => { vm.bulkUpload = send; window.__send = () => send(params); return {thenApply: () => {}}; };");
        d.sendKeys(d.find("#uploadFileInput"), String.join("\n", sizes.keySet().stream()
                .map(name -> dir.resolve(name).toAbsolutePath().toString()).toArray(String[]::new)));
        d.waitForScript("the files hashed", "window.__send", 60_000);
        Files.delete(dir.resolve("small-gone.txt"));
        Files.delete(dir.resolve("large-gone.bin"));
        try (RandomAccessFile shorter = new RandomAccessFile(dir.resolve("shorter-gone.bin").toFile(), "rw")) {
            shorter.setLength(6 * 1024 * 1024);
        }
        d.script("window.__send();");
        d.waitForScript("the question whether to replace", "window.__drive.showReplace", 60_000);
        d.script("window.__drive.replace_consumer_func(false);");

        d.waitForScript("an end to the upload",
                "window.__drive.showError || (! document.querySelector('.app-progressbar')"
                + " && [...document.querySelectorAll('.Vue-Toastification__toast--error')].some(t => t.innerText.includes('large-gone.bin')))", 120_000);
        if (Boolean.TRUE.equals(d.scriptQuiet("return window.__drive.showError")))
            throw new AssertionError("Files gone once hashed stopped the upload; " + state(d));
        String said = toasts(d);
        if (! said.contains("small-gone.txt") || ! said.contains("large-gone.bin") || ! said.contains("shorter-gone.bin"))
            throw new AssertionError("The upload does not say which files it left out; " + state(d));
        Fixtures.awaitListing(jar, url, me.name(), me.password(), null, 30_000, "small.txt", "middle.bin", "last.bin");
        List<String> there = Fixtures.listing(jar, url, me.name(), me.password());
        if (there.stream().anyMatch(name -> name.contains("-gone")))
            throw new AssertionError("A file that was left out is in the drive: " + there);
        for (String name : List.of("small.txt", "middle.bin", "last.bin")) {
            Path back = Temp.directory("peergos-unreadable-back-").resolve(name);
            Fixtures.download(jar, url, me.name(), me.password(), name, back);
            if (! Downloads.sha256(back).equals(Downloads.sha256(dir.resolve(name))))
                throw new AssertionError(name + " is not what was uploaded");
        }
        System.out.println("  ok   files gone once hashed are left out and the rest is uploaded: " + said);
    }

    private static void goneBeforeItsThumbnail(WebDriver d, Path jar, String url, Fixtures.Account me) throws Exception {
        Path picture = Temp.directory("peergos-unreadable-").resolve("picture.bmp");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(200, 100, java.awt.image.BufferedImage.TYPE_INT_RGB), "bmp", picture.toFile());
        byte[] bytes = Files.readAllBytes(picture);
        // read whole to be sent, and once more for its thumbnail, which waits here until it is gone
        d.script("const read = Blob.prototype.arrayBuffer, gone = new Promise(done => window.__gone = done), size = arguments[0]; let reads = 0;"
                + "Blob.prototype.arrayBuffer = function() { if (this.size != size || ++reads != 2) return read.call(this);"
                + "  window.__thumbnail = true; return gone.then(() => read.call(this)); };", bytes.length);
        d.sendKeys(d.find("#uploadFileInput"), picture.toAbsolutePath().toString());
        d.waitForScript("the picture read for its thumbnail", "window.__thumbnail", 60_000);
        Files.delete(picture);
        d.script("window.__gone();");
        try {
            d.waitForScript("the upload to end", "! document.querySelector('.app-progressbar')", 60_000);
        } catch (IllegalStateException e) {
            throw new AssertionError("A picture gone before its thumbnail leaves the upload without an end; " + state(d));
        }
        Path back = Temp.directory("peergos-unreadable-back-").resolve("picture.bmp");
        Fixtures.awaitListing(jar, url, me.name(), me.password(), null, 30_000, "picture.bmp");
        Fixtures.download(jar, url, me.name(), me.password(), "picture.bmp", back);
        if (! Arrays.equals(Files.readAllBytes(back), bytes))
            throw new AssertionError("The picture is not what was uploaded");
        System.out.println("  ok   a picture gone before its thumbnail is uploaded without one");
    }

    private static String toasts(WebDriver d) {
        return String.valueOf(d.scriptQuiet("return JSON.stringify([...document.querySelectorAll('.Vue-Toastification__toast')]"
                + ".map(t => t.innerText.replace(/\\s+/g, ' ').trim()).filter(t => t.length > 0 && t.length < 200));"));
    }

    private static String state(WebDriver d) {
        return "toasts=" + toasts(d) + " error=" + d.scriptQuiet("const vm = window.__drive;"
                + "return vm.showError ? vm.errorTitle + ' / ' + vm.errorBody : 'none';");
    }
}
