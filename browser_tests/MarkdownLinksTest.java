import java.nio.file.*;
import java.util.*;

/** Renders a markdown file in the markup viewer and follows its links.
 *
 *  The viewer runs in an iframe on the markup-viewer subdomain and cannot read the drive itself:
 *  the app intercepts link clicks, posts navigateTo to the parent with the resolved pathname, and
 *  the parent finds the file, reads it, and posts the text back. So a broken link does not 404 -
 *  the viewer simply keeps showing the previous document, which looks like nothing happened.
 *  Each hop therefore asserts on the newly rendered text.
 *
 *  Both link shapes are covered: a sibling in the same directory, and one in a subdirectory,
 *  because they take different routes through calculatePath.
 *
 *  A page's text doesn't wait for the script that draws its maths, which is large and may not come.
 *
 *  Usage: java -cp ../server/Peergos.jar MarkdownLinksTest.java [engine] [url]
 */
public class MarkdownLinksTest {
    static Fixtures.Account me;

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
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Path jar = serverDir.resolve("Peergos.jar");

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);

        String folder = "mdtest-" + System.currentTimeMillis();
        Path dir = Temp.directory("peergos-md-");
        Path index = dir.resolve("index.md");
        Path sibling = dir.resolve("sibling.md");
        Path child = dir.resolve("child.md");
        Files.writeString(index, String.join("\n",
                "# Index page",
                "",
                "[go to the sibling](sibling.md)",
                ""));
        // the second hop starts from here, so the subdirectory link lives on this page: after
        // following a link the viewer is showing the target, and index.md's links are gone
        Files.writeString(sibling, String.join("\n",
                "# Sibling page",
                "",
                "reached the sibling, $x^2$ of them",
                "",
                "[go to the child](sub/child.md)",
                ""));
        Files.writeString(child, "# Child page\n\nreached the child in a subdirectory\n");

        Path downloads = Temp.directory("peergos-md-dl-");
        try {
            Fixtures.commands(jar, url, me.name(), me.password(),
                    "mkdir " + folder,
                    "cd " + folder,
                    "put " + index.toAbsolutePath(),
                    "put " + sibling.toAbsolutePath(),
                    "mkdir sub",
                    "cd sub",
                    "put " + child.toAbsolutePath());
            Fixtures.awaitListing(jar, url, me.name(), me.password(), folder,
                    120_000, "index.md", "sibling.md", "sub");
            Fixtures.awaitListing(jar, url, me.name(), me.password(), folder + "/sub",
                    120_000, "child.md");

            try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
                d.navigate(url + "/");
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                Page.gotoDrive(d);

                // changePath takes a whole path, and the store's path starts with the username,
                // so a bare folder name navigates to the wrong place and silently spins
                d.script("window.__drive.changePath(window.__drive.getPath + arguments[0]);", folder);
                d.waitForScript("the fixture folder to open",
                        "window.__drive.currentDir && window.__drive.currentDir.getName() === "
                                + "'" + folder + "'", 120_000);
                Page.waitForInDrive(d, "index.md", 60_000);

                // firefox's driver can keep the maths script from coming
                if (d instanceof MarionetteDriver)
                    ((MarionetteDriver) d).chromeScript("window.__noMaths = true; Services.obs.addObserver(s => {"
                            + " if (window.__noMaths && s.QueryInterface(Ci.nsIHttpChannel).URI.filePath.endsWith('/tex-chtml.js'))"
                            + " s.cancel(Cr.NS_ERROR_ABORT); }, 'http-on-modify-request'); return 1;");

                // openFileOrDir, not openInApp: the markup viewer reads its filename from the
                // url in created() via getPropsFromUrl, so setting showMarkupViewer without
                // updating history leaves it mounted with nothing to load.
                System.out.println("opening index.md in the markup viewer");
                d.script("window.__drive.openFileOrDir('markdown', window.__drive.getPath,"
                        + " {filename: 'index.md'}, true);");
                requireRendered(d, "Index page", RENDER_TIMEOUT);
                System.out.println("  index.md rendered");
                if (d instanceof MarionetteDriver) {
                    ((MarionetteDriver) d).chromeScript("window.__noMaths = false; return 1;");
                    System.out.println("  ok   a page shows its text without the maths script");
                }

                follow(d, "go to the sibling", "Sibling page", "reached the sibling");
                d.switchToFrame("#md-editor");
                d.waitForScript("the maths to be drawn", "document.querySelector('mjx-container')", RENDER_TIMEOUT);
                d.switchToTop();
                System.out.println("  followed the same directory link, sibling.md rendered");

                follow(d, "go to the child", "Child page", "reached the child in a subdirectory");
                System.out.println("  followed the subdirectory link, sub/child.md rendered");
                // and the subdirectory page resolved relative to its own directory, not the root

                System.out.println("  ok   both links resolved and rendered");
                System.out.println("PASS");
            }
        } finally {
            if (own != null)
                own.close();
        }
    }

    /** Clicks a link inside the viewer frame and waits for the next document to render. */
    private static void follow(WebDriver d, String linkText, String heading, String body) {
        frame(d);
        d.switchToFrame("#md-editor");
        try {
            Object clicked = d.script("const wanted = arguments[0];" +
                    "const a = [...document.querySelectorAll('a')]" +
                    "  .find(x => x.textContent.trim() === wanted);" +
                    "if (a) { a.click(); return true; } return false;", linkText);
            if (! Boolean.TRUE.equals(clicked))
                throw new AssertionError("No link '" + linkText + "' in the rendered markdown");
        } finally {
            d.switchToTop();
        }
        // the parent tears the iframe down and rebuilds it for each document
        requireRendered(d, heading, RENDER_TIMEOUT);
        frame(d);
        d.switchToFrame("#md-editor");
        try {
            String text = String.valueOf(d.script("return document.body.innerText"));
            if (! text.contains(body))
                throw new AssertionError("Expected '" + body + "' after following '" + linkText
                        + "', got: " + text.replace("\n", " | "));
        } finally {
            d.switchToTop();
        }
    }

    /** The same allowance the rest of the suite gives a slow runner: the viewer tears its
     *  frame down and builds a new one for every document, and on a loaded runner fetching
     *  the app's bundle again has been seen to take minutes rather than seconds. The wait
     *  ends as soon as the page is there, so the ceiling costs a healthy run nothing. */
    private static final long RENDER_TIMEOUT =
            "1".equals(System.getenv("PEERGOS_TEST_SLOW")) ? 360_000 : 120_000;

    private static Object frame(WebDriver d) {
        return d.waitUntil("the markup viewer frame", () -> d.find("#md-editor"), RENDER_TIMEOUT);
    }

    /** Waits until the frame shows the heading, since the viewer keeps the old document up
     *  while the next one is being fetched. */
    private static void requireRendered(WebDriver d, String heading, long timeoutMillis) {
        try {
            requireRenderedOrThrow(d, heading, timeoutMillis);
        } catch (RuntimeException e) {
            // A document that never arrived and one that arrived and did not render look the
            // same from outside, so say what the frame shows and what the viewer thinks it is
            // showing.
            if (d.find("#md-editor") != null) {
                d.switchToFrame("#md-editor");
                try {
                    System.out.println("  frame shows: " + d.scriptQuiet("return ["
                            + "'href=' + location.href,"
                            + "'readyState=' + document.readyState,"
                            + "'text=' + (document.body ? document.body.innerText"
                            + "   .replace(/\\s+/g, ' ').slice(0, 120) : '')"
                            + "].join(' ')"));
                } finally {
                    d.switchToTop();
                }
            }
            // Searched from the drive rather than the dom: a viewer's root element can be
            // shared with its parent, and only one component is recorded on an element.
            System.out.println("  the viewer holds: " + d.scriptQuiet("return (() => {"
                    + "  let v = null;"
                    + "  const stack = [window.__drive];"
                    + "  while (stack.length > 0 && v == null) {"
                    + "    const c = stack.pop();"
                    + "    if (! c) continue;"
                    + "    if (typeof c.goToPage === 'function') { v = c; break; }"
                    + "    for (const kid of " + Page.VUE + ".children(c)) stack.push(kid);"
                    + "  }"
                    + "  if (! v) return 'no markup viewer mounted';"
                    + "  const f = document.getElementById('md-editor');"
                    + "  return ['file=' + v.currFilename, 'path=' + v.currPath,"
                    + "          'spinner=' + v.showSpinner,"
                    + "          'target=' + (v.targetFile ? v.targetFile.getName() : null),"
                    // the attribute, not the loaded url: a src never assigned and one assigned
                    // but never fetched both leave the frame showing about:blank
                    + "          'frameSrc=' + (f ? f.getAttribute('src') : 'no frame'),"
                    + "          'frameReady=' + v.isIframeInitialised"
                    + "         ].join(' ');"
                    + "})()"));
            if (d instanceof MarionetteDriver)
                System.out.println(((MarionetteDriver) d).loadReport());
            throw e;
        }
    }

    private static void requireRenderedOrThrow(WebDriver d, String heading, long timeoutMillis) {
        d.waitUntil("'" + heading + "' to render", () -> {
            Object f = d.find("#md-editor");
            if (f == null)
                return false;
            d.switchToFrame("#md-editor");
            try {
                Object text = d.scriptQuiet("return document.body.innerText");
                return text != null && String.valueOf(text).contains(heading);
            } finally {
                d.switchToTop();
            }
        }, timeoutMillis);
    }
}
