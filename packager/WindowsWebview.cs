using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Pipes;
using System.Net;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

static class Program
{
    // One host per server. The launcher spawns us on every launch, because it cannot know
    // whether a window exists - the server runs on with the window closed to the tray - so
    // deduplicating is our job, the way the electron host does it with its single instance
    // lock. The port is in the name, so two servers on different ports keep a window each.
    private static string InstanceKey(string port)
    {
        return "peergos-webview-" + port;
    }

    // WinForms and WebView2 both need a single threaded apartment. This belongs on
    // Main: on the class it is a compile error, not a no-op.
    [STAThread]
    static void Main()
    {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);

        // No runtime means there is no window to put the app in. Say so and offer the
        // download rather than exiting non-zero: the launcher reads a non-zero exit as
        // "fall back to Edge", which drops the user in a browser with nothing to say
        // what happened or how to fix it. Falling out of Main exits 0, so the server
        // shuts down with us instead.
        try { CoreWebView2Environment.GetAvailableBrowserVersionString(); }
        catch { ShowWebView2Missing(); return; }

        string port = Environment.GetEnvironmentVariable("PEERGOS_PORT") ?? "7777";
        // Set by the server when it was started with -minimised true, which is what the
        // login item written by "Start on boot" does: come up as a tray icon, no window.
        bool minimised = ! string.IsNullOrEmpty(Environment.GetEnvironmentVariable("PEERGOS_MINIMISED"));

        bool ours;
        // Local\ scopes it to this login session, which is as far as a tray icon reaches.
        using (new Mutex(true, @"Local\" + InstanceKey(port), out ours))
        {
            if (! ours)
            {
                ShowRunningInstance(port, ! minimised);
                // Falling out of Main exits 0. Anything else and the launcher reads it as
                // "no WebView2 runtime" and opens the app in Edge beside the running window.
                return;
            }
            PeergosWindow window = new PeergosWindow(port, minimised);
            ListenForLaunches(port, window);
            Application.Run(window);
        }
    }

    // Microsoft's own link for the Evergreen bootstrapper, which installs the runtime.
    private const string WEBVIEW2_DOWNLOAD = "https://go.microsoft.com/fwlink/p/?LinkId=2124703";

    // Shown in place of the app when the WebView2 runtime is missing. Modal and on its
    // own: there is no tray icon here, because there is nothing for one to restore.
    private static void ShowWebView2Missing()
    {
        Form dialog = new Form
        {
            Text = "Peergos",
            Icon = PeergosWindow.AppIcon(),
            Font = SystemFonts.MessageBoxFont,
            FormBorderStyle = FormBorderStyle.FixedDialog,
            StartPosition = FormStartPosition.CenterScreen,
            MaximizeBox = false,
            MinimizeBox = false,
            ShowInTaskbar = true,
            ClientSize = new Size(470, 165)
        };

        Label message = new Label
        {
            Dock = DockStyle.Fill,
            Padding = new Padding(16, 16, 16, 0),
            Text = "Peergos needs the Microsoft Edge WebView2 runtime to open its window, "
                 + "and it is not installed on this PC."
                 + Environment.NewLine + Environment.NewLine
                 + "Install the WebView2 runtime, then start Peergos again."
        };

        Button download = new Button { Text = "Download WebView2", AutoSize = true };
        download.Click += (_, __) =>
        {
            try
            {
                Process.Start(new ProcessStartInfo(WEBVIEW2_DOWNLOAD) { UseShellExecute = true });
            }
            catch (Exception e)
            {
                // No browser to open it with is not worth a second dialog on top of this one.
                Console.Error.WriteLine("Peergos: could not open the WebView2 download page: " + e.Message);
            }
        };
        Button close = new Button { Text = "Close", AutoSize = true, DialogResult = DialogResult.Cancel };

        FlowLayoutPanel buttons = new FlowLayoutPanel
        {
            Dock = DockStyle.Bottom,
            FlowDirection = FlowDirection.RightToLeft,
            Padding = new Padding(12),
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink
        };
        buttons.Controls.Add(close);
        buttons.Controls.Add(download);

        // Docking runs back to front, so the filled label is added first to be laid out
        // last - the other way round and it sits underneath the buttons.
        dialog.Controls.Add(message);
        dialog.Controls.Add(buttons);
        dialog.AcceptButton = download;
        dialog.CancelButton = close;
        // ShowDialog, not Application.Run: a button's DialogResult only closes the form
        // when it is modal, and Close is the only way out of this one.
        dialog.ShowDialog();
    }

    // Hand this launch's intent to the host that holds the mutex, and let it do the showing.
    private static void ShowRunningInstance(string port, bool show)
    {
        try
        {
            using (var pipe = new NamedPipeClientStream(".", InstanceKey(port), PipeDirection.Out))
            {
                pipe.Connect(2_000);
                byte[] message = Encoding.UTF8.GetBytes(show ? "show" : "stay");
                pipe.Write(message, 0, message.Length);
            }
        }
        catch (Exception e)
        {
            // The holder may be on its way out, in which case there is no window to show
            // and nothing useful to do about it from here either.
            Console.Error.WriteLine("Peergos: could not reach the running window: " + e.Message);
        }
    }

    // Answer those requests for as long as we are the one running instance.
    private static void ListenForLaunches(string port, PeergosWindow window)
    {
        Thread listener = new Thread(() =>
        {
            while (! window.IsDisposed)
            {
                try
                {
                    using (var pipe = new NamedPipeServerStream(InstanceKey(port), PipeDirection.In))
                    {
                        pipe.WaitForConnection();
                        byte[] buffer = new byte[16];
                        int read = pipe.Read(buffer, 0, buffer.Length);
                        if (Encoding.UTF8.GetString(buffer, 0, read).StartsWith("show"))
                            window.ShowFromLaunch();
                    }
                }
                catch (Exception e)
                {
                    // A failed connection must not cost us every later launch, but it must
                    // not spin either while the window is on its way down.
                    if (window.IsDisposed)
                        return;
                    Console.Error.WriteLine("Peergos: instance listener failed: " + e.Message);
                    Thread.Sleep(500);
                }
            }
        });
        listener.IsBackground = true;
        listener.Start();
    }
}

class PeergosWindow : Form
{
    // NotifyIcon.Text is limited to 63 characters and throws above that.
    private const int MAX_TOOLTIP = 63;
    private const int POLL_INTERVAL_MS = 10_000;

