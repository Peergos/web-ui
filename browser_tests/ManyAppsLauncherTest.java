import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.user.UserContext;
import peergos.shared.user.fs.AsyncReader;
import peergos.shared.user.fs.FileWrapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** The launcher with many apps installed, over a network with some latency: every tile shows,
 *  every icon arrives - one kept in a folder under assets too - and how long each took is printed.
 *  The icons were read one after another, and the grid shown only once all were in. Then a check
 *  for updates, which read the apps' sources one after another too, flags just the newer ones.
 *
 *  Usage: java -cp ../server/Peergos.jar ManyAppsLauncherTest.java [engine] [peergos url]
 */
public class ManyAppsLauncherTest {

    static final String PASSWORD = "testpassword";
    static final int APPS = Integer.getInteger("apps", 24);
    static final int LATENCY_MILLIS = Integer.getInteger("latency.ms", 50);
    static final String NESTED = "app0";
    // apps whose source has a newer version, the same one, or isn't there
    static final Set<Integer> NEWER = Set.of(3, 7), SAME = Set.of(5), GONE = Set.of(9);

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
        String upstream = own != null ? own.url() : given;
        String user = seed(upstream);
        Proxy proxy = new Proxy(0, URI.create(upstream));
        proxy.start();
        String url = "http://localhost:" + proxy.port();
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-many-apps-"), headless)) {
            d.setWindowRect(1280, 900);
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            proxy.configure(LATENCY_MILLIS, 0, 0);
            Page.login(d, user, PASSWORD);
            Page.gotoDrive(d);

            long start = System.currentTimeMillis();
            Page.gotoView(d, "Launcher", "launchAppFromUI", "__launcher");
            d.waitForScript("all " + APPS + " tiles", "document.querySelectorAll('.app-grid-item').length >= " + APPS, 300_000);
            long tiles = System.currentTimeMillis() - start;
            d.waitForScript("every icon", "document.querySelectorAll('.app-grid-item .app-icon img').length >= " + APPS, 300_000);
            long icons = System.currentTimeMillis() - start;
            System.out.println("  " + APPS + " apps at " + LATENCY_MILLIS + "ms latency: tiles after " + tiles + "ms, every icon after " + icons + "ms");

            List<?> srcs = (List<?>) d.script("return [...document.querySelectorAll('.app-grid-item')]"
                    + ".map(a => a.getAttribute('aria-label') + '=' + ((a.querySelector('.app-icon img') || {}).src || ''));");
            List<String> missing = new ArrayList<>();
            for (Object s : srcs) {
                String[] parts = String.valueOf(s).split("=", 2);
                if (! parts[1].startsWith("data:image/"))
                    missing.add(parts[0]);
            }
            if (srcs.size() != APPS || ! missing.isEmpty())
                throw new AssertionError("FAIL: " + srcs.size() + " tiles, without an image icon: " + missing);
            System.out.println("  ok   every tile has its icon, " + NESTED + "'s from a folder under assets too");

            d.script("[...document.querySelectorAll('button.pg-btn')].find(b => b.getAttribute('onclick') == null"
                    + " && window.__launcher.translate('LAUNCHER.UPDATE') === b.textContent.trim()).click(); return 1;");
            d.waitForScript("the update check", "!!window.__launcher.updateMessage && !window.__launcher.showSpinner", 120_000);
            Object message = d.script("return window.__launcher.updateMessage;");
            List<?> flagged = (List<?>) d.script("return window.__launcher.appsList.filter(a => a.updateAvailable).map(a => a.name).sort();");
            List<String> expected = NEWER.stream().map(i -> "app" + i).sorted().toList();
            if (! "2 have updates".equals(message) || ! expected.equals(flagged))
                throw new AssertionError("FAIL: update check said '" + message + "' and flagged " + flagged + ", not " + expected);
            System.out.println("  ok   checking for updates reads every source at once and flags just the newer ones " + flagged);
        } finally {
            proxy.stop();
            if (own != null)
                own.close();
        }
        System.out.println("PASS");
    }

    static String seed(String url) throws Exception {
        String user = "many" + (System.currentTimeMillis() % 100000);
        Crypto crypto = Builder.initCrypto();
        // as the CLI does, so the icons get the thumbnails the launcher shows
        peergos.server.util.JvmThumbnailer.initJava();
        NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
        UserContext u = UserContext.signUp(user, PASSWORD, "", network, crypto).join();
        mkdir(u, crypto, "/" + user, ".apps");
        for (int i = 0; i < APPS; i++) {
            String name = "app" + i;
            String icon = name.equals(NESTED) ? "img/icon.png" : "icon.png";
            String dir = "/" + user + "/.apps/" + name;
            boolean sourced = NEWER.contains(i) || SAME.contains(i) || GONE.contains(i);
            String source = sourced ? "/" + user + "/sources/" + name : "";
            mkdir(u, crypto, "/" + user + "/.apps", name);
            put(u, crypto, dir, "peergos-app.json", manifest(i, "1.0.0", source, icon));
            if (NEWER.contains(i) || SAME.contains(i)) {
                if (u.getByPath("/" + user + "/sources").join().isEmpty())
                    mkdir(u, crypto, "/" + user, "sources");
                mkdir(u, crypto, "/" + user + "/sources", name);
                put(u, crypto, source, "peergos-app.json", manifest(i, NEWER.contains(i) ? "1.1.0" : "1.0.0", "", icon));
            }
            mkdir(u, crypto, dir, "assets");
            put(u, crypto, dir + "/assets", "index.html", ("<!doctype html><title>App " + i + "</title>").getBytes(StandardCharsets.UTF_8));
            String iconDir = dir + "/assets";
            if (icon.contains("/")) {
                mkdir(u, crypto, iconDir, "img");
                iconDir += "/img";
            }
            put(u, crypto, iconDir, "icon.png", png(i));
        }
        return user;
    }

    static byte[] manifest(int i, String version, String source, String icon) {
        return String.join("\n",
                "{", "  \"schemaVersion\": \"1\",", "  \"displayName\": \"App " + i + "\",", "  \"name\": \"app" + i + "\",",
                "  \"version\": \"" + version + "\",", "  \"author\": \"test\",", "  \"folderAction\": false,",
                "  \"description\": \"a test app\",", "  \"source\": \"" + source + "\",", "  \"launchable\": true,",
                "  \"appIcon\": \"" + icon + "\",",
                "  \"fileExtensions\": [],", "  \"mimeTypes\": [],", "  \"fileTypes\": [],", "  \"permissions\": []", "}", "").getBytes(StandardCharsets.UTF_8);
    }

    static byte[] png(int i) throws Exception {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = image.createGraphics();
        g.setColor(java.awt.Color.getHSBColor(i / (float) APPS, 0.6f, 0.8f));
        g.fillRect(0, 0, 64, 64);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static void mkdir(UserContext u, Crypto crypto, String parent, String name) {
        u.getByPath(parent).join().get().mkdir(name, u.network, false, Optional.empty(), crypto).join();
    }

    static void put(UserContext u, Crypto crypto, String dir, String name, byte[] data) {
        FileWrapper parent = u.getByPath(dir).join().get();
        parent.uploadOrReplaceFile(name, new AsyncReader.ArrayBacked(data), 0, data.length, u.network, crypto, x -> {}).join();
    }
}
