import peergos.server.Builder;
import peergos.shared.user.UserContext;
import peergos.shared.util.PathUtil;

import javax.sound.sampled.*;
import java.nio.file.*;
import java.util.*;

/** The picture viewer, on a folder of pictures.
 *
 *  A picture is fitted at first. The wheel, the + key and a click zoom it and what was pointed at stays in
 *  place, the mouse then moves it, and the next one starts fitted; a finger swipes to the next, and two zoom
 *  the picture and not the page. Its Details are those of the picture on show. One the browser can't show has
 *  its thumbnail, a word about it and a Download, and one that can't be read says so and can be tried again. So do
 *  a video it can't play and one that can't be read. One whose reads fail part way says so once what came has
 *  been played.
 *
 *  A picture that comes in late, once another was asked for, doesn't take its place. The folder listed again
 *  behind the viewer, as the end of an upload has it, leaves the picture on show as it was. The space bar
 *  presses the viewer's buttons, and closing it lets go of every picture it read. The browser's Back closes it
 *  with its Details, and the same picture opens again after that.
 *
 *  Usage: java -cp ../server/Peergos.jar PictureViewerTest.java [engine] [url]
 */
public class PictureViewerTest {
    static final String FOLDER = "viewer";
    static final String FIRST = "view-1.png", SECOND = "view-2.png", THIRD = "view-3.png", BROKEN = "view-4.jpg",
            VIDEO = "view-film.mp4", MUSIC = "view-song.wav";
    static final int[] WIDTHS = {1600, 1610, 1620};
    static final String LEFT = "\uE012", RIGHT = "\uE014", SPACE = "\uE00D", ESCAPE = "\uE00C";

    /** Which picture is named and drawn, or what is said in its place. */
    static final String ON_SHOW = "(() => { const g = document.querySelector('.pg-gallery'); if (! g) return 'closed';"
            + " const i = g.querySelector('.slideshow-wrapper > img'), p = g.querySelector('.gallery-picture__problem');"
            + " return g.querySelector('.pg-gallery__title').textContent + ' ' + (p ? p.innerText.replace(/\\s+/g, ' ').trim()"
            + "   : i && i.complete && i.naturalWidth ? i.naturalWidth : 'nothing'); })()";

    public static void main(String[] args) throws Exception {
        run(args);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        try {
            Fixtures.Account me = Fixtures.account(url);
            Fixtures.uploadInto(serverDir.resolve("Peergos.jar"), url, me.name(), me.password(), FOLDER,
                    List.of(picture(FIRST, WIDTHS[0]), picture(SECOND, WIDTHS[1]), picture(THIRD, WIDTHS[2]), broken(), MediaMarkTest.video(VIDEO), music()));
            UserContext mine = MediaMarkTest.signIn(url, me, Builder.initCrypto());
            mine.getByPath(PathUtil.get(me.name(), FOLDER, BROKEN)).join().get()
                    .updateThumbnail("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(MediaMarkTest.picture("jpg")), mine.network).join();

            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-pictures-"), headless)) {
                d.setWindowRect(1280, 800);
                MediaMarkTest.signIn(d, url, me);
                Page.gotoDrive(d);
                Page.openPath(d, "/" + me.name() + "/" + FOLDER, FOLDER);
                Page.waitForInDrive(d, BROKEN, 120_000);
                d.waitForScript("every file read", "window.__drive.files.every(f => ! f.isWrapper)", 60_000);

                zooms(d);
                if (TapToOpenTest.givesTouch(engine))
                    fingers(d);
                else
                    System.out.println("  skip " + engine + "'s driver has no touch screen to give, so swiping is not tried");
                buttons(d);
                goesBack(d);
                problems(d);
                if (Browsers.engine(engine) == Browsers.Engine.WEBKIT)
                    System.out.println("  skip WebKitGTK's page dies with a video where a GStreamer plugin is missing, so none is opened");
                else
                    videos(d, engine);
                late(d);
                listedAgain(d);
                letsGo(d);
                System.out.println("PASS");
            }
        } finally {
            if (own != null)
                own.close();
        }
    }

