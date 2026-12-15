import java.nio.file.*;

/** Stopping a sync left the writable secret link Add folder made for the folder, so the link stayed live with nothing
 *  using it, and Drive went on showing the folder as shared by link.
 *
 *  Each folder is added as Add folder adds one, with its two pickers answered in their place. Stopping it then deletes
 *  that link and no other: a link of the user's own to the same folder stays, and so does the sync's own once it holds
 *  more than the folder. A link already deleted elsewhere, which is how a sync is revoked, or one that can't be
 *  reached, still lets the folder stop syncing, and the second says the link is left. A folder renamed in Drive since it
 *  was added loses its link all the same, and so does one whose delete loses a race with another device's write, once
 *  tried again; a delete that lost it only after the link went says nothing. The page shows it is busy until the delete
 *  is done. No file goes on either side.
 *
 *  Usage: java -cp ../server/Peergos.jar SyncStopLinkTest.java [engine] [url]
 */
public class SyncStopLinkTest {

    static final String HELPERS = "window.__t = window.__t || {"
            + " done: {},"
            + " ctx() { return window.__sync.context; },"
            + " path(name) { return '/' + this.ctx().username + '/' + name; },"
            // a java future's result, or its failure, kept under key for the test to wait on
            + " run(key, future) { const t = this; t.done[key] = undefined;"
            + "   future.thenApply(x => { t.done[key] = {ok: x}; return null; })"
            + "     .exceptionally(e => { t.done[key] = {err: '' + e}; return null; }); },"
            + " labelOf(link) { return link.substring(link.lastIndexOf('/', link.indexOf('#')) + 1, link.indexOf('#')); },"
            + " mkdir(key, name) { const c = this.ctx(); this.run(key, c.getByPath('/' + c.username)"
            + "   .thenCompose(o => o.get().mkdir(name, c.network, false, java.util.Optional.empty(), c.crypto))); },"
            + " ownLink(key, name) { const c = this.ctx(), t = this; this.run(key,"
            + "   c.createSecretLink(this.path(name), false, java.util.Optional.empty(), '', '', false).thenApply(p => t.labelOf(c.getLinkString(p)))); },"
            + " links(key, name) { const c = this.ctx(), t = this; this.run(key,"
            + "   c.getDirectorySharingState(peergos.client.PathUtils.directoryToPath([c.username]))"
            + "     .thenApply(s => (s.hasLink(name) ? 'icon:' : 'none:') + s.get(name).links.toArray([]).map(l => t.labelOf(c.getLinkString(l))).join(','))); },"
            // as the share dialog's Add to an existing link does
            + " widen(key, label, name) { const c = this.ctx(), t = this; this.run(key, c.getAllSecretLinks().thenCompose(all =>"
            + "   c.addToSecretLink(all.toArray([]).find(l => t.labelOf(c.getLinkString(l.props)) === label), t.path(name), false))); },"
            + " rename(key, from, to) { const c = this.ctx(), t = this; this.run(key, c.getByPath('/' + c.username).thenCompose(p =>"
            + "   c.getByPath(t.path(from)).thenCompose(f => f.get().rename(to, p.get(), peergos.client.PathUtils.toPath([c.username], from), c)))); },"
            + " exists(key, path) { this.run(key, this.ctx().getByPath(path).thenApply(o => o.isPresent())); },"
            // as the share dialog deletes a link, which is how a sync is revoked from another device
            + " revoke(key, name, label) { const c = this.ctx(), t = this; this.run(key,"
            + "   c.getDirectorySharingState(peergos.client.PathUtils.directoryToPath([c.username])).thenCompose(s => {"
            + "     const l = s.get(name).links.toArray([]).find(l => t.labelOf(c.getLinkString(l)) === label);"
            + "     return c.deleteSecretLink(l.getLinkLabel(), peergos.client.PathUtils.toPath([c.username], name), false); })); }"
            + "}; return 1;";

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
        String url = own != null ? own.url() : given;
        Fixtures.Account me = Fixtures.account(url);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-syncstop-"), headless)) {
            d.setWindowRect(1280, 900);
            // opened as the apps open it, or the sync api refuses the page
            d.navigate(Server.launchUrl(url));
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            Page.gotoView(d, "Sync", "confirmRemove", "__sync");
            d.script(HELPERS);

