import peergos.shared.io.ipfs.api.JSONParser;

import java.io.*;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Firefox over Marionette, the protocol built into the browser.
 *
 *  Frames are length prefixed json, "<byte length>:<json>". A command is
 *  [0, messageId, name, params] and the reply [1, messageId, error, result]. The command names
 *  are W3C's, so this is the same vocabulary as HttpDriver, just a different envelope.
 */
public class MarionetteDriver implements WebDriver {

    private static final String ELEMENT_KEY = "element-6066-11e4-a52e-4f735466cecf";

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private Process browser;
    private String marker;
    private final java.util.function.Supplier<Browsers.Launched> relaunch;
    private int messageId = 0;
    private final List<String> frames = new ArrayList<>();
    private String recovery = "not attempted";
    private boolean firstLoad = true;
    // the size a test asked for, which a browser started in place of this one is given too
    private int[] windowSize;

    public MarionetteDriver(int port, Process browser) {
        this(port, browser, null);
    }

    public MarionetteDriver(int port, Process browser, String marker) {
        this(port, browser, marker, null);
    }

    /** relaunch, when given, starts another browser like this one: used once when a fresh
     *  browser's first load is lost, since that browser rarely recovers on its own. */
    public MarionetteDriver(int port, Process browser, String marker, java.util.function.Supplier<Browsers.Launched> relaunch) {
        this.browser = browser;
        this.marker = marker;
        this.relaunch = relaunch;
        attach(port);
    }

    private void attach(int port) {
        try {
            Socket s = null;
            long end = System.currentTimeMillis() + 60_000;
            while (s == null && System.currentTimeMillis() < end) {
                try {
                    s = new Socket("127.0.0.1", port);
                } catch (IOException e) {
                    WebDriver.sleep(250);
                }
            }
            if (s == null)
                throw new IllegalStateException("Firefox never opened marionette on port " + port);
            this.socket = s;
            this.socket.setSoTimeout(600_000);
            this.in = s.getInputStream();
            this.out = s.getOutputStream();
            readFrame(); // the server's handshake
            startSession();
            focusAWindow();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** Replaces the browser with a freshly launched one and attaches to it.
     *
     *  The replacement is probed, as Browsers.launch probes the first: on a windows runner a fresh
     *  browser can come up with its only window already gone, and nothing inside that browser gets
     *  it back. The old one is stopped with its children, since killing only the parent leaves
     *  its content processes to linger on a machine that is already struggling.
     */
    private void relaunchBrowser() {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // it is being replaced
            }
            HttpDriver.stop(browser, marker);
            Browsers.Launched l = relaunch.get();
            browser = l.process();
            marker = l.profile();
            frames.clear();
            messageId = 0;
            try {
                attach(l.port());
                command("WebDriver:ExecuteScript", Map.of("script", "return 1", "args", List.of()));
                if (windowSize != null)
                    setWindowRect(windowSize[0], windowSize[1]);
                return;
            } catch (RuntimeException unusable) {
                System.out.println("  the fresh browser came up with no window to drive, starting another ("
                        + unusable.getMessage() + ")");
            }
        }
    }

    /** Has the browser start a few processes before a test gets it, and throws when it can't. On a windows runner about
     *  one fresh browser in eighteen loses one of its first few and usually never starts another, so the page, app or
     *  download that needs the next one never comes. Each new tab takes the spare process firefox keeps ready, and
     *  firefox starts another. Five, because of 1330 browsers 75 were lost by the fifth and one after it. */
    void startProcesses() {
        String last = "";
        for (int n = 0; n < 5; n++) {
            String taken = last;
            last = waitUntil("firefox to start another process", () -> {
                String spare = String.valueOf(chromeScript("return ChromeUtils.requestProcInfo().then("
                        + "info => info.children.filter(c => c.type === 'preallocated').map(c => c.childID).join());"));
                return spare.isEmpty() || spare.equals(taken) ? null : spare;
            }, 15_000);
            chromeScript("gBrowser.addTab('about:blank', {triggeringPrincipal:"
                    + " Services.scriptSecurityManager.getSystemPrincipal(), inBackground: true, skipAnimation: true});");
        }
        chromeScript("for (const t of [...gBrowser.tabs]) if (t !== gBrowser.selectedTab) gBrowser.removeTab(t, {animate: false});");
    }