    // HKCU, so no elevation and no effect on other users of a machine-wide install.
    // Written by the app rather than the installer, so the toggle is the only thing
    // that ever touches it. An uninstall therefore leaves it: MSI can only remove a
    // value it created itself, so the entry stays, naming an .exe that has gone,
    // which Windows skips silently at login.
    private const string RUN_KEY = @"Software\Microsoft\Windows\CurrentVersion\Run";
    // Task Manager's Startup tab disables an entry by writing here rather than by
    // deleting it from Run, so the Run key alone does not answer "is this on?".
    private const string APPROVED_KEY = @"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run";
    private const string RUN_VALUE = "Peergos";
    // jpackage -n peergos-app, so <install>\peergos-app.exe next to the app directory
    // this .exe lives in. Not our own ExecutablePath: that is the webview host, which
    // on its own would open a window onto a server nobody started.
    private const string LAUNCHER = "peergos-app.exe";

    private readonly string port;
    // From the server: where to load the ui, with a single use code the page swaps for the
    // local api token, and that token for our own calls to the local apis.
    private static readonly string launchUrl = Environment.GetEnvironmentVariable("PEERGOS_URL");
    private static readonly string localToken = Environment.GetEnvironmentVariable("PEERGOS_LOCAL_TOKEN");
    private readonly WebView2 webView;
    private Form payment;
    private WebView2 paymentView;
    private CoreWebView2Environment paymentEnvironment;

    // CSP does not cover WebRTC, so a sandboxed app could send what it can read to
    // any host. The browser resolves nothing but localhost, goes through a proxy that
    // does not exist, and WebRTC is limited to proxied connections: nothing leaves the
    // window but loopback, from any frame or realm. Each closes a hole the others
    // leave - without the resolver rules a TURN hostname is still looked up, without
    // the proxy TCP candidates connect directly. Runtime 158 obeys only the plain
    // WebRTC switch and ignores the force- one; earlier runtimes have gone the other
    // way, so both are passed.
    private const string NETWORK_FENCE =
        "--host-resolver-rules=\"MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE *.localhost\" "
        + "--proxy-server=http://nowhere.invalid:9 --proxy-bypass-list=<local> "
        + "--webrtc-ip-handling-policy=disable_non_proxied_udp "
        + "--force-webrtc-ip-handling-policy=disable_non_proxied_udp";

    // Read by assets/js/webauthn.js, which then routes security keys through the local
    // server, and by the payment flow. WebView2 has WebAuthn of its own, and that is
    // precisely the problem: from a localhost page it can only ever mint credentials
    // for rpId localhost, so a key registered in a browser for peergos.net could never
    // be offered here. A browser at the same address never sees this set.
    private const string DESKTOP_SHIM =
        "window.__peergosDesktop = {openPayment: function (url) {"
        + " window.chrome.webview.postMessage('openPayment ' + url); }};";
    // The page's own address for its Sync view: what its sidebar sets, and what a sign in
    // still to come goes to once it is done. encodeURIComponent of {"app":"Sync"}.
    private const string SYNC_PAGE = "#%7B%22app%22%3A%22Sync%22%7D";
    private readonly NotifyIcon tray;
    private readonly ToolStripMenuItem statusItem;
    private readonly ToolStripMenuItem attentionItem;
    private readonly ToolStripMenuItem driveItem;
    private readonly ToolStripSeparator syncSeparator;
    private readonly ToolStripMenuItem resumeItem;
    private readonly ToolStripMenuItem syncNowItem;
    private readonly ToolStripMenuItem[] pauseItems;
    private readonly ToolStripMenuItem autostartItem;
    private readonly System.Windows.Forms.Timer statusTimer;
    private readonly Dictionary<string, Icon> icons = new Dictionary<string, Icon>();
    // Closing the window hides it to the tray; only "Quit Peergos" really quits.
    private bool quitting;
    private bool trayHidden;
    private bool webViewStarted;
    private FormWindowState stateBeforeFullScreen;
    // The server has our window handle, for the webauthn prompt to be modal to.
    private bool windowHandlePosted;
    // Swallows the one show Application.Run does, so a minimised start never draws a window.
    private bool startHidden;
    private bool serverGone;
    private string currentTone = "";
    // as the last poll had them: an unreachable server leaves both where they were
    private bool paused;
    private bool mounted;