            // the pair's own link was the folder's only one: it goes, and Drive no longer shows a link
            Path music = addFolder(d, "music");
            String musicLink = labelOf(d, "music");
            check(links(d, "music").contains(musicLink) && links(d, "music").startsWith("icon:"), "Add folder makes a link: " + links(d, "music"));
            String body = stop(d, "music");
            awaitLinks(d, "music", "none:");
            check(body.contains("No files are deleted"), "the question says no files are deleted, not nothing: " + body);
            check(body.contains("delete the link it syncs through"), "the question says the link goes: " + body);
            check(call(d, "exists", "/" + me.name() + "/music/song.mp3").equals("true"), "the synced file stays in Drive");
            check(Files.exists(music.resolve("song.mp3")), "the synced file stays on this device");
            System.out.println("  ok   stopping a sync deletes the link it was added with, so Drive shows none");

            // a link the user made to the same folder is not the sync's, and stays
            call(d, "mkdir", "photos");
            String usersLink = call(d, "ownLink", "photos");
            addFolder(d, "photos");
            String photosLink = labelOf(d, "photos");
            stop(d, "photos");
            awaitLinks(d, "photos", "icon:" + usersLink);
            check(! usersLink.equals(photosLink), "two links");
            System.out.println("  ok   a link of the user's own to the folder stays");

            // the sync's link since put to another use by adding a file to it in the share dialog: it stays
            addFolder(d, "videos");
            String videosLink = labelOf(d, "videos");
            call(d, "mkdir", "other");
            call(d, "widen", videosLink, "other");
            stop(d, "videos");
            WebDriver.sleep(10_000);
            check(links(d, "videos").equals("icon:" + videosLink), "a link holding more than the folder stays: " + links(d, "videos"));
            System.out.println("  ok   the sync's link, once it holds more than the folder, stays");

            // revoked from another device, as the maintainer means a sync to be: it stops all the same, saying nothing
            addFolder(d, "docs");
            String docsLink = labelOf(d, "docs");
            call(d, "revoke", "docs", docsLink);
            stop(d, "docs");
            WebDriver.sleep(5000);
            check("".equals(errors(d)), "nothing to report for a link already gone: " + errors(d));
            check(links(d, "docs").equals("none:"), "no link: " + links(d, "docs"));
            System.out.println("  ok   a link already deleted elsewhere: the folder stops syncing, with nothing to report");

            // the server out of reach once the device has let go: the folder stops syncing, and the page says the link is left
            Path notes = addFolder(d, "notes");
            String notesLink = labelOf(d, "notes");
            d.script("window.__unreachable = true;"
                    + "if (! window.__xhrSend) { window.__xhrSend = XMLHttpRequest.prototype.send; const open = XMLHttpRequest.prototype.open;"
                    + "  XMLHttpRequest.prototype.open = function(m, u) { this.__url = '' + u; return open.apply(this, arguments); };"
                    + "  XMLHttpRequest.prototype.send = function() {"
                    + "    if (window.__unreachable && ! this.__url.includes('/peergos/v0/sync/')) { const x = this; setTimeout(() => x.onerror && x.onerror(new Error('unreachable')), 0); return; }"
                    + "    return window.__xhrSend.apply(this, arguments); }; }"
                    + "return 1;");
            stop(d, "notes");
            d.waitUntil("the link left reported", () -> errors(d).contains("didn't finish") ? true : null, 120_000);
            check(errors(d).contains("/" + me.name() + "/notes"), "the report names the folder: " + errors(d));
            d.script("window.__unreachable = false; return 1;");
            check(links(d, "notes").contains(notesLink), "the link is left: " + links(d, "notes"));
            check(Files.exists(notes.resolve("song.mp3")), "the synced file stays on this device");
            System.out.println("  ok   out of reach: the folder stops syncing, and the page says its link is left");

