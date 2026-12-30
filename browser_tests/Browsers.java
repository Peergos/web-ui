import java.io.*;
import java.net.ServerSocket;
import java.nio.file.*;
import java.util.*;

/** Launches a browser and returns a driver for it.
 *
 *  No binary is ever downloaded. chromedriver and WebKitWebDriver come from the distro, where
 *  they are already version matched to their browser, and Firefox needs no driver at all.
 */
public class Browsers {

    /** The window every engine is given, whether it takes a size on its command line or has to
     *  be told once it is up. A browser left to itself opens small - 800x600 headless, less on a
     *  bare virtual display - and a month grid squeezed into that is too fine to aim at: the
     *  entry lands a week from the day it was dropped on. The week view scrolls, so what a drag
     *  needs there is brought into view by the test rather than by the size of the window.
     */
    static final int WIDTH = 1400, HEIGHT = 1000;

    public enum Engine { FIREFOX, CHROMIUM, BRAVE, WEBKIT, SAFARI }

    public static Engine engine(String name) {
        switch (name.toLowerCase()) {
            case "firefox": return Engine.FIREFOX;
            case "chrome":
            case "chromium": return Engine.CHROMIUM;
            case "brave": return Engine.BRAVE;
            case "webkit":
            case "webkitgtk": return Engine.WEBKIT;
            case "safari": return Engine.SAFARI;
            default: throw new IllegalArgumentException("Unknown engine: " + name);
        }
    }

    /** A browser, and a second one if the first came up with nothing a test can drive.
     *
     *  A session can be left bound to a browsing context that is already gone, which windows does
     *  far more than linux: the browser is up, it has one window, and that window will neither
     *  run a script nor open another. Every rung of the driver's own recovery works inside that
     *  browser, so none of them can win against it - a second browser is the only move left, and
     *  it is the one safari's launch already makes for its own startup race. A script is what
     *  proves the window, since switching to a discarded one succeeds either way.
     */
    public static WebDriver launch(Engine engine, Path downloadDir, boolean headless) {
        WebDriver d = null;
        RuntimeException unusable = null;
        // Every browser is probed, the replacements included: a loaded windows runner hands
        // back a browser whose only window has already gone as readily the second time as the
        // first, and returning that one unchecked only moves the failure into the test.
        for (int attempt = 0; attempt < 3; attempt++) {
            if (d != null) {
                System.out.println("  note: the browser came up unusable,"
                        + " starting another (" + unusable.getMessage() + ")");
                try {
                    d.close();
                } catch (RuntimeException e) {
                    // it was already unusable, which is why there is another one
                }
            }
            d = start(engine, downloadDir, headless);
            try {
                d.script("return 1;");
                if (engine == Engine.FIREFOX && isWindows())
                    ((MarionetteDriver) d).startProcesses();
                return d;
            } catch (RuntimeException e) {
                unusable = e;
            }
        }
        // Handed back rather than thrown: every command recovers on its own, and a browser
        // that would not answer here has come good by the time a test asks it for something.
        System.out.println("  note: three browsers in a row came up unusable,"
                + " carrying on with the last (" + unusable.getMessage() + ")");
        return d;
    }

    /** As {@link #launch}, with the browser in the given time zone rather than the machine's, for what shows only
     *  where the clocks change: a runner in UTC never would. A browser that takes its zone from elsewhere, as Safari
     *  does, keeps its own, so ask it which it has. */
    public static WebDriver launch(Engine engine, Path downloadDir, boolean headless, String timeZone) {
        zone.set(timeZone);
        try {
            return launch(engine, downloadDir, headless);
        } finally {
            zone.remove();
        }
    }

    /** The TZ the processes started for a launch on this thread get, or null for the machine's own. Per
     *  thread, as tests running at once launch at once. */
    private static final ThreadLocal<String> zone = new ThreadLocal<>();

