import peergos.server.net.LocalApiAuth;
import peergos.shared.io.ipfs.api.JSONParser;
import peergos.shared.util.Constants;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/** Make available offline, through a desktop proxy, and then read the file with the server gone.
 *
 *  The proxy's ordinary block cache is deleted before the offline half, so the file can only come
 *  from what was pinned. A second file is pinned and then removed again, which must put its menu
 *  back to offering to make it available offline. Last, a fresh page signs in offline, from what the
 *  first sign in read.
 *
 *  Usage: java -cp ../server/Peergos.jar OfflinePinTest.java [engine]
 */
public class OfflinePinTest {
    static final int SIZE = 7 * 1024 * 1024;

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
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");

        Server server = Server.start(serverDir);
        Process proxy = null;
        Path proxyDir = Temp.directory("peergos-offline-proxy-");
        int proxyPort = freePort();
        try {
            Fixtures.Account me = Fixtures.account(server.url());
            Path pinnedSource = Fixtures.localFile("offline-pinned.bin", SIZE);
            Path otherSource = Fixtures.localFile("offline-other.bin", SIZE);
            Fixtures.upload(jar, server.url(), me.name(), me.password(), pinnedSource);
            Fixtures.upload(jar, server.url(), me.name(), me.password(), otherSource);

            String target = server.url();
            proxy = startProxy(serverDir, target, proxyPort, proxyDir);
            System.out.println("proxy at http://localhost:" + proxyPort + " for " + target);

            Path downloads = Temp.directory("peergos-offline-dl-");
            try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
                signIn(d, proxyPort, proxyDir, me);
                // before anything else is read, which would be kept as part of signing in too
                awaitLogin(proxyPort, proxyDir);
                Map<String, Object> loginStatus = status(proxyPort, proxyDir);
                // listing the drive reads the first chunk node of each file, which mustn't pull in its data
                if (((Number) loginStatus.get("size")).longValue() > 1024 * 1024)
                    throw new AssertionError("Signing in kept more than it read: " + loginStatus);
                // friends' spaces aren't kept, as keeping them current would tell the network who they are
                long owners = ((List<Map<String, Object>>) loginStatus.get("writers")).stream()
                        .map(w -> w.get("owner"))
                        .distinct()
                        .count();
                if (owners != 1)
                    throw new AssertionError("Signing in kept writers of other owners: " + loginStatus);
                System.out.println("  ok   what signing in read is kept: " + loginStatus);

                menuAction(d, "offline-pinned.bin", "#make-available-offline");
                awaitStatus(proxyPort, proxyDir, 1);
                expectMenuItem(d, "offline-pinned.bin", "#remove-offline-access");
                System.out.println("  ok   pinned, and its menu now offers to remove offline access");

                menuAction(d, "offline-other.bin", "#make-available-offline");
                awaitStatus(proxyPort, proxyDir, 2);
                menuAction(d, "offline-other.bin", "#remove-offline-access");
                awaitStatus(proxyPort, proxyDir, 1);
                expectMenuItem(d, "offline-other.bin", "#make-available-offline");
                expectMenuItem(d, "offline-pinned.bin", "#remove-offline-access");
                System.out.println("  ok   a second pin removed again, the first kept");

                // a row listed and not filled in yet, as every row is for a moment after the folder is read
                d.script("window.__drive.currentDir.getChildrenFromCaps = () => peergos.shared.util.Futures.incomplete(); window.__drive.updateFiles(); return 1;");
                d.waitForScript("a row still filling in", "window.__drive.files.some(f => f.isWrapper)", 30_000);
                expectMenuItem(d, "offline-pinned.bin", "#remove-offline-access");
                System.out.println("  ok   the menu of a row still filling in knows the file is pinned");
                Map<String, Object> status = status(proxyPort, proxyDir);
                long pinnedBytes = ((Number) status.get("size")).longValue();
                if (pinnedBytes < SIZE)
                    throw new AssertionError("Only " + pinnedBytes + " bytes pinned for a " + SIZE + " byte file: " + status);
                // the removed pin's data mustn't stay, kept by signing in having listed it
                if (pinnedBytes > SIZE + 1024 * 1024)
                    throw new AssertionError(pinnedBytes + " bytes pinned for one " + SIZE + " byte file and a sign in: " + status);
                System.out.println("  ok   " + pinnedBytes + " bytes pinned: " + status);

                System.out.println("stopping the server, and clearing the proxy's block cache");
                server.close();
                server = null;
                stop(proxy);
                deleteTree(proxyDir.resolve(Paths.get("blocks", "cache")));
                proxy = startProxy(serverDir, target, proxyPort, proxyDir);

                String path = "/" + me.name() + "/offline-pinned.bin";
                Page.resolve(d, path);
                Page.download(d, path);
                Downloads.Result result = Downloads.await(downloads, "offline-pinned.bin", 300_000, 15_000);
                System.out.println("  downloaded offline: " + result);
                Downloads.assertMatches(result, pinnedSource, SIZE);
                System.out.println("  ok   all " + SIZE + " bytes read offline, hash matches the source");
                screenshot(d, "offline-downloaded.png");

                String otherPath = "/" + me.name() + "/offline-other.bin";
                boolean otherResolved;
                try {
                    Page.resolve(d, otherPath);
                    otherResolved = true;
                } catch (IllegalStateException e) {
                    otherResolved = false;
                    System.out.println("  the unpinned file can't be resolved offline: " + e.getMessage());
                }
                if (otherResolved) {
                    Page.download(d, otherPath);
                    Downloads.Result other = Downloads.await(downloads, "offline-other.bin", 60_000, 15_000);
                    if (other.path != null && Files.exists(other.path) && Files.size(other.path) == SIZE
                            && Downloads.sha256(other.path).equals(Downloads.sha256(otherSource)))
                        throw new AssertionError("The unpinned file downloaded offline too, so the test shows nothing about pinning");
                }
                System.out.println("  ok   the file whose pin was removed is not available offline");

                System.out.println("signing in again on a fresh page, still offline");
                d.navigate("http://localhost:" + proxyPort + "/");
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                long signInStart = System.currentTimeMillis();
                Page.login(d, me.name(), me.password());
                Page.gotoDrive(d);
                d.waitUntil("a tile for offline-pinned.bin", () -> Boolean.TRUE.equals(d.scriptQuiet(
                        "return [...document.querySelectorAll('.grid-card .card__name')]"
                        + ".some(n => n.textContent.trim() === 'offline-pinned.bin')")), 60_000);
                screenshot(d, "offline-signed-in.png");
                System.out.println("  ok   signed in offline and listed the drive in " + (System.currentTimeMillis() - signInStart) + " ms");
            }
            System.out.println("PASS");
        } catch (Throwable t) {
            System.out.println("proxy log:\n" + tail(proxyDir.resolve("proxy.log"), 40));
            throw t;
        } finally {
            if (proxy != null)
                stop(proxy);
            if (server != null)
                server.close();
        }
    }

    private static Process startProxy(Path serverDir, String target, int port, Path dataDir) throws IOException {
        List<String> cmd = List.of("java", "-jar", "Peergos.jar", "proxy",
                "-server-url", target,
                "-port", Integer.toString(port),
                "-log-to-console", "true",
                "PEERGOS_PATH", dataDir.toString());
        Process p = new ProcessBuilder(cmd)
                .directory(serverDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(dataDir.resolve("proxy.log").toFile()))
                .start();
        long end = System.currentTimeMillis() + 120_000;
        while (System.currentTimeMillis() < end) {
            if (! p.isAlive())
                throw new IllegalStateException("proxy exited with " + p.exitValue() + "\n" + tail(dataDir.resolve("proxy.log"), 40));
            try {
                HttpURLConnection c = (HttpURLConnection) URI.create("http://localhost:" + port + "/").toURL().openConnection();
                c.setConnectTimeout(2000);
                c.setReadTimeout(5000);
                if (c.getResponseCode() == 200)
                    return p;
            } catch (IOException e) {
                // not listening yet
            }
            WebDriver.sleep(500);
        }
        throw new IllegalStateException("proxy never came up\n" + tail(dataDir.resolve("proxy.log"), 40));
    }

    private static void signIn(WebDriver d, int proxyPort, Path proxyDir, Fixtures.Account me) throws Exception {
        String launch = LocalApiAuth.post(proxyPort, proxyDir, Constants.LOCAL_AUTH + "launch-url").trim();
        d.navigate(launch);
        d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
        Page.login(d, me.name(), me.password());
        Page.gotoDrive(d);
    }

    static final Path SHOTS = Paths.get(System.getProperty("shots.dir", System.getProperty("java.io.tmpdir")));

    static void screenshot(WebDriver d, String name) {
        try {
            if (d instanceof MarionetteDriver m) {
                Path out = SHOTS.resolve(name);
                Files.write(out, m.screenshot());
                System.out.println("  screenshot " + out);
            }
        } catch (Exception e) {
            System.out.println("  no screenshot: " + e.getMessage());
        }
    }

    /** By a real click on the tile's menu button */
    private static void openMenu(WebDriver d, String name) {
        d.script("document.querySelectorAll('.drive-menu, .pg-menu').forEach(m => m.blur()); return 1;");
        d.scriptQuiet("if (window.__drive) window.__drive.closeMenu(); return 1;");
        d.waitUntil("a tile for " + name, () -> Boolean.TRUE.equals(d.scriptQuiet(
                "document.querySelectorAll('[data-pg-test]').forEach(e => e.removeAttribute('data-pg-test'));"
                + "const card = [...document.querySelectorAll('.grid-card')].find(c =>"
                + "  c.querySelector('.card__name').textContent.trim() === arguments[0]);"
                + "if (! card) return false;"
                + "card.setAttribute('data-pg-test', 'menu'); return true;", name)), 120_000);
        Object button = d.find("[data-pg-test=menu] .card__menu");
        if (button == null)
            throw new IllegalStateException("No menu button on the tile for " + name);
        d.click(button);
    }

    private static void expectMenuItem(WebDriver d, String name, String css) {
        openMenu(d, name);
        String other = css.equals("#make-available-offline") ? "#remove-offline-access" : "#make-available-offline";
        d.waitForScript(css + " in the menu for " + name, "document.querySelector('" + css + "')", 30_000);
        if (d.scriptQuiet("return !!document.querySelector('" + other + "')") == Boolean.TRUE)
            throw new AssertionError("The menu for " + name + " shows both " + css + " and " + other);
        d.script("window.__drive.closeMenu(); return 1;");
        WebDriver.sleep(300);
    }

    private static void menuAction(WebDriver d, String name, String css) {
        openMenu(d, name);
        try {
            d.waitForScript(css + " in the menu for " + name, "document.querySelector('" + css + "')", 30_000);
        } catch (IllegalStateException e) {
            System.out.println("  menu state: " + d.scriptQuiet("const vm = window.__drive; return JSON.stringify({"
                    + "viewMenu: vm.viewMenu, allow: vm.allowMakeAvailableOffline, pinned: vm.offlinePinned,"
                    + "loggedIn: vm.isLoggedIn, archive: vm.archive != null, selected: vm.selectedFiles.length,"
                    + "host: window.location.hostname, items: [...document.querySelectorAll('li[id]')].map(l => l.id)})"));
            throw e;
        }
        screenshot(d, "offline-menu-" + css.substring(1) + "-" + name + ".png");
        d.click(d.find(css));
        WebDriver.sleep(3000);
        screenshot(d, "offline-after-" + css.substring(1) + "-" + name + ".png");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> status(int port, Path dir) throws Exception {
        return (Map<String, Object>) JSONParser.parse(LocalApiAuth.post(port, dir, Constants.OFFLINE + "status"));
    }

    /** Waits for this many pins, every writer they touch resolved against its current root */
    private static void awaitStatus(int port, Path dir, int pins) throws Exception {
        long end = System.currentTimeMillis() + 300_000;
        Map<String, Object> status = null;
        while (System.currentTimeMillis() < end) {
            status = status(port, dir);
            List<Map<String, Object>> writers = (List<Map<String, Object>>) status.get("writers");
            boolean synced = writers.stream().allMatch(w -> Boolean.TRUE.equals(w.get("synced")));
            if (((Number) status.get("pins")).intValue() == pins && synced && ! writers.isEmpty())
                return;
            WebDriver.sleep(1000);
        }
        throw new AssertionError("Offline status never reached " + pins + " synced pins: " + status);
    }

    private static void awaitLogin(int port, Path dir) throws Exception {
        long end = System.currentTimeMillis() + 120_000;
        Map<String, Object> status = null;
        while (System.currentTimeMillis() < end) {
            status = status(port, dir);
            List<Map<String, Object>> writers = (List<Map<String, Object>>) status.get("writers");
            if (((Number) status.get("logins")).intValue() == 1 && ! writers.isEmpty()
                    && writers.stream().allMatch(w -> Boolean.TRUE.equals(w.get("synced"))))
                return;
            WebDriver.sleep(1000);
        }
        throw new AssertionError("What signing in read was never kept: " + status);
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static void stop(Process p) throws InterruptedException {
        p.destroy();
        if (! p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS))
            p.destroyForcibly().waitFor();
    }

    private static void deleteTree(Path dir) throws IOException {
        if (! Files.exists(dir))
            return;
        try (var paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    private static String tail(Path log, int lines) {
        try {
            List<String> all = Files.readAllLines(log);
            return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
        } catch (IOException e) {
            return "(no log: " + e.getMessage() + ")";
        }
    }
}