    public PeergosWindow(string port, bool minimised)
    {
        this.port = port;
        // A window that never appears is only safe because the tray icon below always
        // does - it is created here, whether or not the form is ever shown.
        startHidden = minimised;
        Text = "Peergos";
        ClientSize = new Size(1280, 900);
        StartPosition = FormStartPosition.CenterScreen;
        // the taskbar, Alt+Tab and title bar icon. WinForms uses its own default
        // otherwise - ApplicationIcon only covers the .exe in Explorer.
        Icon = AppIcon();

        webView = new WebView2 { Dock = DockStyle.Fill };
        Controls.Add(webView);
        // Load only fires when the window is shown, and a minimised start may never
        // show it, so SetVisibleCore starts the browser in that case instead.
        Load += (_, __) => StartWebView();

        // The words are the server's summary, which names no file and no folder: a tray is
        // read by whoever can see the screen.
        statusItem = new ToolStripMenuItem("Peergos") { Enabled = false };
        // What needs the user, when something does. The Sync page says what is wrong and
        // offers the way out, so this leads there.
        attentionItem = Entry("", ShowSyncPage);
        driveItem = Entry("Open drive folder", () => Post("mount/open"));
        // The sync entries are hidden until there is a sync pair, and chosen by the poll.
        syncSeparator = new ToolStripSeparator();
        // Resuming runs a pass at once, as the web ui's resume button does.
        resumeItem = Entry("Resume sync", () => Post("sync/sync-now"));
        syncNowItem = Entry("Sync now", () => Post("sync/sync-now"));
        pauseItems = new[]
        {
            Entry("Pause for 1 hour", () => Post("sync/pause?until=" + DateTimeOffset.UtcNow.AddHours(1).ToUnixTimeMilliseconds())),
            // the next midnight here, which is when the server calls it tomorrow
            Entry("Pause until tomorrow", () => Post("sync/pause?until=" + new DateTimeOffset(DateTime.Today.AddDays(1)).ToUnixTimeMilliseconds())),
            Entry("Pause until I resume", () => Post("sync/pause"))
        };
        var menu = new ContextMenuStrip();
        menu.Items.Add(statusItem);
        menu.Items.Add(attentionItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add(Entry("Open Peergos", ShowWindow));
        menu.Items.Add(driveItem);
        menu.Items.Add(syncSeparator);
        menu.Items.Add(resumeItem);
        menu.Items.Add(syncNowItem);
        menu.Items.AddRange(pauseItems);
        menu.Items.Add(new ToolStripSeparator());
        if (LauncherPath() != null)
        {
            // CheckOnClick would tick the box whether or not the login item was
            // written, so the check is taken from the registry instead, both when
            // the menu opens and after a click.
            autostartItem = new ToolStripMenuItem("Start on boot") { CheckOnClick = false };
            autostartItem.Click += (_, __) => ToggleAutostart();
            menu.Items.Add(autostartItem);
        }
        menu.Items.Add(Entry("Quit Peergos", Quit));
        // The user may have turned the login item off in Task Manager's Startup tab,
        // so read it back every time rather than trusting what we last wrote.
        menu.Opening += (_, __) => RefreshAutostart();

        tray = new NotifyIcon
        {
            Icon = IconFor("none"),
            Text = "Peergos",
            ContextMenuStrip = menu,
            Visible = true
        };
        ApplyStatus("none", "Peergos", null, false, false);
        // With minimise to tray this is the main way back into the app.
        tray.MouseClick += (_, e) => { if (e.Button == MouseButtons.Left) ShowWindow(); };

        FormClosing += (_, e) =>
        {
            if (quitting || e.CloseReason == CloseReason.WindowsShutDown || e.CloseReason == CloseReason.TaskManagerClosing)
                return;
            // Keep the WebView2 instance alive so reopening is instant and keeps page state.
            e.Cancel = true;
            Hide();
        };
        // Without this the icon lingers in the notification area until hovered.
        Application.ApplicationExit += (_, __) => HideTray();

        statusTimer = new System.Windows.Forms.Timer { Interval = POLL_INTERVAL_MS };
        statusTimer.Tick += (_, __) => PollStatus();
        statusTimer.Start();
        PollStatus();
        WatchServer();
    }

    // Another launch asked for the window. Called from the pipe thread, so hop to the ui one.
    public void ShowFromLaunch()
    {
        try { BeginInvoke((Action) ShowWindow); }
        catch (InvalidOperationException) { } // no handle yet, or window gone
    }

    // The launcher that spawned us is the server, and nothing else tells us when it goes. A
    // window onto a server that has exited is the orphan that wedged the flatpak: it holds a
    // tray icon and the instance lock, so every later launch defers to a window that can do
    // nothing. Deliberately not the status poll: an unreachable server is drawn red because it
    // may yet answer, and closing the window over a stall would be worse than showing one.
    private void WatchServer()
    {
        string value = Environment.GetEnvironmentVariable("PEERGOS_SERVER_PID");
        int serverPid;
        if (string.IsNullOrEmpty(value) || ! int.TryParse(value, out serverPid))
            return; // an older launcher that does not say, so there is nothing to watch
        try
        {
            // Taken now, while it is certainly alive: holding the handle is what stops a
            // recycled pid being mistaken for the server later on.
            Process server = Process.GetProcessById(serverPid);
            server.EnableRaisingEvents = true;
            server.Exited += (_, __) => ServerGone();
            if (server.HasExited)
                ServerGone();
        }
        catch (ArgumentException)
        {
            ServerGone(); // already gone before we could look
        }
    }

    private void ServerGone()
    {
        // Reachable twice: from HasExited just after subscribing, and from the event itself.
        if (serverGone)
            return;
        serverGone = true;
        Console.Error.WriteLine("Peergos: server exited, closing the window");
        if (IsHandleCreated)
        {
            try
            {
                BeginInvoke((Action) Quit);
                return;
            }
            catch (InvalidOperationException) { }
        }
        // No window to close, but the tray icon exists from the constructor on and would
        // otherwise linger in the notification area until someone hovered over it.
        HideTray();
        Environment.Exit(0);
    }

    // Application.Run shows the main form once, before anything of ours can hide it
    // again. Swallowing that first show is what keeps a minimised start from drawing
    // a window at all: hiding it from Load instead flashes one up on a slow login.
    protected override void SetVisibleCore(bool visible)
    {
        if (startHidden)
        {
            startHidden = false;
            // With no window at all there is nothing for the message loop to pump and
            // Application.Run returns immediately, taking the tray icon with it.
            if (! IsHandleCreated)
                CreateHandle();
            StartWebView();
            visible = false;
        }
        base.SetVisibleCore(visible);
    }

    // Idempotent: whichever of Load and a hidden start comes first wins.
    private async void StartWebView()
    {
        if (webViewStarted)
            return;
        webViewStarted = true;
        try
        {
            var environment = await CoreWebView2Environment.CreateAsync(null, UserDataFolder("WebView2"),
                new CoreWebView2EnvironmentOptions(NETWORK_FENCE));
            await webView.EnsureCoreWebView2Async(environment);
            webView.CoreWebView2.Settings.AreDefaultContextMenusEnabled = false;
            webView.CoreWebView2.Settings.IsStatusBarEnabled = false;
            webView.CoreWebView2.NewWindowRequested += OnNewWindowRequested;
            // The top frame and every iframe, nested ones included: both raise the same
            // args, so one handler covers the lot.
            webView.CoreWebView2.NavigationStarting += OnNavigationStarting;
            webView.CoreWebView2.FrameNavigationStarting += OnNavigationStarting;
            webView.CoreWebView2.WebMessageReceived += OnWebMessage;
            // Without this a fullscreen video only fills the webview, inside the window frame.
            webView.CoreWebView2.ContainsFullScreenElementChanged += OnFullScreenChanged;
            // Before Navigate, or the first page misses it.
            await webView.CoreWebView2.AddScriptToExecuteOnDocumentCreatedAsync(DESKTOP_SHIM);
            webView.CoreWebView2.Navigate(launchUrl ?? "http://localhost:" + port);
        }
        catch (Exception e)
        {
            // Exit 1 so the launcher falls back to Edge, rather than leaving
            // the user with a crash dialog and a dead window.
            Console.Error.WriteLine("WebView2 failed to start: " + e.Message);
            HideTray();
            Environment.Exit(1);
        }
    }

    private void OnFullScreenChanged(object sender, object e)
    {
        if (webView.CoreWebView2.ContainsFullScreenElement)
        {
            stateBeforeFullScreen = WindowState;
            FormBorderStyle = FormBorderStyle.None;
            // A window maximised before the border went keeps the taskbar showing until re-maximised.
            if (WindowState == FormWindowState.Maximized)
                WindowState = FormWindowState.Normal;
            WindowState = FormWindowState.Maximized;
        }
        else
        {
            FormBorderStyle = FormBorderStyle.Sizable;
            WindowState = stateBeforeFullScreen;
        }
    }

    // <install>\peergos-app.exe, the launcher that starts the server and then us.
    // Null if it isn't there - an unpackaged run, say - in which case there is no
    // login item worth writing and the menu leaves the toggle out.
    private static string LauncherPath()
    {
        try
        {
            string appDir = Path.GetDirectoryName(Application.ExecutablePath);
            string installDir = Path.GetDirectoryName(appDir);
            if (installDir == null)
                return null;
            string launcher = Path.Combine(installDir, LAUNCHER);
            return File.Exists(launcher) ? launcher : null;
        }
        catch (Exception e)
        {
            Console.Error.WriteLine("Could not locate the launcher: " + e.Message);
            return null;
        }
    }

    // Whether we are started at login, read from the registry every time it is asked.
    private static bool AutostartEnabled()
    {
        try
        {
            using (RegistryKey run = Registry.CurrentUser.OpenSubKey(RUN_KEY))
            {
                if (run == null || run.GetValue(RUN_VALUE) == null)
                    return false;
            }
            using (RegistryKey approved = Registry.CurrentUser.OpenSubKey(APPROVED_KEY))
            {
                var flags = approved == null ? null : approved.GetValue(RUN_VALUE) as byte[];
                // An odd first byte is Explorer's "the user turned this off"; no entry
                // at all means it was never touched, which counts as on.
                return flags == null || flags.Length == 0 || (flags[0] & 1) == 0;
            }
        }
        catch (Exception e)
        {
            Console.Error.WriteLine("Could not read the Run key: " + e.Message);
            return false;
        }
    }

    private static void SetAutostart(bool enabled)
    {
        string launcher = LauncherPath();
        if (launcher == null)
            return;
        try
        {
            using (RegistryKey run = Registry.CurrentUser.CreateSubKey(RUN_KEY))
            {
                if (enabled)
                    run.SetValue(RUN_VALUE, "\"" + launcher + "\" -minimised true");
                else
                    run.DeleteValue(RUN_VALUE, false);
            }
            if (! enabled)
                return;
            // Turning it back on has to clear a disable done in Task Manager too,
            // otherwise the value is there and Windows still ignores it.
            using (RegistryKey approved = Registry.CurrentUser.OpenSubKey(APPROVED_KEY, true))
            {
                if (approved != null)
                    approved.DeleteValue(RUN_VALUE, false);
            }
        }
        catch (Exception e)
        {
            Console.Error.WriteLine("Could not update the Run key: " + e.Message);
        }
    }

    private void ToggleAutostart()
    {
        SetAutostart(! AutostartEnabled());
        // Read back rather than assume: a write that failed leaves the check where it
        // was, instead of reporting a state we did not reach.
        RefreshAutostart();
    }

    private void RefreshAutostart()
    {
        if (autostartItem != null)
            autostartItem.Checked = AutostartEnabled();
    }

    // The window is the local server's and nothing else. Sandboxed apps are served
    // from a subdomain of it - <app>.localhost:port - so they count too, but a link
    // out of one, example.com in a markdown or html viewer, does not. The schemes the
    // page addresses itself with are never the desktop's: a download rides on a blob:
    // navigation, and cancelling that would take downloads with it.
    private bool IsOurs(string url)
    {
        Uri uri;
        if (! Uri.TryCreate(url, UriKind.Absolute, out uri))
            return true;   // nothing we can judge, so nothing we should redirect
        if (uri.Scheme == "blob" || uri.Scheme == "data" || uri.Scheme == "about")
            return true;
        if (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps)
            return false;
        return (uri.Host == "localhost" || uri.Host.EndsWith(".localhost"))
            && uri.Port.ToString() == port;
    }

    // A link that navigates in place rather than asking for a window: example.com
    // clicked in a viewer app's frame, or mailto: from the share dialog and the
    // calendar. Nothing else in the host sees these - NewWindowRequested is only for
    // target=_blank - so without this an address elsewhere on the web replaces the
    // app, in a window with no back button to return by.
    //
    // Only the web, mail and numbers reach the shell. A viewer app frame is rendering
    // someone else's document, and handing whatever scheme it names to ShellExecute is
    // how a file you were sent gets to run something. The rest are simply refused.
    private void OnNavigationStarting(object sender, CoreWebView2NavigationStartingEventArgs e)
    {
        if (IsOurs(e.Uri))
            return;
        e.Cancel = true;
        Uri uri;
        if (! Uri.TryCreate(e.Uri, UriKind.Absolute, out uri))
            return;
        if (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps
            && uri.Scheme != Uri.UriSchemeMailto && uri.Scheme != "tel")
            return;
        Launch(uri);
    }

    private static void Launch(Uri uri)
    {
        try
        {
            Process.Start(new ProcessStartInfo(uri.AbsoluteUri) { UseShellExecute = true });
        }
        catch (Exception ex)
        {
            Console.Error.WriteLine("Could not open " + uri + ": " + ex.Message);
        }
    }

    // target=_blank links: send them to the user's browser, a mail address to the mail
    // app and a number to the phone app, rather than a second, chromeless WebView2
    // window with no way back.
    private static void OnNewWindowRequested(object sender, CoreWebView2NewWindowRequestedEventArgs e)
    {
        e.Handled = true;
        Uri uri;
        if (! Uri.TryCreate(e.Uri, UriKind.Absolute, out uri))
            return;
        if (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps
            && uri.Scheme != Uri.UriSchemeMailto && uri.Scheme != "tel")
            return;
        Launch(uri);
    }

    // Only the top document's messages arrive here - a frame's go to its own
    // CoreWebView2Frame - so an app cannot ask for the unfenced payment window.
    private void OnWebMessage(object sender, CoreWebView2WebMessageReceivedEventArgs e)
    {
        Uri source;
        if (! Uri.TryCreate(e.Source, UriKind.Absolute, out source)
            || source.Host != "localhost" || source.Port.ToString() != port)
            return;
        string message;
        try { message = e.TryGetWebMessageAsString(); }
        catch (ArgumentException) { return; }
        const string OPEN_PAYMENT = "openPayment ";
        if (message != null && message.StartsWith(OPEN_PAYMENT))
            OpenPayment(message.Substring(OPEN_PAYMENT.Length));
    }

    // The payment provider's page, in a window of ours rather than the browser. Sign
    // up and upgrade carry on when the Peergos window gets focus back, which this
    // hands back when the page closes itself after saving the card. Its environment
    // has a user data folder of its own, so it runs in a browser process of its own,
    // outside the network fence: 3-D Secure can send it to any bank.
    private async void OpenPayment(string url)
    {
        Uri uri;
        if (! Uri.TryCreate(url, UriKind.Absolute, out uri)
            || (uri.Scheme != Uri.UriSchemeHttps && uri.Scheme != Uri.UriSchemeHttp))
            return;
        if (payment != null)
        {
            if (paymentView.CoreWebView2 != null)
                paymentView.CoreWebView2.Navigate(uri.AbsoluteUri);
            payment.Activate();
            return;
        }
        Form form = new Form
        {
            Text = "Peergos payment",
            Icon = AppIcon(),
            ClientSize = new Size(560, 820),
            StartPosition = FormStartPosition.CenterParent,
            ShowInTaskbar = false
        };
        WebView2 view = new WebView2 { Dock = DockStyle.Fill };
        form.Controls.Add(view);
        payment = form;
        paymentView = view;
        form.FormClosed += (_, __) =>
        {
            payment = null;
            paymentView = null;
            ShowWindow();
        };
        form.Show(this);
        try
        {
            if (paymentEnvironment == null)
                paymentEnvironment = await CoreWebView2Environment.CreateAsync(null, UserDataFolder("WebView2Payment"), null);
            await view.EnsureCoreWebView2Async(paymentEnvironment);
            view.CoreWebView2.Settings.AreDefaultContextMenusEnabled = false;
            view.CoreWebView2.NewWindowRequested += OnNewWindowRequested;
            // The page closes itself once the card is saved, but Chromium ignores
            // window.close() from a window no script opened, so it asks us instead.
            await view.CoreWebView2.AddScriptToExecuteOnDocumentCreatedAsync(
                "window.close = function () { window.chrome.webview.postMessage('close'); };");
            view.CoreWebView2.WebMessageReceived += (_, __) => form.Close();
            view.CoreWebView2.WindowCloseRequested += (_, __) => form.Close();
            view.CoreWebView2.Navigate(uri.AbsoluteUri);
        }
        catch (Exception ex)
        {
            Console.Error.WriteLine("Payment window failed to start: " + ex.Message);
            form.Close();
        }
    }

    // WebView2 defaults this to the directory holding the .exe, which under
    // C:\Program Files is not writable - CreateAsync then fails with E_ACCESSDENIED.
    private static string UserDataFolder(string name)
    {
        string folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                                     "Peergos", name);
        Directory.CreateDirectory(folder);
        return folder;
    }