            // renamed in Drive since it was added: the page still knows it by its old path, and its link goes all the same
            addFolder(d, "albums");
            String albumsLink = labelOf(d, "albums");
            call(d, "rename", "albums", "records");
            stop(d, "albums");
            awaitLinks(d, "records", "none:");
            check(! links(d, "records").contains(albumsLink), "the renamed folder's link is gone");
            System.out.println("  ok   a folder renamed in Drive since it was added loses its link too");

            // another device's write lands while the folder's keys are replaced: the delete is refused, tried again, and goes
            addFolder(d, "clips");
            String clipsLink = labelOf(d, "clips");
            d.script("const c = window.__sync.context, real = c.deleteSecretLinkFrom; window.__refused = 0;"
                    + "c.deleteSecretLinkFrom = function() { if (window.__refused++ > 0) return real.apply(this, arguments);"
                    + "  const f = peergos.shared.util.Futures.incomplete(), id = c.signer.publicKeyHash.toString();"
                    + "  f.completeExceptionally(peergos.shared.storage.PointerCasException.fromString('PointerCAS:' + id + ',1,' + id)); return f; };"
                    + "return 1;");
            stop(d, "clips");
            awaitLinks(d, "clips", "none:");
            check(! links(d, "clips").contains(clipsLink), "the link is gone");
            check(((Number) d.script("return window.__refused")).intValue() == 2, "deleted on the second try: " + d.script("return window.__refused"));
            check(! errors(d).contains("clips"), "nothing reported for a delete that went on the second try: " + errors(d));
            System.out.println("  ok   a delete that loses a race with another device's write is tried again, and the link goes");