    static void zooms(WebDriver d) {
        open(d, SECOND);
        View fitted = view(d);
        if (fitted.width > fitted.stageWidth + 1 || fitted.height > fitted.stageHeight + 1)
            throw new AssertionError("A picture should be fitted at first: " + fitted);
        // near a corner, where a zoom round the middle would take what is pointed at out of sight
        int x = (int) (fitted.left + fitted.width / 4), y = (int) (fitted.top + fitted.height / 4);
        wheel(d, x, y, -240, 4);
        View wheeled = view(d);
        if (wheeled.scale() < fitted.scale() * 2 || Math.abs(wheeled.pixel(x) - fitted.pixel(x)) > 15)
            throw new AssertionError("The wheel should zoom to what it points at, not from " + fitted + " to " + wheeled + " at " + x);
        wheel(d, x, y, -240, 20);
        if (Math.abs(view(d).scale() - 4) > .01)
            throw new AssertionError("The wheel should stop at four times the full size: " + view(d));
        wheel(d, x, y, 240, 30);
        expectFitted(d, fitted, "The wheel turned back");
        key(d, "+");
        if (view(d).scale() < fitted.scale() * 1.2)
            throw new AssertionError("The + key should zoom in: " + view(d));
        key(d, "0");
        expectFitted(d, fitted, "The 0 key");
        System.out.println("  ok   the wheel zooms to what it points at, up to a limit, and the keys zoom and fit");

        TapToOpenTest.click(d, List.of(x, y), 1);
        View full = view(d);
        if (Math.abs(full.scale() - 1) > .001)
            throw new AssertionError("A click should show the full size: " + full);
        d.performActions(List.of(TapToOpenTest.pointer("mouse", List.of(640, 400), List.of(
                Map.of("type", "pointerDown", "button", 0), move(600, 380), move(540, 360), Map.of("type", "pointerUp", "button", 0)))));
        View moved = view(d);
        if (Math.abs(moved.scale() - 1) > .001 || Math.abs(full.left - moved.left - 100) > 3)
            throw new AssertionError("The mouse should move a zoomed picture 100 pixels, not from " + full + " to " + moved);
        key(d, RIGHT);
        shows(d, THIRD + " " + WIDTHS[2], "the next picture");
        if (view(d).width > view(d).stageWidth + 1)
            throw new AssertionError("The next picture should start fitted: " + view(d));
        close(d);
        System.out.println("  ok   a click shows the full size, the mouse moves it, and the next one starts fitted");
    }

    static void fingers(WebDriver d) {
        open(d, SECOND);
        View fitted = view(d);
        int x = 640, y = (int) (fitted.top + fitted.height / 2);
        d.performActions(List.of(finger("one", x - 30, y, x - 90), finger("two", x + 30, y, x + 90)));
        View apart = view(d);
        if (Math.abs(apart.scale() / fitted.scale() - 3) > .4)
            throw new AssertionError("Two fingers three times as far apart should zoom three times, not from " + fitted + " to " + apart);
        if (((Number) d.script("return visualViewport.scale;")).doubleValue() > 1.01)
            throw new AssertionError("Two fingers should zoom the picture and not the page");
        d.performActions(List.of(finger("one", x - 90, y, x - 20), finger("two", x + 90, y, x + 20)));
        expectFitted(d, fitted, "Two fingers together");
        d.performActions(List.of(finger("one", x + 100, y, x - 100)));
        shows(d, THIRD + " " + WIDTHS[2], "a swipe to the left to go to the next");
        d.performActions(List.of(finger("one", x - 100, y, x + 100)));
        shows(d, SECOND + " " + WIDTHS[1], "a swipe to the right to go back");
        System.out.println("  ok   two fingers zoom the picture and not the page, and one swipes to the next and back");
        if (! (d instanceof MarionetteDriver)) { // Firefox's has no pen to give
            Map<String, Object> pen = finger("pen", x + 100, y, x - 100);
            pen.put("parameters", Map.of("pointerType", "pen"));
            d.performActions(List.of(pen));
            shows(d, THIRD + " " + WIDTHS[2], "a pen to swipe as a finger does");
            d.performActions(List.of(finger("one", x - 100, y, x + 100)));
            shows(d, SECOND + " " + WIDTHS[1], "a finger to go back after it");
            System.out.println("  ok   so does a pen");
        }
        close(d);
    }