    private void ShowWindow()
    {
        Show();
        if (WindowState == FormWindowState.Minimized)
            WindowState = FormWindowState.Normal;
        Activate();
        BringToFront();
    }

    // From the tray, where something needs the user. The page takes its view from the
    // fragment, so this works signed in, and before sign in the page keeps it for
    // afterwards.
    private void ShowSyncPage()
    {
        ShowWindow();
        if (webView.CoreWebView2 != null)
            webView.CoreWebView2.ExecuteScriptAsync("location.hash = '" + SYNC_PAGE + "'");
    }

    private static ToolStripMenuItem Entry(string text, Action onClick)
    {
        var item = new ToolStripMenuItem(text);
        item.Click += (_, __) => onClick();
        return item;
    }

    private void Quit()
    {
        quitting = true;
        statusTimer.Stop();
        HideTray();
        // Exit code 0 tells the server to shut down.
        Application.Exit();
    }

    // Called from Quit, from the WebView2 failure path, and again on ApplicationExit.
    // Touching a disposed NotifyIcon throws, which would be another crash dialog.
    private void HideTray()
    {
        if (trayHidden)
            return;
        trayHidden = true;
        tray.Visible = false;
        tray.Dispose();
    }

    private void PollStatus()
    {
        // Handle is only legible from the ui thread, and only once there is one: a
        // minimised start creates it before any window is shown, and until then there is
        // nothing to be modal to anyway, so we let the next poll carry it.
        long window = IsHandleCreated && ! windowHandlePosted ? (long) Handle : 0;
        ThreadPool.QueueUserWorkItem(_ =>
        {
            if (window != 0)
                PostWindowHandle(window);
            // An unreachable or failed poll is red: the server should be there and isn't.
            string tone = "error";
            string summary = "Cannot reach Peergos";
            string attention = null;
            // an unreachable server has not told us it resumed or let go of the drive, so
            // both are left as we last heard them: the menu has to say something
            bool nowPaused = paused;
            bool nowMounted = mounted;
            string body = LocalPost("sync/status");
            if (body != null)
            {
                Dictionary<string, string> json = ParseTopLevelFields(body);
                string value;
                tone = json.TryGetValue("tone", out value) && value.Length > 0 ? value : "none";
                summary = json.TryGetValue("summary", out value) && value.Length > 0 ? value : "Peergos";
                attention = json.TryGetValue("attention", out value) && value.Length > 0 ? value : null;
                nowPaused = json.TryGetValue("paused", out value) && value == "true";
                // the drive's entry comes and goes with the mount
                string mount = LocalPost("mount/get-config");
                if (mount != null)
                    nowMounted = ParseTopLevelFields(mount).TryGetValue("mountPoint", out value) && value.Length > 0;
            }
            try { BeginInvoke((Action) (() => ApplyStatus(tone, summary, attention, nowPaused, nowMounted))); }
            catch (InvalidOperationException) { } // window gone, we are shutting down
        });
    }