            // the race lost once the link itself has gone: the second try finds nothing to delete, and there is nothing to
            // report, least of all a link to delete from Share, which would be another device's. The page is busy till then.
            addFolder(d, "tracks");
            d.script("const c = window.__sync.context, real = c.deleteSecretLinkFrom; window.__halfway = 0;"
                    + "c.deleteSecretLinkFrom = function() { c.deleteSecretLinkFrom = real; window.__halfway++;"
                    + "  const f = peergos.shared.util.Futures.incomplete(), id = c.signer.publicKeyHash.toString();"
                    + "  const refused = () => f.completeExceptionally(peergos.shared.storage.PointerCasException.fromString('PointerCAS:' + id + ',1,' + id));"
                    + "  real.apply(c, arguments).thenApply(x => { refused(); return null; }).exceptionally(e => { refused(); return null; }); return f; };"
                    + "return 1;");
            stop(d, "tracks");
            d.waitForScript("the page busy while the link goes", "window.__sync.showSpinner", 10_000);
            awaitLinks(d, "tracks", "none:");
            d.waitForScript("the page done with the link", "! window.__sync.showSpinner", 60_000);
            check(((Number) d.script("return window.__halfway")).intValue() == 1, "one refused delete: " + d.script("return window.__halfway"));
            check(! errors(d).contains("tracks"), "nothing reported for a link the refused try deleted: " + errors(d));
            System.out.println("  ok   a delete refused only after its link went says nothing, and the page is busy until it is done");
        } finally {
            if (own != null)
                own.close();
        }
        System.out.println("PASS");
    }

    /** Adds a folder of this device's, holding one file, as Add folder does, and waits for the file to reach Drive */
    private static Path addFolder(WebDriver d, String name) throws Exception {
        Path local = Temp.directory("peergos-syncstop-" + name + "-");
        Files.write(local.resolve("song.mp3"), new byte[1000]);
        if (! "true".equals(call(d, "exists", "/" + d.script("return window.__sync.context.username") + "/" + name)))
            call(d, "mkdir", name);
        d.script("const v = window.__sync, name = arguments[0], dir = arguments[1];"
                + "v.getHostDir = () => v.completed(dir);"
                + "v.getPeergosDir = () => v.completed({path: window.__t.path(name), deletes: {syncLocalDeletes: true, syncRemoteDeletes: true}});"
                + "v.addSyncPair(); return 1;", name, local.toString());
        d.waitForScript(name + " added", "window.__sync.syncPairs.some(p => p.remotepath.endsWith('/' + " + quote(name) + ") && p.label)", 60_000);
        String user = String.valueOf(d.script("return window.__sync.context.username"));
        d.waitUntil(name + "/song.mp3 synced", () -> "true".equals(call(d, "exists", "/" + user + "/" + name + "/song.mp3")) ? true : null, 120_000);
        return local;
    }

    private static String labelOf(WebDriver d, String name) {
        return String.valueOf(d.script("return window.__sync.syncPairs.find(p => p.remotepath.endsWith('/' + arguments[0])).label", name));
    }

    /** Stops syncing the folder as a person does, and returns what the question said */
    private static String stop(WebDriver d, String name) {
        Object clicked = d.script("const card = [...document.querySelectorAll('.pg-card')]"
                + "  .find(c => c.querySelector('.pg-endpoint__value--link').title.endsWith('/' + arguments[0]));"
                + "const b = card && [...card.querySelectorAll('button')].find(b => b.textContent.trim() === 'Stop syncing');"
                + "if (b) { b.click(); return true; } return false;", name);
        check(Boolean.TRUE.equals(clicked), "a Stop syncing button for " + name);
        d.waitForScript("the stop question", "document.getElementById('confirm-body-id')", 10_000);
        String body = String.valueOf(d.script("return document.getElementById('confirm-body-id').textContent"));
        d.script("[...document.querySelectorAll('.pg-dialog button')].find(b => b.textContent.trim() === 'Yes').click(); return 1;");
        d.waitForScript(name + " gone from the page", "! window.__sync.syncPairs.some(p => p.remotepath.endsWith('/' + " + quote(name) + "))", 30_000);
        return body;
    }

    private static String links(WebDriver d, String name) {
        return call(d, "links", name);
    }

    private static void awaitLinks(WebDriver d, String name, String expected) {
        try {
            d.waitUntil(name + "'s links to be " + expected, () -> links(d, name).equals(expected) ? true : null, 120_000);
        } catch (IllegalStateException e) {
            throw new AssertionError(name + "'s links should be " + expected + " but are " + links(d, name));
        }
    }

    private static String errors(WebDriver d) {
        return String.valueOf(d.script("return [...document.querySelectorAll('.Vue-Toastification__toast--error')].map(t => t.textContent.trim()).join(' | ')"));
    }

    /** Runs one of the helpers and returns its result, failing on its failure */
    private static String call(WebDriver d, String helper, Object... args) {
        d.script("window.__t[arguments[0]](arguments[0], ...[...arguments].slice(1)); return 1;", prepend(helper, args));
        return result(d, helper);
    }

    private static String result(WebDriver d, String key) {
        d.waitForScript(key, "window.__t.done[" + quote(key) + "] !== undefined", 60_000);
        Object err = d.script("return window.__t.done[arguments[0]].err || null", key);
        if (err != null)
            throw new IllegalStateException(key + " failed: " + err);
        return String.valueOf(d.script("return '' + window.__t.done[arguments[0]].ok", key));
    }

    private static Object[] prepend(String first, Object[] rest) {
        Object[] all = new Object[rest.length + 1];
        all[0] = first;
        System.arraycopy(rest, 0, all, 1, rest.length);
        return all;
    }

    private static String quote(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static void check(boolean ok, String what) {
        if (! ok)
            throw new AssertionError("FAIL: " + what);
    }
}