    static void buttons(WebDriver d) {
        open(d, FIRST);
        d.script("document.querySelector('.pg-gallery__arrow--next').focus(); return 1;");
        key(d, SPACE);
        shows(d, SECOND + " " + WIDTHS[1], "the space bar on Next to go to the next");
        details(d, SECOND);
        key(d, ESCAPE);
        d.waitForScript("Escape to close only the Details", DIALOGS + " === '' && !! document.querySelector('.pg-gallery')", 10_000);
        close(d);
        System.out.println("  ok   the space bar presses Next, and Details opens over the picture it is of");
    }

    static void goesBack(WebDriver d) {
        open(d, SECOND);
        details(d, SECOND);
        d.script("history.back(); return 1;");
        d.waitForScript("Back to close the viewer, and its Details", DIALOGS + " === '' && ! document.querySelector('.pg-gallery')", 10_000);
        open(d, SECOND);
        shows(d, SECOND + " " + WIDTHS[1], "the same picture to open again");
        close(d);
        System.out.println("  ok   the browser's Back closes the viewer with its Details, and the same picture opens again");
    }

    static void problems(WebDriver d) {
        open(d, BROKEN);
        shows(d, BROKEN + " This file can't be shown here Download", "a picture no browser can show to say so");
        d.waitForScript("its thumbnail", "(document.querySelector('.gallery-picture__problem img') || {}).naturalWidth > 0", 10_000);
        close(d);
        hold(d, THIRD);
        open(d, THIRD);
        d.waitForScript("the read", "window.__held.length > 0", 10_000);
        d.script("window.__refuse(); return 1;");
        shows(d, THIRD + " Couldn't load this file Try again", "a picture that can't be read to say so");
        d.script("document.querySelector('.gallery-picture__problem button').click(); return 1;");
        shows(d, THIRD + " " + WIDTHS[2], "Try again to read it again");
        close(d);
        System.out.println("  ok   a picture that can't be shown, or read, says so and offers a way on");
    }