    /** Opens a session with the settings every navigation in the suite relies on. Used again
     *  when a session is rebuilt: a new session starts from marionette's defaults, which wait
     *  for the load event for five minutes - the very hang the settings below are there for. */
    private void startSession() {
        // Eager: navigation is done once the document is parsed, not once every
        // subresource has settled. Every navigate in this suite is followed by a wait for
        // what the test actually needs, so the load event was only ever an extra thing to
        // hang on - and on a loaded windows runner it has hung, taking a page that was
        // there and usable for one that was never coming.
        try {
            command("WebDriver:NewSession", Map.of("capabilities",
                    Map.of("alwaysMatch", Map.of("pageLoadStrategy", "eager"))));
        } catch (RuntimeException unsupported) {
            command("WebDriver:NewSession", Map.of("capabilities", Map.of()));
        }
        // Long enough that a page which is merely slow is not read as a page that will
        // never come. Two minutes covers an ordinary machine; the runners flagged as slow
        // have been seen to spend six and a half minutes on a single test, and a load
        // that overran two of them there failed a test with nothing wrong with it.
        setPageLoadTimeout(pageLoadTimeout());
    }

    private static long pageLoadTimeout() {
        return "1".equals(System.getenv("PEERGOS_TEST_SLOW")) ? 300_000 : 120_000;
    }

    private void setPageLoadTimeout(long millis) {
        try {
            command("WebDriver:SetTimeouts", Map.of("pageLoad", millis));
        } catch (RuntimeException e) {
            // an older marionette without the command; the default stands
        }
    }