    // webauthn.dll parents its prompt to a window, and the java server has none: it is a
    // different process, and headless. Ours is the only window there is, so the server is
    // told about it. Without a handle the prompt can come up behind the app, which looks
    // exactly like a hang.
    //
    // Sent from the status poll rather than once at startup so it survives the server not
    // being up yet, and comes back after a server restart. The flag is written here on a
    // pool thread and read on the ui thread; the worst a lost write costs is one more post.
    private void PostWindowHandle(long window)
    {
        try
        {
            var request = (HttpWebRequest) WebRequest.Create("http://localhost:" + port + "/peergos/v0/webauthn/host");
            if (localToken != null)
                request.Headers["X-Peergos-Local-Token"] = localToken;
            request.Method = "POST";
            request.ContentType = "application/json";
            request.Timeout = 5_000;
            request.ReadWriteTimeout = 5_000;
            byte[] body = Encoding.UTF8.GetBytes("{\"window\":" + window + "}");
            request.ContentLength = body.Length;
            using (var stream = request.GetRequestStream())
                stream.Write(body, 0, body.Length);
            using (request.GetResponse()) { }
            windowHandlePosted = true;
        }
        catch { } // the next poll tries again
    }

    // tone is the sign to draw, as the Sync page names them, and none is no sync pairs
    // configured. attention is set when something needs the user, and is the summary
    // itself unless syncing is paused.
    private void ApplyStatus(string tone, string summary, string attention, bool nowPaused, bool nowMounted)
    {
        if (tone != currentTone)
        {
            currentTone = tone;
            // Adding the first sync pair makes the disc appear, removing the last makes it vanish.
            tray.Icon = IconFor(tone);
        }
        paused = nowPaused;
        mounted = nowMounted;
        // informational only, so it is shown disabled
        statusItem.Text = summary;
        statusItem.Visible = attention != summary;
        attentionItem.Text = attention ?? "";
        attentionItem.Visible = attention != null;
        driveItem.Visible = mounted;
        // with no sync pairs there is nothing to run or to pause
        bool pairs = tone != "none";
        syncSeparator.Visible = pairs;
        resumeItem.Visible = pairs && paused;
        // as on the Sync page, not offered over a pass that is running or due
        syncNowItem.Visible = pairs && ! paused && tone != "busy" && tone != "pending";
        foreach (ToolStripMenuItem item in pauseItems)
            item.Visible = pairs && ! paused;
        string label = attention != null && attention != summary ? summary + "\n" + attention : summary;
        // the name first, unless it is all there is to say or there is no room for it
        if (label != "Peergos" && label.Length + 8 <= MAX_TOOLTIP)
            label = "Peergos\n" + label;
        tray.Text = Truncate(label, MAX_TOOLTIP);
    }