    static void videos(WebDriver d, String engine) {
        open(d, VIDEO);
        shows(d, VIDEO + " This file can't be shown here Download", "a video no browser can play to say so");
        close(d);
        d.script("const f = window.__drive.files.find(f => f.getName() === arguments[0]), read = f.getBufferedInputStream;"
                + " f.getBufferedInputStream = () => { f.getBufferedInputStream = read; const refused = peergos.shared.util.Futures.incomplete();"
                + "   refused.completeExceptionally(peergos.shared.util.Futures.of(1)); return refused; }; return 1;", VIDEO);
        open(d, VIDEO);
        shows(d, VIDEO + " Couldn't load this file Try again", "a video that can't be read to say so");
        close(d);
        System.out.println("  ok   so does a video");

        String sound = "document.querySelector('.slideshow-wrapper audio')", play = "const a = " + sound + "; a.muted = true; a.playbackRate = 2; a.play(); return 1;";
        if (Browsers.engine(engine) == Browsers.Engine.SAFARI) {
            open(d, MUSIC);
            d.waitForScript("the sound", "!! " + sound, 20_000);
            d.script(play);
            WebDriver.sleep(5_000);
            System.out.println("  skip Safari doesn't start a sound while the rest of it is held back, so none breaks off. One that isn't, 5 s on: "
                    + d.script("const a = " + sound + "; return `at ${a.currentTime} s, paused ${a.paused}, ready ${a.readyState}, error ${a.error && a.error.code}`;"));
            close(d);
            return;
        }
        holdRest(d, MUSIC);
        open(d, MUSIC);
        d.waitForScript("the sound", "!! " + sound, 20_000);
        d.script(play);
        d.waitForScript("what came of it to play", sound + ".currentTime > 5", 20_000);
        d.script("window.__rest(answer => window.__refuse(answer)); return 1;");
        shows(d, MUSIC + " Couldn't load this file Try again", "one that breaks off to say so");
        if (((Number) d.script("return " + sound + ".currentTime;")).doubleValue() < 7)
            throw new AssertionError("What came of it should be played first");
        close(d);
        System.out.println("  ok   one that breaks off part way says so once what came has been played");

        holdRest(d, MUSIC);
        open(d, MUSIC);
        d.waitForScript("the sound", "!! " + sound, 20_000);
        d.script(play);
        d.waitForScript("more of it to be asked for", "window.__waiting.length > 0", 20_000);
        d.script("window.__rest(answer => window.__refuse(answer)); window.__rest((answer, read) => setTimeout(() => read().thenApply(n => answer.complete(n)), 3000));"
                + sound + ".currentTime = 12; return 1;");
        d.waitForScript("it to play on where the user went", sound + ".currentTime > 12.5", 20_000);
        shows(d, MUSIC + " nothing", "no word of the failed read");
        close(d);
        System.out.println("  ok   and says nothing where the user went on to a place that is slow to come");
    }

    static void late(WebDriver d) {
        hold(d, SECOND);
        open(d, FIRST);
        key(d, RIGHT);
        d.waitForScript("the slow picture's read", "window.__held.length > 0", 10_000);
        key(d, RIGHT);
        shows(d, THIRD + " " + WIDTHS[2], "the one after the slow one");
        d.script("window.__letIn(); return 1;");
        WebDriver.sleep(1500);
        shows(d, THIRD + " " + WIDTHS[2], "a picture that comes in late not to take its place");
        close(d);
        System.out.println("  ok   a slow picture that comes in once another is on show doesn't take its place");
    }

    static void listedAgain(WebDriver d) throws Exception {
        open(d, SECOND);
        shows(d, SECOND + " " + WIDTHS[1], "the second picture");
        d.script("window.__drive.uploadFiles({target: {files: [new File([Uint8Array.from(atob(arguments[0]), c => c.charCodeAt(0))],"
                + " 'view-0.png', {type: 'image/png'})]}}); return 1;", Base64.getEncoder().encodeToString(Files.readAllBytes(picture("view-0.png", 40))));
        d.waitForScript("the uploaded picture listed, before the others", "window.__drive.files.some(f => f.getName() === 'view-0.png')"
                + " && window.__drive.files.every(f => ! f.isWrapper)", 60_000);
        shows(d, SECOND + " " + WIDTHS[1], "the picture on show to stay, with its name");
        key(d, RIGHT);
        shows(d, THIRD + " " + WIDTHS[2], "the one after it to come next");
        close(d);
        System.out.println("  ok   the folder listed again behind the viewer leaves the picture on show as it was");
    }

    static void letsGo(WebDriver d) {
        d.script("window.__made = []; const make = URL.createObjectURL, drop = URL.revokeObjectURL;"
                + " URL.createObjectURL = b => { const u = make.call(URL, b); window.__made.push(u); return u; };"
                + " URL.revokeObjectURL = u => { window.__made = window.__made.filter(m => m !== u); drop.call(URL, u); }; return 1;");
        open(d, SECOND);
        d.waitForScript("it and the ones either side read", "window.__made.length >= 3", 20_000);
        close(d);
        d.waitForScript("closing to let go of every picture read", "window.__made.length === 0", 10_000);
        System.out.println("  ok   the pictures either side are read ahead, and closing lets go of all of them");
    }

