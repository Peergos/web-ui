import java.nio.file.*;
import java.util.*;

/** What a closed viewer does to the next file. The text and pdf viewers waited for their frame by its id, open
 *  or not, so one closed at once took the next file's frame for its own: a text was put in the next one's editor,
 *  where Save wrote it over that file, and a Save of the next pdf went over the closed one too. A markdown page
 *  closed while it was still being read put its frame beside the next page's, and one left by Back went on
 *  following the next page's links, and left a spinner over the page they led to. The same file didn't open again
 *  after Back. And ten seconds after it was opened, a closed viewer still warned that its frame had not answered.
 *
 *  Usage: java -cp ../server/Peergos.jar ViewerClosedEarlyTest.java [engine] [url]
 */
public class ViewerClosedEarlyTest {

    static final String FOLDER = "early-" + System.currentTimeMillis() % 1_000_000;
    static final String OPEN = "const v = window.__drive;"
            + " const open = name => { v.selectedFiles = v.files.filter(f => f.getName() === name); v.openFile(); }; open(arguments[0]);";
    static final String ERRORS = "[...document.querySelectorAll('.Vue-Toastification__toast--error')].map(t => t.textContent.trim()).join(' / ')";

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
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        try {
            Fixtures.Account me = Fixtures.account(url);
            Path files = Temp.directory("peergos-early-files-");
            Path wrong = Files.writeString(files.resolve("wrong.txt"), "the wrong file\n");
            Path right = Files.writeString(files.resolve("right.txt"), "the right file\n");
            Path page = Files.writeString(files.resolve("page.md"), "# a page\n");
            Path next = Files.writeString(files.resolve("next.md"), "# the next page\n\n[a page](page.md)\n");
            Path pdf = Files.write(files.resolve("paper.pdf"), PdfRenderTest.minimalPdf("a paper"));
            Path other = Files.write(files.resolve("other.pdf"), PdfRenderTest.minimalPdf("another paper"));
            Fixtures.uploadInto(serverDir.resolve("Peergos.jar"), url, me.name(), me.password(), FOLDER,
                    List.of(wrong, right, page, next, pdf, other));
            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-early-"), headless)) {
                d.navigate(url + "/");
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
                Page.login(d, me.name(), me.password());
                Page.gotoDrive(d);
                Page.openPath(d, "/" + me.name() + "/" + FOLDER, FOLDER);
                for (String name : List.of("wrong.txt", "right.txt", "page.md", "next.md", "paper.pdf", "other.pdf"))
                    Page.waitForInDrive(d, name, 120_000);

                openAndClose(d, "wrong.txt", "#editor");
                d.script(OPEN + " return 1;", "right.txt");
                d.waitForScript("the editor", "document.querySelector('#editor')", 60_000);
                String texts = "[...document.querySelectorAll('.CodeMirror')].map(e => e.CodeMirror.getValue().trim()).join(' + ')";
                d.switchToFrame("#editor");
                d.waitForScript("the text", texts, 60_000);
                // the closed one looked for a frame a second after it was opened
                WebDriver.sleep(3_000);
                Object shown = d.script("return " + texts + ";");
                d.switchToTop();
                if (! "the right file".equals(shown))
                    throw new AssertionError("right.txt opened after wrong.txt was closed should show its own text, but shows: " + shown);
                d.script("window.__drive.showDrive(); return 1;");
                d.waitForScript("the editor closed", "! document.querySelector('.pg-viewer')", 30_000);
                System.out.println("  ok   a text file closed at once puts nothing in the next one's editor");

                openAndClose(d, "paper.pdf", "#pdf");
                d.script(OPEN + " return 1;", "other.pdf");
                d.waitForScript("the pdf viewer", "document.querySelector('#pdf')", 60_000);
                d.switchToFrame("#pdf");
                d.waitForScript("the pdf", "window.PDFViewerApplication && PDFViewerApplication.pdfDocument", 180_000);
                // the closed one looked for a frame half a second after it was opened
                WebDriver.sleep(3_000);
                // what the frame's own Save sends
                d.script("PDFViewerApplication.pdfDocument.getData().then(b => window.parent.postMessage({action: 'save', bytes: b}, '*')); return 1;");
                d.switchToTop();
                String saved = "document.querySelectorAll('.Vue-Toastification__toast--success').length";
                d.waitForScript("the pdf saved", saved, 60_000);
                WebDriver.sleep(3_000);
                Object saves = d.script("return " + saved + ";");
                if (! "1".equals(saves.toString()))
                    throw new AssertionError("One Save in other.pdf, opened after paper.pdf was closed, should save one file, but saved: " + saves);
                d.script("window.__drive.showDrive(); return 1;");
                d.waitForScript("the pdf closed", "! document.querySelector('.pg-viewer')", 30_000);
                System.out.println("  ok   a pdf closed at once is not saved over by the next one's Save");

                // closed while it is still being read, and the next one opened as soon as it is
                d.script(OPEN + " let closed = false; const watch = setInterval(() => {"
                        + " if (! closed && document.querySelector('.pg-viewer')) { closed = true; v.showDrive(); }"
                        + " else if (closed && ! v.showMarkupViewer) { clearInterval(watch); open(arguments[1]); } }, 2); return 1;", "page.md", "next.md");
                requireOnlyPage(d, "next.md", "the next page", "opened after page.md was closed");
                System.out.println("  ok   a markdown page closed at once is not put beside the next one");

                // left by Back, not by the viewer's own button
                d.script("history.back(); return 1;");
                d.waitForScript("the page closed", "! document.querySelector('.pg-viewer')", 30_000);
                d.script(OPEN + " return 1;", "next.md");
                requireOnlyPage(d, "next.md", "the next page", "opened again after Back");
                d.switchToFrame("#md-editor");
                d.script("document.querySelector('a').click(); return 1;");
                d.switchToTop();
                requireOnlyPage(d, "page.md", "a page", "after following the link to it");
                d.script("history.back(); return 1;");
                requireOnlyPage(d, "next.md", "the next page", "after Back from the page it links to");
                d.script("window.__drive.showDrive(); return 1;");
                d.waitForScript("the page closed", "! document.querySelector('.pg-viewer')", 30_000);
                System.out.println("  ok   a markdown page left by Back opens again, and does not follow the next one's links");

                Object before = d.script("return " + ERRORS + ";");
                openAndClose(d, "wrong.txt", "#editor");
                openAndClose(d, "paper.pdf", "#pdf");
                openAndClose(d, "page.md", "#md-editor");
                WebDriver.sleep(11_000);
                Object said = d.script("return " + ERRORS + ";");
                if (! before.equals(said))
                    throw new AssertionError("Viewers closed at once should say nothing afterwards, but the drive shows: " + said);
                System.out.println("  ok   a text, a pdf and a markdown viewer closed at once say nothing ten seconds later");
                System.out.println("PASS");
            }
        } finally {
            if (own != null)
                own.close();
        }
    }

    static void requireOnlyPage(WebDriver d, String name, String heading, String when) {
        d.waitForScript(name + " " + when, "document.querySelector('#md-editor') && document.querySelector('#md-editor').style.visibility !== 'hidden'"
                + " && document.querySelector('.pg-viewer__title').textContent === '" + name + "'", 60_000);
        WebDriver.sleep(3_000);
        Object pages = d.script("return document.querySelectorAll('#md-container iframe').length;");
        // a viewer left listening shows the page first, and this one's spinner then stays
        if (Boolean.TRUE.equals(d.script("return !! document.querySelector('.pg-viewer .pg-spinner:not([hidden])');")))
            throw new AssertionError(name + " " + when + " should have no spinner left over it");
        d.switchToFrame("#md-container iframe");
        Object shown = d.script("const h = document.querySelector('h1'); return h ? h.textContent : 'nothing';");
        d.switchToTop();
        if (! "1".equals(pages.toString()) || ! heading.equals(shown))
            throw new AssertionError(name + " " + when + " should be the only page in its viewer, but there are " + pages
                    + ", the first of them: " + shown);
    }

    /** Closed by the page as soon as the viewer has a frame, so before the frame can have answered. */
    static void openAndClose(WebDriver d, String name, String frame) {
        d.script(OPEN + " window.__closed = false; const watch = setInterval(() => { if (document.querySelector(arguments[1])) {"
                + " clearInterval(watch); v.showDrive(); window.__closed = true; } }, 5); return 1;", name, frame);
        d.waitForScript("the viewer of " + name + " to have come and gone",
                "window.__closed && ! document.querySelector('.pg-viewer')", 60_000);
    }
}