    // Nothing is assumed of the reply: the poll behind it is what moves the icon and
    // the label, so a request that failed leaves both where they were rather than
    // reporting a state we did not reach.
    private void Post(string api)
    {
        ThreadPool.QueueUserWorkItem(_ =>
        {
            LocalPost(api);
            try { BeginInvoke((Action) (() => PollStatus())); }
            catch (InvalidOperationException) { } // window gone, we are shutting down
        });
    }

    // One local api call, as the sync and mount apis are: a POST with no body, answered only
    // over loopback. The reply is the body, or null if the server could not be reached.
    private string LocalPost(string api)
    {
        try
        {
            var request = (HttpWebRequest) WebRequest.Create("http://localhost:" + port + "/peergos/v0/" + api);
            if (localToken != null)
                request.Headers["X-Peergos-Local-Token"] = localToken;
            // the localhost API only answers POST - a GET is a 405
            request.Method = "POST";
            request.ContentLength = 0;
            request.Timeout = 5_000;
            request.ReadWriteTimeout = 5_000;
            using (request.GetRequestStream()) { }
            using (var response = request.GetResponse())
            using (var reader = new StreamReader(response.GetResponseStream()))
                return reader.ReadToEnd();
        }
        catch
        {
            return null;
        }
    }

    private static string Truncate(string s, int max)
    {
        return s.Length <= max ? s : s.Substring(0, max - 3) + "...";
    }