    // ------------------------------------------------------------------

    /** The picture as it is drawn: its edges in the viewport, and the room it has. */
    record View(double pixels, double left, double top, double width, double height, double stageWidth, double stageHeight) {
        double scale() {
            return width / pixels;
        }
        /** Which column of the picture is at a place in the viewport. */
        double pixel(double x) {
            return (x - left) / scale();
        }
    }

    static View view(WebDriver d) {
        WebDriver.sleep(300);
        List<?> v = (List<?>) d.waitUntil("a picture", () -> d.scriptQuiet("const i = document.querySelector('.slideshow-wrapper > img'); if (! i || ! i.naturalWidth) return null;"
                + " const b = i.getBoundingClientRect(), stage = i.parentElement, fitted = getComputedStyle(i).objectFit === 'contain';"
                // a fitted one is drawn inside its box
                + " const s = fitted ? Math.min(b.width / i.naturalWidth, b.height / i.naturalHeight) : b.width / i.naturalWidth;"
                + " const w = i.naturalWidth * s, h = i.naturalHeight * s;"
                + " return [i.naturalWidth, b.left + (b.width - w) / 2, b.top + (b.height - h) / 2, w, h, stage.offsetWidth, stage.offsetHeight].map(String);"), 20_000);
        double[] n = v.stream().mapToDouble(x -> Double.parseDouble((String) x)).toArray();
        return new View(n[0], n[1], n[2], n[3], n[4], n[5], n[6]);
    }

    static void expectFitted(WebDriver d, View fitted, String what) {
        if (Math.abs(view(d).width - fitted.width) > 1)
            throw new AssertionError(what + " should fit the picture again, as " + fitted + ", not " + view(d));
    }

    /** The dialogs over the viewer, by name. */
    static final String DIALOGS = "[...document.querySelectorAll('.pg-dialog')].map(x => x.getAttribute('aria-label')).join()";

    static void details(WebDriver d, String name) {
        d.script("document.querySelector('.pg-gallery__actions [aria-label=Details]').click(); return 1;");
        d.waitForScript("the Details of the picture on show", DIALOGS + " === '" + name + "'", 10_000);
    }

    static void open(WebDriver d, String name) {
        TapToOpenTest.click(d, TapToOpenTest.at(d, name), 2);
        d.waitForScript(name + " to open", "(document.querySelector('.pg-gallery__title') || {}).textContent === '" + name + "'", 20_000);
    }

    static void close(WebDriver d) {
        key(d, ESCAPE);
        d.waitForScript("Escape to close the viewer", "! document.querySelector('.pg-gallery') && ! window.__drive.showSpinner", 20_000);
    }

    static void shows(WebDriver d, String expected, String what) {
        try {
            d.waitForScript(what, ON_SHOW + " === \"" + expected + "\"", 20_000);
        } catch (IllegalStateException e) {
            throw new AssertionError("Expected " + what + ", with '" + expected + "' on show, but there is '" + d.script("return " + ON_SHOW) + "'");
        }
    }

    /** Every read of a file waits: __letIn has them go on and __refuse fails them, and from then on it is read as before. */
    static void hold(WebDriver d, String name) {
        d.script("window.__held = []; const f = window.__drive.files.find(f => f.getName() === arguments[0]), read = f.getInputStream;"
                + " const end = how => { f.getInputStream = read; window.__held.forEach(how); window.__held = []; };"
                + " window.__letIn = () => end(h => read.apply(f, h.asked).thenApply(r => h.held.complete(r)));"
                + " window.__refuse = () => end(h => h.held.completeExceptionally(peergos.shared.util.Futures.of(1)));"
                + " f.getInputStream = (...asked) => { const held = peergos.shared.util.Futures.incomplete();"
                + "   window.__held.push({asked, held}); return held; }; return 1;", name);
    }