    @SuppressWarnings("unchecked")
    private synchronized Object command(String name, Map<String, Object> params) {
        try {
            int id = ++messageId;
            String msg = JSONParser.toString(Arrays.asList(0, id, name, params));
            byte[] body = msg.getBytes(StandardCharsets.UTF_8);
            out.write((body.length + ":").getBytes(StandardCharsets.UTF_8));
            out.write(body);
            out.flush();
            while (true) {
                List<Object> reply = (List<Object>) JSONParser.parse(readFrame());
                if (((Number) reply.get(0)).intValue() != 1)
                    continue;
                if (((Number) reply.get(1)).intValue() != id)
                    continue;
                Object error = reply.get(2);
                if (error != null)
                    throw new IllegalStateException("Marionette " + name + " -> " + describe(error));
                return reply.get(3);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** Points the session at a window that actually exists.
     *
     *  A fresh profile can end up with the session bound to a browsing context that is then
     *  discarded - an import or welcome window replacing the first one, which happens on windows
     *  and macos far more than on linux. Every later command then fails with "no such window",
     *  or hangs waiting for a page that is not in the window being polled.
     */
    @SuppressWarnings("unchecked")
    private void focusAWindow() {
        try {
            Object handles = command("WebDriver:GetWindowHandles", Map.of());
            List<Object> list = handles instanceof List ? (List<Object>) handles : List.of();
            // Newest first, and every candidate is probed: switching to a discarded context
            // succeeds, and only the command after it reports that nothing is there. Taking the
            // last handle on trust is how a recovery re-attaches to the same dead window each
            // time and spends its whole budget getting nowhere.
            for (int i = list.size() - 1; i >= 0; i--) {
                if (usable(String.valueOf(list.get(i))))
                    return;
            }
            openAWindow();
        } catch (RuntimeException e) {
            // nothing to switch to; the next command will report the real problem
        }
    }

    /** Opens a window and moves the session into it.
     *
     *  Escalated to rather than kept for the case where no handle answers at all: a window can
     *  run a script and still refuse to navigate, and re-focusing it then repeats a step that
     *  cannot work for as long as the budget lasts. Giving the session a window it opened itself
     *  is the only move that changes anything.
     */
    private void openAWindow() {
        try {
            Object created = command("WebDriver:NewWindow", Map.of("type", "tab", "focus", true));
            Object handle = created instanceof Map ? ((Map<?, ?>) created).get("handle") : null;
            if (handle == null)
                recovery = "opening a window returned no handle";
            else if (usable(String.valueOf(handle)))
                recovery = "opened a window";
            else
                recovery = "opened a window and it was not usable either";
        } catch (RuntimeException e) {
            recovery = "could not open a window (" + e.getMessage() + ")";
        }
    }

    /** Switching to a discarded context succeeds, so a window only counts once it runs something. */
    private boolean usable(String handle) {
        try {
            command("WebDriver:SwitchToWindow", Map.of("handle", handle));
            command("WebDriver:ExecuteScript", Map.of("script", "return 1", "args", List.of()));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Rebuilds the session on the connection we already have.
     *
     *  The last resort, and the only one left when the context is discarded: opening a window is
     *  itself a command against that context, so it fails the same way, and the session cannot
     *  talk about anything any more. Only listing windows still answers, because the parent
     *  process handles that one. The browser is alive, so a new session can attach to it.
     */
    private void restartSession() {
        boolean wasInFrame = ! frames.isEmpty();
        try {
            try {
                command("WebDriver:DeleteSession", Map.of());
            } catch (RuntimeException e) {
                // it is already unusable, which is why we are here
            }
            startSession();
            frames.clear();
            focusAWindow();
            recovery = "restarted the session";
        } catch (RuntimeException e) {
            recovery = "could not restart the session (" + e.getMessage() + ")";
            return;
        }
        if (wasInFrame)
            throw new FrameContextLost("The session was restarted while working inside "
                    + "a frame, so the document under test is gone", null);
    }

    private String windowSummary() {
        String process = browser == null ? "browser not ours to watch"
                : browser.isAlive() ? "browser alive" : "browser has exited";
        try {
            Object handles = command("WebDriver:GetWindowHandles", Map.of());
            List<?> list = handles instanceof List ? (List<?>) handles : List.of();
            return process + ", " + list.size() + " window handle(s)";
        } catch (RuntimeException e) {
            return process + ", window handles unavailable (" + e.getMessage() + ")";
        }
    }

    private static boolean isDiscardedWindow(RuntimeException e) {
        String message = String.valueOf(e.getMessage());
        return message.contains("no such window") || message.contains("discarded");
    }

    /** Runs a command, re-focusing a window and trying again while the context keeps going away.
     *
     *  Retried with a pause rather than once immediately: a browser that is still starting can
     *  replace its first context a moment after the session attached to it, so an instant retry
     *  lands on the same discarded context the first attempt did.
     */
    private Object commandWithRecovery(String name, Map<String, Object> params) {
        IllegalStateException last = null;
        int attempts = 0;
        boolean opened = false, restarted = false;
        // Bounded by time rather than by a count of attempts. A slow windows runner can still be
        // replacing the window it started with well after a handful of two second pauses have
        // run out, and giving up then reports a browser that was about to be perfectly usable.
        long end = System.currentTimeMillis()
                + ("1".equals(System.getenv("PEERGOS_TEST_SLOW")) ? 120_000 : 60_000);
        do {
            try {
                return command(name, params);
            } catch (IllegalStateException e) {
                if (! isDiscardedWindow(e))
                    throw e;
                last = e;
                WebDriver.sleep(2000);
                // An escalation, because repeating a step that has already failed is not a
                // recovery: re-focus, then open a window, then rebuild the session, then go back
                // to waiting. One attempt at a window, not three: opening one is itself a command
                // against the context that has gone, so when it fails it will keep failing, and
                // the attempts are better spent getting to the rebuild.
                attempts++;
                if (attempts == 1)
                    focusAWindow();
                else if (! opened) {
                    opened = true;
                    openAWindow();
                } else if (! restarted) {
                    restarted = true;
                    restartSession();
                } else {
                    focusAWindow();
                }
                restoreFrame();
            }
            // The ladder is always finished, whatever the clock says: a failing command is not
            // instant, and three of them can spend the whole budget before the one step that
            // might have worked has been tried at all.
        } while (System.currentTimeMillis() < end || ! restarted);
        // A rebuilt session is worth nothing without an attempt after it, and the clock can run
        // out on the very step that was going to work.
        if (restarted) {
            try {
                return command(name, params);
            } catch (IllegalStateException e) {
                last = e;
            }
        }
        throw new IllegalStateException(last.getMessage() + " - recovery gave up, "
                + windowSummary() + ", " + recovery, last);
    }

    private static String describe(Object error) {
        if (error instanceof Map) {
            Map m = (Map) error;
            String described = m.get("error") + ": " + String.valueOf(m.get("message"));
            // a dialog the page or the browser opened is dismissed before the error is reported,
            // so what it said is only here
            Object data = m.get("data");
            if (data instanceof Map && ((Map) data).get("text") != null)
                described += " - it said: " + ((Map) data).get("text");
            return described;
        }
        return String.valueOf(error);
    }

    private String readFrame() throws IOException {
        StringBuilder len = new StringBuilder();
        int c;
        while ((c = in.read()) != -1 && c != ':')
            len.append((char) c);
        if (c == -1)
            throw new EOFException("marionette closed");
        byte[] buf = in.readNBytes(Integer.parseInt(len.toString()));
        return new String(buf, StandardCharsets.UTF_8);
    }

    private static Object value(Object res) {
        return res instanceof Map ? ((Map) res).get("value") : res;
    }

    @Override
    public void setWindowRect(int width, int height) {
        windowSize = new int[] {width, height};
        // Best effort, as on the http drivers: headless firefox will not go below about 500px
        // wide, and a test that needs narrower than that reads back what it actually got.
        try {
            command("WebDriver:SetWindowRect",
                    Map.of("x", 0, "y", 0, "width", width, "height", height));
        } catch (RuntimeException wontResize) {
            System.out.println("  the window would not take " + width + "x" + height
                    + ": " + wontResize.getMessage());
        }
    }

    @Override
    public void performActions(List<Map<String, Object>> actions) {
        command("WebDriver:PerformActions", Map.of("actions", actions));
    }

    @Override
    public void navigate(String url) {
        // Loading a page is idempotent, and a server too busy to answer is usually busy for a
        // moment rather than for the rest of the run - so try a few times rather than once.
        // Fewer attempts where each one waits longer: the point is to survive a moment's
        // trouble, not to spend a quarter of an hour proving the browser is not coming back.
        // A fresh browser's first load is the exception: on a windows runner it is lost outright
        // about once in thirty, and then never arrives however long it is given, where one that
        // does arrive takes seconds. So that load gets a short wait and one more attempt, which
        // turns ten minutes of failure into a retry that almost always lands.
        // about:blank is no load at all - tests use it to leave a page - so it does not use up the
        // first load's short wait on the page that follows it, which is the one that can be lost
        boolean first = firstLoad && ! url.startsWith("about:");
        if (first)
            firstLoad = false;
        int attempts = first ? 3 : "1".equals(System.getenv("PEERGOS_TEST_SLOW")) ? 2 : 3;
        long timeout = first ? Math.min(60_000, pageLoadTimeout()) : pageLoadTimeout();
        if (first)
            setPageLoadTimeout(timeout);
        try {
            navigateAttempts(url, attempts, timeout, first);
        } finally {
            if (first)
                setPageLoadTimeout(pageLoadTimeout());
        }
    }

    private void navigateAttempts(String url, int attempts, long timeout, boolean first) {
        IllegalStateException last = null;
        for (int attempt = 0; attempt < attempts; attempt++) {
            String mark = "nav" + System.nanoTime();
            boolean marked = markDocument(mark);
            try {
                commandWithRecovery("WebDriver:Navigate", Map.of("url", url));
                settle();
                return;
            } catch (IllegalStateException e) {
                boolean timedOut = String.valueOf(e.getMessage()).contains("timed out");
                // A fresh browser can also lose its only window on that first load, and then
                // nothing inside it gets one back: another browser is the way on, as for a load
                // that was lost.
                boolean windowLost = first && ! timedOut && isDiscardedWindow(e);
                if (! timedOut && ! windowLost)
                    throw e;
                last = e;
                if (timedOut && marked && arrivedAt(url, mark))
                    return;
                if (attempt + 1 < attempts) {
                    System.out.println(timedOut ? "  page load timed out, navigating again: " + url
                            : "  the browser lost its window on its first load, loading again: " + url);
                    // A first load that was lost has been seen lost again on every retry in that
                    // same browser, while a fresh browser nearly always loads. So the first load
                    // alone is retried in a new browser, where one can be started.
                    if (first && relaunch != null && frames.isEmpty()) {
                        System.out.println("  starting a fresh browser for it");
                        relaunchBrowser();
                        setPageLoadTimeout(timeout);
                        continue;
                    }
                    if (windowLost)
                        throw e;
                    // A load that never finished leaves the tab waiting on it, so asking for
                    // that same page again is the step which has already failed. The load is
                    // stopped first, which is what makes the next attempt a different one.
                    // Not in a new tab: on a windows runner the session lost a fresh tab's
                    // context as it navigated, and nothing could be opened after that. Nor by
                    // rebuilding the session: a new session waits for the stuck load itself, so
                    // a rebuild costs the whole socket timeout. Only at the top level: inside a
                    // frame the stop would take the document under test with it.
                    if (frames.isEmpty() && ! stopLoading()) {
                        restartSession();
                        setPageLoadTimeout(timeout);
                    }
                }
            }
        }
        throw new IllegalStateException(last.getMessage() + "\n  " + whyTheLoadHung(url), last);
    }

    private boolean stopLoading() {
        try {
            chromeScript("gBrowser.selectedBrowser.stop();");
            return true;
        } catch (RuntimeException e) {
            System.out.println("  could not stop the load: " + e.getMessage());
            return false;
        }
    }

    /** What was stuck when a page never came: the server, the browser's view of the page, or
     *  the browser's own idea of what it is loading. The server is asked for the page itself,
     *  since it routes on the host name, along with where that name resolves. */
    private String whyTheLoadHung(String url) {
        StringBuilder why = new StringBuilder("why the load hung:");
        URI page = URI.create(url.contains("#") ? url.substring(0, url.indexOf('#')) : url);
        try {
            why.append("\n  ").append(page.getHost()).append(" is ")
                    .append(Arrays.toString(InetAddress.getAllByName(page.getHost())));
        } catch (IOException e) {
            why.append("\n  ").append(page.getHost()).append(" does not resolve: ").append(e.getMessage());
        }
        long start = System.currentTimeMillis();
        String answer;
        try {
            HttpResponse<byte[]> res = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
                    .send(HttpRequest.newBuilder(page).timeout(Duration.ofSeconds(15)).build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            answer = res.statusCode() + ", " + res.body().length + " bytes";
        } catch (Exception e) {
            answer = e.getClass().getSimpleName() + " " + e.getMessage();
        }
        why.append("\n  server: ").append(answer)
                .append(" in ").append(System.currentTimeMillis() - start).append("ms");
        try {
            why.append("\n  page: ").append(value(command("WebDriver:ExecuteScript", Map.of("script",
                    "return document.readyState + ' ' + location.href + ', '"
                            + " + performance.getEntriesByType('resource').length + ' resources loaded'",
                    "args", List.of()))));
        } catch (RuntimeException e) {
            why.append("\n  page: unreachable (").append(e.getMessage()).append(")");
        }
        try {
            why.append("\n  tab: ").append(chromeScript(
                    "const b = gBrowser.selectedBrowser;"
                            + " return b.currentURI.spec + ' loading=' + b.webProgress.isLoadingDocument"
                            + " + ' tabs=' + gBrowser.tabs.length + ' offline=' + Services.io.offline"
                            + " + ' process=' + b.remoteType;"));
        } catch (RuntimeException e) {
            why.append("\n  tab: unreachable (").append(e.getMessage()).append(")");
        }
        why.append("\n").append(loadReport());
        why.append("\n  ").append(windowSummary());
        return why.toString();
    }

    /** What firefox itself is doing about loading: every frame of the tab with the process it is
     *  in and whether it is still loading, the service workers that can answer a navigation, the
     *  connections per host, and the processes - as firefox lists them, and as the os does, since
     *  a process still being launched is in the second list and not the first. For a page or a
     *  frame that stays on about:blank, which on a windows runner sends no request at all. */
    public String loadReport() {
        StringBuilder report = new StringBuilder();
        report.append("  frames:\n").append(chromeQuiet(
                "const lines = [];"
                + "const describe = (bc, depth) => {"
                + "  const parts = ['bc' + bc.id];"
                + "  try { parts.push('uri=' + (bc.currentURI ? bc.currentURI.spec : null)); } catch (e) {}"
                + "  try { parts.push('remote=' + bc.currentRemoteType); } catch (e) {}"
                + "  try { const wg = bc.currentWindowGlobal;"
                + "        parts.push('doc=' + (wg && wg.documentURI ? wg.documentURI.spec : null) + ' pid=' + (wg ? wg.osPid : null)); } catch (e) {}"
                + "  try { parts.push('loading=' + (bc.webProgress ? bc.webProgress.isLoadingDocument : null)); } catch (e) {}"
                + "  lines.push('    ' + '  '.repeat(depth) + parts.join(' '));"
                + "  let kids = [];"
                + "  try { kids = typeof bc.getChildren === 'function' ? bc.getChildren() : bc.children; } catch (e) {}"
                + "  for (const k of kids || []) describe(k, depth + 1);"
                + "};"
                + "describe(gBrowser.selectedBrowser.browsingContext, 0);"
                + "return lines.join('\\n');"));
        report.append("\n  service workers:\n").append(chromeQuiet(
                "const swm = Cc['@mozilla.org/serviceworkers/manager;1'].getService(Ci.nsIServiceWorkerManager);"
                + "const regs = swm.getAllRegistrations();"
                + "const lines = [];"
                + "for (let i = 0; i < regs.length; i++) {"
                + "  const r = regs.queryElementAt(i, Ci.nsIServiceWorkerRegistrationInfo);"
                + "  const w = r.activeWorker;"
                + "  lines.push('    ' + r.scope + ' active=' + (w ? 'state' + w.state + ' fetch=' + w.handlesFetchEvents"
                + "      + ' faults=' + w.navigationFaultCount : 'none')"
                + "      + ' installing=' + !!r.installingWorker + ' waiting=' + !!r.waitingWorker);"
                + "}"
                + "return lines.join('\\n') || '    none';"));
        report.append("\n  connections: ").append(chromeQuiet(
                "const dash = Cc['@mozilla.org/network/dashboard;1'].getService(Ci.nsIDashboard);"
                + "return new Promise(resolve => dash.requestHttpConnections(data => resolve(JSON.stringify("
                + "  (data.connections || []).map(c => c.host + ':' + c.port + ' active=' + (c.active || []).length"
                + "    + ' idle=' + (c.idle || []).length + ' halfOpen=' + (c.halfOpens || []).length)))));"));
        report.append("\n  processes: ").append(chromeQuiet(
                "return ChromeUtils.requestProcInfo().then(info => JSON.stringify("
                + "info.children.map(c => c.type + (c.origin ? ' ' + c.origin : '') + ' ' + c.pid)));"));
        if (browser != null) {
            List<String> os = new ArrayList<>();
            browser.descendants().forEach(h -> os.add(h.pid() + ""));
            report.append("\n  os children of ").append(browser.pid()).append(": ").append(os);
        }
        return report.toString();
    }

    private String chromeQuiet(String body) {
        try {
            return String.valueOf(chromeScript(body));
        } catch (RuntimeException e) {
            return "    unavailable (" + e.getMessage() + ")";
        }
    }

    /** Stamps the document we are leaving, so a navigation that times out can be told apart
     *  from one that never happened at all.
     *
     *  Best effort, and deliberately without the recovery every other command gets: this is
     *  worth no time on a context that has already gone, and a document we could not even
     *  write to is one arrivedAt below would rather not vouch for - so it says whether the
     *  mark is there to be trusted instead of leaving it to guess.
     */
    private boolean markDocument(String mark) {
        try {
            command("WebDriver:ExecuteScript",
                    Map.of("script", "window.__leaving = '" + mark + "';", "args", List.of()));
            return true;
        } catch (RuntimeException cannotReachTheDocument) {
            return false;
        }
    }

    /** Whether the document in front of us now is the one the navigation was going to.
     *
     *  A navigation that timed out is not the same as a page that never came: marionette gives
     *  up on the load, and what it was loading is usually there and usable. Asked between the
     *  attempts rather than after them, because navigating again is what costs another five
     *  minutes on a slow runner - and is itself what discards the context.
     *
     *  Asked through the recovering path rather than quietly: a navigation that times out often
     *  leaves the context discarded, where a bare script answers nothing at all and a page that
     *  is perfectly good reads as one that never came.
     *
     *  The mark left on the document we were leaving is what tells those two apart. A test
     *  navigating to where it already is wears the same url either way, so the url alone would
     *  accept the document that never left, and every assertion after it would be made against
     *  the page the test before it finished on.
     */
    private boolean arrivedAt(String url, String mark) {
        Object landed;
        try {
            landed = script("return document.readyState + ' left=' + (window.__leaving !== '"
                    + mark + "') + ' ' + location.href");
        } catch (RuntimeException nothingLeftToAsk) {
            return false;
        }
        String where = String.valueOf(landed);
        if (! where.contains("left=true") || ! where.contains(url))
            return false;
        System.out.println("  the page is there despite the timeout: " + where);
        settle();
        return true;
    }

    /** Waits for the document the navigation landed on to finish loading.
     *
     *  Navigation itself is eager, so it comes back while the page is still arriving. That is
     *  what keeps a straggling subresource from hanging the whole run, but it also hands the
     *  next step a document that can still be replaced under it - and a context replaced while
     *  the driver is holding it is discarded, after which every later script quietly answers
     *  nothing. Waiting here for the load to finish costs a healthy page almost nothing and
     *  leaves a slow one settled rather than half arrived. A page that never finishes is not
     *  an error: the caller waits for what it actually needs next.
     */
    private void settle() {
        long end = System.currentTimeMillis()
                + ("1".equals(System.getenv("PEERGOS_TEST_SLOW")) ? 120_000 : 60_000);
        while (System.currentTimeMillis() < end) {
            if ("complete".equals(scriptQuiet("return document.readyState"))) {
                stillAnimations();
                return;
            }
            WebDriver.sleep(250);
        }
        stillAnimations();
    }

    @Override
    public Object script(String body, Object... args) {
        return value(commandWithRecovery("WebDriver:ExecuteScript",
                Map.of("script", body, "args", Arrays.asList(args))));
    }

    /** A png of the whole page, for looking at a layout rather than asserting on it. */
    public byte[] screenshot() {
        Object png = value(command("WebDriver:TakeScreenshot", Map.of("full", true, "hash", false)));
        return Base64.getDecoder().decode(String.valueOf(png));
    }

    /** Runs a script in the browser's own chrome rather than in the page: how a test reaches what
     *  a person does outside the page, such as cancelling a download in the downloads list. */
    public Object chromeScript(String body) {
        command("Marionette:SetContext", Map.of("value", "chrome"));
        try {
            return value(command("WebDriver:ExecuteScript", Map.of("script", body, "args", List.of())));
        } finally {
            command("Marionette:SetContext", Map.of("value", "content"));
        }
    }

    @Override
    public void switchToFrame(String css) {
        enterFrame(css);
        frames.add(css);
    }

    @Override
    public void switchToTop() {
        switchToTopContext();
        frames.clear();
    }

    private void switchToTopContext() {
        Map<String, Object> params = new HashMap<>();
        params.put("element", null);
        command("WebDriver:SwitchToFrame", params);
    }

    private void enterFrame(String css) {
        Object element = value(command("WebDriver:FindElement",
                Map.of("using", "css selector", "value", css)));
        Map<String, Object> params = new HashMap<>();
        params.put("element", elementId(element));
        command("WebDriver:SwitchToFrame", params);
    }

    /** Puts us back in the frame we were in before recovering from a discarded window.
     *
     *  Switching window resets the browsing context to the top document. Without this, a single
     *  recovery inside a frame leaves every later script running in the parent instead, where
     *  the app under test simply does not exist - so the test polls a document that can never
     *  satisfy it and blames the app for never loading. Failing to get back is thrown rather
     *  than swallowed, because carrying on in the wrong document is what made this invisible.
     */
    private void restoreFrame() {
        if (frames.isEmpty())
            return;
        try {
            switchToTopContext();
            for (String css : frames)
                enterFrame(css);
        } catch (RuntimeException e) {
            throw new FrameContextLost("Could not get back into " + frames
                    + " after the window went away", e);
        }
    }

    @Override
    public Object find(String css) {
        try {
            return value(command("WebDriver:FindElement",
                    Map.of("using", "css selector", "value", css)));
        } catch (IllegalStateException e) {
            return null;
        }
    }

    @Override
    public void click(Object element) {
        command("WebDriver:ElementClick", Map.of("id", elementId(element)));
    }

    @Override
    public void sendKeys(Object element, String text) {
        command("WebDriver:ElementSendKeys", Map.of("id", elementId(element), "text", text));
    }

    private static String elementId(Object element) {
        Map m = (Map) element;
        Object id = m.get(ELEMENT_KEY);
        return (String) (id != null ? id : m.get("value"));
    }

    @Override
    public void close() {
        // Ask the browser to quit rather than relying on killing it. Deleting the session leaves
        // firefox running, and the sweep that catches a reparented browser matches on the command
        // line, which the jdk does not fill in on every platform - so where it is missing, every
        // test leaks a browser and a later sign in times out on a starved machine.
        try {
            command("Marionette:Quit", Map.of("flags", List.of("eForceQuit")));
        } catch (RuntimeException e) {
            try {
                command("WebDriver:DeleteSession", Map.of());
            } catch (RuntimeException ignored) {
                // going away regardless
            }
        }
        try {
            socket.close();
        } catch (IOException e) {
            // ditto
        }
        HttpDriver.stop(browser, marker);
    }
}
