import java.nio.file.*;

/** An app asking to save a file gets a prompt for its name, whose button said "ok", as typed in the code: every
 *  other prompt says OK, translated, but this one named no action of its own and showed the default.
 *
 *  Usage: java -cp ../server/Peergos.jar SavePromptTest.java [engine] [peergos url]
 */
public class SavePromptTest {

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
        try {
            Fixtures.Account me = Fixtures.account(url);
            AppFolderGrantTest.installApp(jar, url, me.name(), me.password(), true);
            try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-saveprompt-"), headless)) {
                d.navigate(url + "/");
                Page.login(d, me.name(), me.password());
                AppFolderGrantTest.launch(d);
                AppFolderGrantTest.inApp(d, "window.run('save', 'POST', '/peergos-api/v0/save/note.txt', 'hello'); return 1;");
                d.waitForScript("the prompt for the file's name", "!!document.querySelector('.app-prompt #prompt-button-id')", 30_000);
                Object label = d.script("return document.querySelector('.app-prompt #prompt-button-id').textContent.trim();");
                Object expected = d.script("return window.__launcher.translate('PROMPT.OK');");
                if (! expected.equals(label))
                    throw new AssertionError("The save prompt's button should say " + expected + ", as every other prompt's does, but says " + label);
                System.out.println("  ok   the save prompt's button says " + label);

                d.script("[...document.querySelectorAll('.app-prompt button')]"
                        + ".find(b => b.textContent.trim() === window.__launcher.translate('PROMPT.CANCEL')).click(); return 1;");
                d.waitForScript("the prompt closed", "!document.querySelector('.app-prompt')", 10_000);
                System.out.println("PASS");
            }
        } finally {
            if (own != null)
                own.close();
        }
    }
}