    /** The first 5 MB of a streamed file come in as before. What is read after that waits, for __rest to say what is to become of it. */
    static void holdRest(WebDriver d, String name) {
        d.script("const f = window.__drive.files.find(f => f.getName() === arguments[0]), open = f.getBufferedInputStream; let rest = null; window.__waiting = [];"
                + " window.__refuse = answer => answer.completeExceptionally(peergos.shared.util.Futures.of(1));"
                + " window.__rest = then => { rest = then; window.__waiting.splice(0).forEach(go => go()); };"
                + " f.getBufferedInputStream = (...asked) => { f.getBufferedInputStream = open; return open.apply(f, asked).thenApply(reader => {"
                + "   const seek = reader.seekJS, read = reader.readIntoArray; let at = 0;"
                + "   reader.seekJS = (high, low) => { at = low; return seek.call(reader, high, low); };"
                + "   reader.readIntoArray = (into, from, length) => { at += length; if (at <= 5 << 20) return read.call(reader, into, from, length);"
                + "     const answer = peergos.shared.util.Futures.incomplete(), go = () => rest(answer, () => read.call(reader, into, from, length));"
                + "     if (rest == null) window.__waiting.push(go); else go(); return answer; };"
                + "   return reader; }); }; return 1;", name);
    }

    static void wheel(WebDriver d, int x, int y, int by, int times) {
        d.script("for (let i = 0; i < arguments[3]; i++) document.elementFromPoint(arguments[0], arguments[1]).dispatchEvent("
                + "new WheelEvent('wheel', {clientX: arguments[0], clientY: arguments[1], deltaY: arguments[2], bubbles: true, cancelable: true})); return 1;", x, y, by, times);
    }

    static void key(WebDriver d, String key) {
        d.performActions(List.of(Map.of("type", "key", "id", "keyboard", "actions",
                List.of(Map.of("type", "keyDown", "value", key), Map.of("type", "keyUp", "value", key)))));
    }

    static Map<String, Object> move(int x, int y) {
        return Map.of("type", "pointerMove", "x", x, "y", y, "origin", "viewport", "duration", 60);
    }

    /** A finger put down in one place, moved along to another and lifted. */
    static Map<String, Object> finger(String id, int from, int y, int to) {
        Map<String, Object> finger = new HashMap<>(TapToOpenTest.finger(List.of(from, y), List.of(
                Map.of("type", "pointerDown", "button", 0), move((from + to) / 2, y), move(to, y), Map.of("type", "pointerUp", "button", 0))));
        finger.put("id", id);
        return finger;
    }

    static Path picture(String name, int width) throws Exception {
        var image = new java.awt.image.BufferedImage(width, 1200, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++)
            for (int y = 0; y < 1200; y++)
                image.setRGB(x, y, x * 255 / width << 16 | y * 255 / 1200 << 8 | width % 256);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", bytes);
        return MediaMarkTest.write(name, bytes.toByteArray());
    }

    /** Silence, big enough to be streamed: 14 seconds, 9 of them in its first 5 MB. */
    static Path music() throws Exception {
        int frames = 14 * 96000;
        var bytes = new java.io.ByteArrayOutputStream();
        AudioSystem.write(new AudioInputStream(new java.io.ByteArrayInputStream(new byte[frames * 6]),
                new AudioFormat(96000, 24, 2, true, false), frames), AudioFileFormat.Type.WAVE, bytes);
        return MediaMarkTest.write(MUSIC, bytes.toByteArray());
    }

    /** The start of a jpg, which is what makes a file a picture here, and nothing to draw after it. */
    static Path broken() throws Exception {
        byte[] bytes = new byte[2000];
        System.arraycopy(MediaMarkTest.picture("jpg"), 0, bytes, 0, 20);
        return MediaMarkTest.write(BROKEN, bytes);
    }
}