    // The top level fields of the status reply, so that reading a handful of them
    // doesn't cost a framework reference. Strings arrive unquoted and anything else -
    // true, false, a number - as the text it was written as. Nested objects are
    // skipped, so a pair's "state" can't be mistaken for the global one.
    private static Dictionary<string, string> ParseTopLevelFields(string json)
    {
        var fields = new Dictionary<string, string>();
        string key = null;
        int depth = 0;
        for (int i = 0; i < json.Length; i++)
        {
            char c = json[i];
            if (c == '{' || c == '[')
                depth++;
            else if (c == '}' || c == ']')
            {
                depth--;
                key = null;
            }
            else if (c == '"')
            {
                // always consume the whole string, so braces inside one don't count
                string text = ReadString(json, ref i);
                if (depth != 1)
                    continue;
                int next = i + 1;
                while (next < json.Length && char.IsWhiteSpace(json[next]))
                    next++;
                if (next < json.Length && json[next] == ':')
                    key = text;
                else if (key != null)
                {
                    fields[key] = text;
                    key = null;
                }
            }
            else if (depth == 1 && key != null && c != ':' && c != ',' && ! char.IsWhiteSpace(c))
            {
                // an unquoted value: true, false, null or a number, taken as written
                int start = i;
                while (i + 1 < json.Length && ",}] \t\r\n".IndexOf(json[i + 1]) < 0)
                    i++;
                fields[key] = json.Substring(start, i - start + 1);
                key = null;
            }
        }
        return fields;
    }