    private static WebDriver start(Engine engine, Path downloadDir, boolean headless) {
        try {
            Files.createDirectories(downloadDir);
            switch (engine) {
                case FIREFOX: return firefox(downloadDir, headless);
                case CHROMIUM: return chromium(downloadDir, headless, env("CHROMIUM"));
                case BRAVE: return chromium(downloadDir, headless, braveBinary());
                case WEBKIT: return webkit(downloadDir, headless);
                case SAFARI: return safari();
            }
            throw new IllegalStateException();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static final java.util.Set<Integer> handedOut = new java.util.HashSet<>();

    /** A port nothing listens on, and that no browser launched by another thread of this run is
     *  about to take: the socket that found it is closed again before the browser binds it. */
    private static int freePort() throws IOException {
        synchronized (handedOut) {
            for (int attempt = 0; attempt < 50; attempt++) {
                try (ServerSocket s = new ServerSocket(0)) {
                    int port = s.getLocalPort();
                    if (handedOut.add(port))
                        return port;
                }
            }
            throw new IOException("No free port the other browsers are not already starting on");
        }
    }

    /** A launched firefox: its marionette port, its process and its profile directory. */
    public record Launched(int port, Process process, String profile) {}

    private static WebDriver firefox(Path downloadDir, boolean headless) throws IOException {
        Launched l = launchFirefox(downloadDir, headless);
        // the driver can start a fresh browser itself when a first load is lost, see navigate()
        return new MarionetteDriver(l.port(), l.process(), l.profile(), () -> {
            try {
                return launchFirefox(downloadDir, headless);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static Launched launchFirefox(Path downloadDir, boolean headless) throws IOException {
        Path profile = Temp.directory("peergos-ff-profile-");
        int port = freePort();
        // Marionette reads its port from the profile, so there is no race with a fixed one.
        List<String> prefs = new ArrayList<>(List.of(
                "user_pref(\"marionette.port\", " + port + ");",
                // a headless browser on a runner without a display reports no pointing device at
                // all, and the calendar only turns on drag-to-move for a mouse: fine, hovering
                "user_pref(\"ui.primaryPointerCapabilities\", 6);",
                "user_pref(\"ui.allPointerCapabilities\", 6);",
                "user_pref(\"browser.download.folderList\", 2);",
                "user_pref(\"browser.download.dir\", \"" + jsString(downloadDir) + "\");",
                "user_pref(\"browser.download.useDownloadDir\", true);",
                "user_pref(\"browser.download.always_ask_before_handling_new_types\", false);",
                "user_pref(\"browser.download.alwaysOpenPanel\", false);",
                "user_pref(\"browser.shell.checkDefaultBrowser\", false);",
                "user_pref(\"browser.aboutwelcome.enabled\", false);",
                "user_pref(\"browser.startup.homepage_override.mstone\", \"ignore\");",
                "user_pref(\"datareporting.policy.dataSubmissionEnabled\", false);",
                "user_pref(\"dom.serviceWorkers.testing.enabled\", true);",
                // anything that can open a second window, or replace the first, loses the
                // session's browsing context on a fresh profile
                "user_pref(\"browser.startup.page\", 0);",
                "user_pref(\"browser.migration.version\", 9999);",
                "user_pref(\"browser.uitour.enabled\", false);",
                "user_pref(\"browser.newtabpage.enabled\", false);",
                "user_pref(\"browser.sessionstore.resume_from_crash\", false);",
                "user_pref(\"toolkit.startup.max_resumed_crashes\", -1);",
                "user_pref(\"browser.tabs.warnOnClose\", false);",
                "user_pref(\"datareporting.healthreport.uploadEnabled\", false);"));
        // On a windows runner a new content process now and then never finishes starting, and with
        // site isolation every app's frame - the calendar, the address book, a viewer - needs one of
        // its own for its subdomain: the frame sits on about:blank for good. Without site isolation
        // the frame loads in the page's own process. Its service worker can't run there and needs an
        // ordinary one, so the first tab's is kept. Only on windows, where this happens; elsewhere
        // the tests keep the process model people run with.
        if (isWindows())
            prefs.addAll(List.of("user_pref(\"fission.autostart\", false);",
                    "user_pref(\"dom.ipc.keepProcessesAlive.web\", 1);"));
        prefs.add("");
        Files.writeString(profile.resolve("user.js"), String.join("\n", prefs));

        List<String> cmd = new ArrayList<>(List.of(
                firefoxBinary(), "--marionette", "--no-remote", "--profile", profile.toString(),
                "--width=" + WIDTH, "--height=" + HEIGHT,
                // system access lets a test reach the browser's own ui, such as its downloads list. After the size, as
                // firefox skips what follows a flag it doesn't know, and then opened the width's number as an address
                "-remote-allow-system-access"));
        if (headless)
            cmd.add("--headless");
        cmd.add("about:blank");
        return new Launched(port, start(cmd), profile.toString());
    }

    /** user.js is javascript, so a windows path's backslashes have to be escaped or the pref
     *  silently fails to parse and downloads go to the default directory instead. */
    private static String jsString(Path path) {
        return path.toAbsolutePath().toString().replace("\\", "\\\\");
    }

    private static String firefoxBinary() {
        return binary("FIREFOX", "firefox",
                "C:\\Program Files\\Mozilla Firefox\\firefox.exe",
                "C:\\Program Files (x86)\\Mozilla Firefox\\firefox.exe",
                "/Applications/Firefox.app/Contents/MacOS/firefox");
    }

    /** Brave is chromium underneath, so chromedriver drives it - it just has to be pointed at
     *  the right executable. The driver still has to match brave's chromium version, which is why
     *  it comes from the same place the browser does rather than being fetched separately. */
    private static String braveBinary() {
        return binary("BRAVE", isWindows() ? "brave.exe" : "brave-browser",
                "/usr/bin/brave-browser",
                "/usr/bin/brave",
                "/opt/brave.com/brave/brave-browser",
                "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser",
                "C:\\Program Files\\BraveSoftware\\Brave-Browser\\Application\\brave.exe");
    }

    private static WebDriver chromium(Path downloadDir, boolean headless, String browserBinary)
            throws IOException {
        int port = freePort();
        Process driver = start(List.of(chromedriverBinary(), "--port=" + port));
        awaitDriver("http://127.0.0.1:" + port + "/status");

        Path userData = Temp.directory("peergos-chrome-profile-");
        List<String> args = new ArrayList<>(List.of(
                "--user-data-dir=" + userData,
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-features=DownloadBubble,DownloadBubbleV2",
                // the same mouse for chromium, whose headless mode reports no pointer either
                "--blink-settings=primaryPointerType=4,availablePointerTypes=4,primaryHoverType=2,availableHoverTypes=2",
                "--window-size=" + WIDTH + "," + HEIGHT));
        if (headless)
            args.add("--headless=new");

        Map<String, Object> chromeOptions = new LinkedHashMap<>();
        if (browserBinary != null)
            chromeOptions.put("binary", browserBinary);
        chromeOptions.put("args", args);
        chromeOptions.put("prefs", Map.of(
                "download.default_directory", downloadDir.toAbsolutePath().toString(),
                "download.prompt_for_download", false,
                // chrome blocks a site's second automatic download behind a permission prompt,
                // and a headless browser answers that prompt by dropping the download with no
                // file and no error - which is indistinguishable from the bug under test
                "profile.default_content_setting_values.automatic_downloads", 1,
                "safebrowsing.enabled", false));

        Map<String, Object> caps = Map.of("alwaysMatch",
                Map.of("browserName", "chrome", "goog:chromeOptions", chromeOptions));
        HttpDriver d = new HttpDriver("http://127.0.0.1:" + port, caps, driver, userData.toString());
        d.setDownloadDirectory(downloadDir.toAbsolutePath().toString());
        return d;
    }

    private static String chromedriverBinary() {
        // the github windows and macos images put the driver in a directory named by this
        return binary("CHROMEDRIVER", isWindows() ? "chromedriver.exe" : "chromedriver",
                envPath("ChromeWebDriver", isWindows() ? "chromedriver.exe" : "chromedriver"));
    }

    /** Treats an empty variable as unset: a workflow matrix that only sets a value on some
     *  platforms passes "" on the others, and "" as a browser path is not the same as no path. */
    private static String env(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value;
    }

    private static String envPath(String dirVar, String name) {
        String dir = env(dirVar);
        return dir == null ? null : Paths.get(dir, name).toString();
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /** An explicit override wins, then any candidate that exists, then the bare name on PATH. */
    private static String binary(String envVar, String onPath, String... candidates) {
        String env = env(envVar);
        if (env != null)
            return env;
        for (String candidate : candidates) {
            if (candidate != null && Files.isExecutable(Paths.get(candidate)))
                return candidate;
        }
        return onPath;
    }

    private static WebDriver webkit(Path downloadDir, boolean headless) throws IOException {
        int port = freePort();
        // MiniBrowser has no headless mode - it exits with "Unknown option --headless" - so
        // headless here means running the driver, and the browser it spawns, under a virtual
        // display. CI installs xvfb for this; a developer machine just uses the real display.
        List<String> cmd = new ArrayList<>();
        if (headless && hasXvfb()) {
            cmd.add("xvfb-run");
            cmd.add("-a");
            // A virtual display is 640x480 unless it is told otherwise, and no window is larger
            // than the screen it is on: without this the browser is stuck at that size however
            // it is sized afterwards, and a drop on a month grid lands a week off.
            cmd.add("-s");
            cmd.add("-screen 0 " + (WIDTH + 80) + "x" + (HEIGHT + 80) + "x24");
        } else if (headless && System.getenv("DISPLAY") == null) {
            throw new IllegalStateException("WebKitGTK needs a display: install xvfb, or run with"
                    + " HEADLESS=0 on a machine with one");
        }
        cmd.add(webkitDriverBinary());
        cmd.add("--port=" + port);
        Process driver = start(cmd);
        awaitDriver("http://127.0.0.1:" + port + "/status");

        // WebKitWebDriver has no download directory capability, so downloads land wherever the
        // embedder puts them - which for MiniBrowser is not configurable from here. The download
        // tests therefore run on the other two engines, and WebKit download coverage comes from
        // the gtk host, which sets the destination in decide-destination exactly as
        // packager/flatpak/peergos-window.py does. Browsing, uploads, video and the sandboxed
        // apps are all fine on this driver.
        Map<String, Object> caps = Map.of("alwaysMatch",
                Map.of("browserName", "MiniBrowser",
                        "webkitgtk:browserOptions", Map.of("args", List.of())));
        HttpDriver d = new HttpDriver("http://127.0.0.1:" + port, caps, driver);
        d.setWindowRect(WIDTH, HEIGHT);
        return d;
    }

    /** Safari, driven by the safaridriver built into macos.
     *
     *  Closest engine there is to the WKWebView the mac desktop app embeds. Three things it does
     *  not do: run headless, take a download directory, or allow more than one session at a time.
     *  So the download tests skip it, exactly as they skip WebKitGTK.
     *
     *  Needs "Allow Remote Automation", which `sudo safaridriver --enable` turns on once.
     */
    private static WebDriver safari() throws IOException {
        // a driver left over from the previous test can keep this one from starting, so give it
        // a few goes on fresh ports rather than failing the test for a lifecycle race
        RuntimeException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            int port = freePort();
            Process driver = start(List.of(safariDriverBinary(), "-p", Integer.toString(port)));
            try {
                awaitDriver("http://127.0.0.1:" + port + "/status");
                Map<String, Object> caps = Map.of("alwaysMatch", Map.of("browserName", "safari"));
                HttpDriver d = new HttpDriver("http://127.0.0.1:" + port, caps, driver);
                d.setWindowRect(WIDTH, HEIGHT);
                return d;
            } catch (RuntimeException e) {
                last = e;
                HttpDriver.stop(driver);
                WebDriver.sleep(5_000);
            }
        }
        throw last;
    }

    private static String safariDriverBinary() {
        return binary("SAFARIDRIVER", "safaridriver", "/usr/bin/safaridriver");
    }

    private static boolean hasXvfb() {
        if (isWindows())
            return false;
        try {
            return new ProcessBuilder("which", "xvfb-run")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String webkitDriverBinary() {
        String env = System.getenv("WEBKITWEBDRIVER");
        return env != null ? env : "WebKitWebDriver";
    }

    private static Process start(List<String> cmd) throws IOException {
        ProcessBuilder process = new ProcessBuilder(cmd)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        if (zone.get() != null)
            process.environment().put("TZ", zone.get());
        // Firefox 159 and later honour -remote-allow-system-access only with this set as well
        process.environment().put("MOZ_REMOTE_ALLOW_SYSTEM_ACCESS", "1");
        return process.start();
    }

    private static void awaitDriver(String statusUrl) {
        long end = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < end) {
            try (java.io.InputStream in = java.net.URI.create(statusUrl).toURL().openStream()) {
                in.readAllBytes();
                return;
            } catch (IOException e) {
                WebDriver.sleep(200);
            }
        }
        throw new IllegalStateException("Driver never came up at " + statusUrl);
    }
}