    // Reads the string starting at the quote json[i], leaving i on the closing quote.
    private static string ReadString(string json, ref int i)
    {
        var text = new StringBuilder();
        for (i++; i < json.Length && json[i] != '"'; i++)
        {
            if (json[i] != '\\' || i + 1 >= json.Length)
            {
                text.Append(json[i]);
                continue;
            }
            switch (json[++i])
            {
                case 'n': text.Append('\n'); break;
                case 't': text.Append('\t'); break;
                case 'r': text.Append('\r'); break;
                case 'b': text.Append('\b'); break;
                case 'f': text.Append('\f'); break;
                case 'u':
                    if (i + 4 < json.Length)
                    {
                        text.Append((char) Convert.ToInt32(json.Substring(i + 1, 4), 16));
                        i += 4;
                    }
                    break;
                default: text.Append(json[i]); break; // \" \\ \/
            }
        }
        return text.ToString();
    }

    private Icon IconFor(string tone)
    {
        Icon cached;
        if (! icons.TryGetValue(tone, out cached))
        {
            cached = BuildIcon(tone);
            icons[tone] = cached;
        }
        return cached;
    }

    // Fully qualified: Form.Icon is an inherited instance property of the same name,
    // and these are static methods.
    // Not disposed: the fallback is a shared static that must outlive us, and this is
    // called a handful of times at most.
    internal static Icon AppIcon()
    {
        return System.Drawing.Icon.ExtractAssociatedIcon(Application.ExecutablePath) ?? SystemIcons.Application;
    }

    // The Sync page's disc for the state is a badge on the constant Peergos icon, so the
    // icon is always present - with no sync pairs it is just the plain icon. Removing it
    // would leave the server running with no way to reopen or quit it.
    private static Icon BuildIcon(string tone)
    {
        Size size = SystemInformation.SmallIconSize;
        using (var scaled = new Icon(AppIcon(), size))
        {
            Color disc;
            if (! DiscColour(tone, out disc))
                return (Icon) scaled.Clone();

            using (var bitmap = new Bitmap(size.Width, size.Height))
            using (var g = Graphics.FromImage(bitmap))
            {
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.DrawIcon(scaled, new Rectangle(0, 0, size.Width, size.Height));

                // As the Linux icon is drawn for 16 pixels: a disc 9 across in a ring of 1,
                // in the bottom right, and whole pixels at that size.
                g.PixelOffsetMode = PixelOffsetMode.Half;
                float ring = size.Width / 16f, across = size.Width * 9 / 16f;
                float left = size.Width - across - ring, top = size.Height - across - ring;
                using (var white = new SolidBrush(Color.White))
                using (var fill = new SolidBrush(disc))
                {
                    g.FillEllipse(white, left - ring, top - ring, across + 2 * ring, across + 2 * ring);
                    g.FillEllipse(fill, left, top, across, across);
                    DrawSign(g, white, tone, left, top, across);
                }

                IntPtr handle = bitmap.GetHicon();
                try { return (Icon) System.Drawing.Icon.FromHandle(handle).Clone(); }
                finally { DestroyIcon(handle); }
            }
        }
    }

    // The Sync page's sign for the state on its 24 unit grid, so that a state is told by
    // its shape as well as by its colour. Pending and error lose the page's circle, which
    // the disc already is, and the pause bars stand a unit further apart, to stay two
    // bars at 16 pixels.
    private static void DrawSign(Graphics g, Brush white, string tone, float left, float top, float across)
    {
        float unit = across * 0.7f / 24, x = left + across / 2 - 12 * unit, y = top + across / 2 - 12 * unit;
        Func<float, float, PointF> at = (px, py) => new PointF(x + px * unit, y + py * unit);
        using (var pen = new Pen(white, 4.4f * unit) { StartCap = LineCap.Round, EndCap = LineCap.Round, LineJoin = LineJoin.Round })
        {
            switch (tone)
            {
                case "ok":
                    g.DrawLines(pen, new[] { at(20, 6), at(9, 17), at(4, 12) });
                    break;
                case "busy":
                    g.DrawArc(pen, x + 3 * unit, y + 3 * unit, 18 * unit, 18 * unit, 0, 312);
                    g.DrawLines(pen, new[] { at(21, 4), at(21, 9), at(16, 9) });
                    break;
                case "paused":
                    g.DrawLine(pen, at(8, 5.5f), at(8, 18.5f));
                    g.DrawLine(pen, at(16, 5.5f), at(16, 18.5f));
                    break;
                case "pending":
                    g.DrawLines(pen, new[] { at(12, 5), at(12, 12.6f), at(16.6f, 15.6f) });
                    break;
                default:
                    g.DrawLine(pen, at(12, 4.5f), at(12, 13.5f));
                    // a line of no length draws nothing here, so the dot is a disc as wide as the pen
                    g.FillEllipse(white, x + 9.8f * unit, y + 17 * unit, 4.4f * unit, 4.4f * unit);
                    break;
            }
        }
    }

    // The Sync page's colour for each state, so the tray and the page agree.
    private static bool DiscColour(string tone, out Color colour)
    {
        switch (tone)
        {
            case "ok":      colour = Color.FromArgb(20, 107, 87);  return true;
            case "busy":    colour = Color.FromArgb(52, 149, 245); return true;
            case "paused":  colour = Color.FromArgb(180, 83, 9);   return true;
            case "pending": colour = Color.FromArgb(86, 101, 113); return true;
            case "error":   colour = Color.FromArgb(241, 81, 81);  return true;
            default:        colour = Color.Empty;                  return false; // none: nothing to report
        }
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool DestroyIcon(IntPtr handle);
}
