import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.display.FileRef;
import peergos.shared.display.Text;
import peergos.shared.social.FollowRequestWithCipherText;
import peergos.shared.social.SocialFeed;
import peergos.shared.social.SocialPost;
import peergos.shared.user.UserContext;
import peergos.shared.user.fs.AsyncReader;
import peergos.shared.util.PathUtil;
import peergos.shared.util.Serialize;

import java.net.URI;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/** The news feed between two friends: a folder one shared with the other, a post, a reply to it,
 *  and a post of one's own edited and deleted from its menu - what the feed did before it was
 *  restyled. The page is found by its words and the ids it has always had, so the same test runs
 *  on either look.
 *
 *  Usage: java -cp ../server/Peergos.jar NewsFeedViewTest.java [engine] [peergos url]
 */
public class NewsFeedViewTest {

    static final String PASSWORD = "testpassword";

    public static void main(String[] args) throws Exception {
        run(args);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Server own = given == null ? Server.start(Paths.get("..", "server").toAbsolutePath().normalize()) : null;
        String url = own != null ? own.url() : given;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-newsfeed-"), headless)) {
            String s = Long.toString(System.currentTimeMillis() % 100000);
            String me = "maria" + s, friend = "anna" + s, folder = "Trip" + s;
            seed(url, me, friend, folder);
            d.setWindowRect(1280, 900);

            String theirs = "Hello from " + friend, mine = "My first post " + s, reply = "Nice one " + s;
            signIn(d, url, friend);
            openFeed(d);
            post(d, theirs, true);
            System.out.println("  ok   a new post appears in its author's feed");

            // two comments with a reply each, which reach the feed only through the post they are under,
            // and two replies that are all of their threads that was shared
            Crypto crypto = Builder.initCrypto();
            UserContext them = signInApi(url, friend, crypto);
            String thread = write(them, "A thread " + s, null), comment = null;
            Set<String> words = new TreeSet<>();
            for (String n : List.of("first", "second")) {
                comment = write(them, "The " + n + " comment", thread);
                write(them, "The reply to the " + n, comment);
                if (n.equals("first")) { // it gets new keys, as when a friend is removed, and is listed once more with them
                    them.unShareReadAccess(PathUtil.get(comment), me).join();
                    list(them, comment, thread);
                }
                String last = write(them, "Last in the " + n, write(them, "Next in the " + n, write(them, "Start of the " + n, null)));
                them.shareReadAccessWith(PathUtil.get(last), Set.of(me)).join();
                words.addAll(List.of("The " + n + " comment", "The reply to the " + n, "Start of the " + n, "Next in the " + n, "Last in the " + n));
            }
            them.shareReadAccessWith(PathUtil.get(thread), Set.of(me)).join();

            Page.logout(d);
            signIn(d, url, me);
            openFeed(d);
            d.waitUntil("the friend's post and shares, and " + words, () -> {
                if (feedText(d).contains(theirs) && words.stream().allMatch(feedText(d)::contains) && Boolean.TRUE.equals(d.script("const names = [...document.querySelectorAll('#feed a')].map(a => a.textContent.trim());"
                        + " return names.includes(arguments[0]) && names.includes(arguments[1]);", folder, folder + ".bin")))
                    return true;
                d.script("const b = document.querySelector('[aria-label=Refresh]'); if (b && !b.disabled) b.click(); return 1;");
                WebDriver.sleep(3000);
                return null;
            }, 120_000);
            System.out.println("  ok   a friend's post and the folder and file they shared all reach the feed");
            System.out.println("  ok   with a post come all its comments and their replies, and with a reply all it is under");
            // the second comment's home server doesn't answer
            d.script("const c = window.__feed.context, real = c.getFile, away = arguments[0]; c.getFile = function(ref) {"
                    + " return ref.path.endsWith(away) ? peergos.shared.util.Futures.incomplete() : real.call(c, ref); };"
                    + " document.querySelector('[aria-label=Refresh]').click(); return 1;", comment.substring(1));
            d.waitForScript("the feed without that comment", "(t => t.includes('The first comment') && ! t.includes('The second comment'))(document.querySelector('#feed').textContent)"
                    + " && ! document.querySelector('[aria-label=Refresh]').disabled", 30_000);
            d.script("delete window.__feed.context.getFile; return 1;");
            System.out.println("  ok   a comment that can't be fetched is left out, and the feed doesn't wait for it");

            // What another device has listed already is still new here. Its writes can also make the update fail as a
            // conflict, which is tried again. The answers are stand-ins: the feed as the server has it, and the errors.
            String later = "Later" + s;
            them = signInApi(url, friend, crypto);
            them.getUserRoot().join().mkdir(later, them.network, false, Optional.empty(), crypto).join();
            them.shareReadAccessWith(PathUtil.get(friend, later), Set.of(me)).join();
            SocialFeed onTheOther = signInApi(url, me, crypto).getSocialFeed().join().update().join();
            onTheOther.setLastSeenIndex(onTheOther.getFeedSize()).join();
            WebDriver.sleep(8000); // the page keeps the root pointer it read for 7 s
            // the list starts after the friend's three groups and the folder, which leaves Show more something to add
            d.script("window.__feed.pageEndIndex = 4; return 1;");
            refresh(d, "Concurrent modification of a file or directory!", "PointerCAS:one,2,three");
            d.waitForScript("a share seen on another device first", "[...document.querySelectorAll('#feed a')].some(a => a.textContent.trim() === " + js(later) + ")", 60_000);
            refresh(d, "Storage+quota+reached!");
            d.waitForScript("a failed refresh to say so and end", "[...document.querySelectorAll('.Vue-Toastification__toast')].some(t => t.textContent.includes('Storage quota reached!'))"
                    + " && ! document.querySelector('[aria-label=Refresh]').disabled", 30_000);
            System.out.println("  ok   a refresh lists what another device has seen first, and one that fails says so and ends");

            d.script("const f = window.__feed; f.socialFeed.getShared = () => { delete f.socialFeed.getShared;"
                    + " const read = peergos.shared.util.Futures.incomplete(); read.completeExceptionally({getMessage: () => 'Unable to connect'}); return read; };"
                    + " document.querySelector('.feed__more button').click(); return 1;");
            d.waitForScript("older entries that can't be read to say so and leave the button", "[...document.querySelectorAll('.Vue-Toastification__toast')].some(t => t.textContent.includes('Unable to connect'))"
                    + " && ! document.querySelector('.feed__more button').disabled", 30_000);
            d.script("document.querySelector('.feed__more button').click(); return 1;");
            d.waitForScript("the older folder below what the failed refresh left listed", "[" + js(folder) + ", " + js(later) + "].every(n => [...document.querySelectorAll('#feed a')].some(a => a.textContent.trim() === n))", 30_000);
            System.out.println("  ok   Show more without a connection says so, and pressed again adds the older entries");

            clickNear(d, theirs, "Reply");
            composer(d, reply, false);
            d.waitForScript("the reply", "document.querySelector('#feed').textContent.includes(" + js(reply) + ")", 60_000);
            them = signInApi(url, friend, crypto);
            them.getSocialFeed().join().update().join();
            if (read(them, linkOf(d, theirs)).comments.size() != 1)
                throw new AssertionError("The reply should be added to the post it is to, for whoever reads that");
            System.out.println("  ok   a reply to a friend's post appears under it, and is added to it on their side");

            // Sent while the server cannot be reached, a post with a file, and a comment on a shared
            // file, which hashes the file it reads from the server, say so and give the composer back.
            d.script("[...document.querySelectorAll('button')].find(b => b.textContent.trim() === 'New Post').click(); return 1;");
            d.waitForScript("the composer", "!!document.querySelector('#social-post-text')", 30_000);
            // made in the page, as safaridriver cannot give a file input one from disk
            d.script("const made = new DataTransfer(); made.items.add(new File([new Uint8Array(100000)], 'feed-offline.bin'));"
                    + " const input = document.querySelector('#uploadInput'); input.files = made.files;"
                    + " input.dispatchEvent(new Event('change')); return 1;");
            d.waitForScript("the file attached", "!!document.querySelector('.social-post__files')"
                    + " && document.querySelector('.social-post__files').textContent.includes('feed-offline.bin')", 10_000);
            failsOffline(d, "A post with a file");
            d.script("let n = [...document.querySelectorAll('#feed a')].find(a => a.textContent.trim() === arguments[0]);"
                    + " const hit = el => [...el.querySelectorAll('button')].find(b => b.textContent.trim() === 'Comment');"
                    + " while (n && ! hit(n)) n = n.parentElement;"
                    + " hit(n).click(); return 1;", folder + ".bin");
            d.waitForScript("the composer", "!!document.querySelector('#social-post-text')", 30_000);
            failsOffline(d, "A comment on a shared file");
            System.out.println("  ok   a post with a file and a comment on a shared file, sent while the server cannot be reached, say so and give the composer back");

            post(d, mine, true);
            openPostMenu(d, mine);
            menuItem(d, "Edit");
            d.waitForScript("the post to edit", "document.querySelector('#social-post-text') && document.querySelector('#social-post-text').value === " + js(mine), 30_000);
            d.script("[...document.querySelectorAll('button')].find(b => b.textContent.trim() === 'Cancel').click(); return 1;");
            d.waitForScript("the editor closed", "!document.querySelector('#social-post-text')", 30_000);
            // a comment that comes in on another device while the post is edited stays on it: saved after the 7 s the
            // page keeps what it read, an old copy would replace it, and saved at once the first try is refused
            String link = linkOf(d, mine);
            for (int edits = 1; edits <= 2; edits++) {
                openPostMenu(d, mine);
                menuItem(d, "Edit");
                write(signInApi(url, friend, crypto), "While you edit", link);
                signInApi(url, me, crypto).getSocialFeed().join().update().join();
                if (edits == 1)
                    WebDriver.sleep(8000);
                composer(d, mine + ", edit " + edits, false);
                SocialPost now = read(signInApi(url, me, crypto), link);
                if (now.comments.size() != edits || ! now.body.get(0).inlineText().equals(mine + ", edit " + edits))
                    throw new AssertionError("Edit " + edits + " should keep the comments: " + now.comments + ", " + now.body.get(0).inlineText());
            }
            System.out.println("  ok   an edit keeps a comment that came in while it was open");
            // a post whose sharing can't be read says so, rather than leave Post greyed out for good
            d.script("const c = " + Page.VUE + ".root().$store.state.context, real = c.sharedWith;"
                    + " c.sharedWith = function() { c.sharedWith = real; const f = peergos.shared.util.Futures.incomplete();"
                    + "  f.completeExceptionally({detailMessage: 'refused', getMessage: () => 'refused', toString: () => 'refused'}); return f; }; return 1;");
            openPostMenu(d, mine);
            menuItem(d, "Edit");
            d.waitForScript("the failed lookup's error", "[...document.querySelectorAll('.Vue-Toastification__toast')].some(t => t.textContent.includes('refused'))", 30_000);
            d.script("[...document.querySelectorAll('button')].find(b => b.textContent.trim() === 'Cancel').click(); return 1;");
            d.waitForScript("the editor closed", "!document.querySelector('#social-post-text')", 30_000);
            // the composer is a dialog like the others: escape closes it too
            d.script("[...document.querySelectorAll('button')].find(b => b.textContent.trim() === 'New Post').click(); return 1;");
            d.waitForScript("the composer", "!!document.querySelector('#social-post-text')", 30_000);
            d.sendKeys(d.find("#social-post-text"), "\uE00C");
            d.waitForScript("the composer closed by escape", "!document.querySelector('#social-post-text')", 10_000);
            // a click anywhere else closes the menu, outside the feed's column as well as in it
            openPostMenu(d, mine);
            d.click(d.find(".newsfeed-view h1"));
            d.waitForScript("the menu closed by a click elsewhere", "!document.querySelector('#editMenu')", 10_000);
            openPostMenu(d, mine);
            d.sendKeys(d.find("#editMenu"), "\uE00C");
            d.waitForScript("the menu closed by escape", "!document.querySelector('#editMenu')", 10_000);
            openPostMenu(d, mine);
            menuItem(d, "Delete");
            d.waitForScript("the deletion to confirm", "!!document.querySelector('.pg-dialog')", 30_000);
            d.script("[...document.querySelectorAll('.pg-dialog button')].find(b => b.textContent.trim() === 'Yes').click(); return 1;");
            d.waitForScript("the post gone", "!document.querySelector('#feed').textContent.includes(" + js(mine) + ")", 60_000);
            System.out.println("  ok   one's own post opens for editing from its menu, the composer closes on escape, the menu closes on a click elsewhere or escape, and the post is deleted from it once confirmed");

            d.script("[...document.querySelectorAll('#feed a')].find(a => a.textContent.trim() === arguments[0]).click(); return 1;", folder);
            d.waitForScript("the shared folder in the drive", "(() => { let r = null; r = " + Page.VUE + ".root();"
                    + " const q = [r]; while (q.length) { const c = q.shift(); if (! c) continue;"
                    + "   if (typeof c.downloadFile === 'function' && c.currentDir) return c.currentDir.getName() === " + js(folder) + ";"
                    + "   q.push(..." + Page.VUE + ".children(c)); } return false; })()", 60_000);
            System.out.println("  ok   the shared folder's name opens it in the drive");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }

    static String js(String s) {
        return "'" + s.replace("'", "\\'") + "'";
    }

    /** Two friends, and a folder and a file one of them shares with the other. */
    static void seed(String url, String me, String friend, String folder) throws Exception {
        Crypto crypto = Builder.initCrypto();
        NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
        for (String name : List.of(me, friend))
            UserContext.signUp(name, PASSWORD, "", network.clear(), crypto).join();
        UserContext a = signInApi(url, me, crypto), b = signInApi(url, friend, crypto);
        a.sendInitialFollowRequest(friend).join();
        for (FollowRequestWithCipherText req : b.processFollowRequests().join())
            b.sendReplyFollowRequest(req, true, true).join();
        a.processFollowRequests().join();
        b.getUserRoot().join().mkdir(folder, b.network, false, Optional.empty(), crypto).join();
        b.shareReadAccessWith(PathUtil.get(friend, folder), Set.of(me)).join();
        byte[] data = new byte[200_000];
        new Random(1).nextBytes(data);
        b.getUserRoot().join().uploadOrReplaceFile(folder + ".bin", new AsyncReader.ArrayBacked(data), 0, data.length, b.network, crypto, x -> {}).join();
        b.shareReadAccessWith(PathUtil.get(friend, folder + ".bin"), Set.of(me)).join();
    }

    static UserContext signInApi(String url, String name, Crypto crypto) throws Exception {
        return UserContext.signIn(name, PASSWORD, mfa -> null,
                Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join(), crypto).join();
    }

    /** A post from an hour ago, or a comment a minute after what it is to, sent to whoever wrote that. Returns its path. */
    static String write(UserContext by, String words, String parent) {
        LocalDateTime when = parent == null ? LocalDateTime.now(ZoneOffset.UTC).minusHours(1) : read(by, parent).postTime.plusMinutes(1);
        SocialPost post = new SocialPost(by.username, List.of(new Text(words)), when, SocialPost.Resharing.Friends,
                Optional.ofNullable(parent).map(p -> refTo(by, p)), List.of(), List.of());
        Path made = by.getSocialFeed().join().createNewPost(post).join().left;
        String path = "/" + String.join("/", PathUtil.components(made));
        if (parent != null && ! parent.startsWith("/" + by.username + "/"))
            by.shareReadAccessWith(made, Set.of(parent.split("/")[1])).join();
        else if (parent != null)
            list(by, path, parent); // the entry it has by now was made on this machine, so on Windows its path has backslashes
        return path;
    }

    static void list(UserContext by, String comment, String parent) {
        byte[] raw = read(by, parent).addComment(refTo(by, comment)).serialize();
        by.getByPath(parent).join().get().overwriteFile(AsyncReader.build(raw), raw.length, by.network, by.crypto, x -> {}).join();
    }

    static FileRef refTo(UserContext by, String post) {
        return new FileRef(post, by.getByPath(post).join().get().readOnlyPointer(), read(by, post).contentHash(by.crypto.hasher).join());
    }

    static SocialPost read(UserContext by, String post) {
        return Serialize.parse(by.getByPath(post).join().get(), SocialPost::fromCbor, by.network, by.crypto).join();
    }

    /** The path of the post with those words in the open feed. */
    static String linkOf(WebDriver d, String words) {
        return "/" + String.valueOf(d.script("return window.__feed.data.find(e => e.name === arguments[0]).link;", words)).replaceFirst("^/", "");
    }

    static void signIn(WebDriver d, String url, String user) {
        d.navigate(url + "/");
        d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
        Page.login(d, user, PASSWORD);
    }

    static void openFeed(WebDriver d) {
        Page.gotoView(d, "Newsfeed", "addNewPost", "__feed");
        try {
            d.waitForScript("the feed", "!window.__feed.buildingFeed && !!document.querySelector('#feed')", 120_000);
        } catch (RuntimeException neverBuilt) {
            System.out.println("  the feed never built, the page showing: " + d.script(
                    "return JSON.stringify([...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.textContent.trim()))"));
            throw neverBuilt;
        }
    }

    /** Presses Refresh, with an update that fails with those errors, one at a time, and then gives the feed as the server has it. */
    static void refresh(WebDriver d, String... errors) {
        d.waitForScript("the last refresh to end", "! document.querySelector('[aria-label=Refresh]').disabled", 60_000);
        d.script("const errors = arguments[0].split('|'), context = window.__feed.context;"
                + " window.__feed.socialFeed.update = () => { if (errors.length == 0) return context.getSocialFeed();"
                + "   const said = errors.shift(), f = peergos.shared.util.Futures.incomplete();"
                + "   f.completeExceptionally({detailMessage: said, getMessage: () => said, toString: () => said}); return f; };"
                + " document.querySelector('[aria-label=Refresh]').click(); return 1;", String.join("|", errors));
    }

    static String feedText(WebDriver d) {
        return String.valueOf(d.script("const f = document.querySelector('#feed'); return f ? f.textContent : ''"));
    }

    static void post(WebDriver d, String text, boolean toFriends) {
        d.script("[...document.querySelectorAll('button')].find(b => b.textContent.trim() === 'New Post').click(); return 1;");
        composer(d, text, toFriends);
        d.waitForScript("the post", "document.querySelector('#feed').textContent.includes(" + js(text) + ")", 60_000);
    }

    static void composer(WebDriver d, String text, boolean toFriends) {
        d.waitForScript("the composer", "!!document.querySelector('#social-post-text')", 30_000);
        d.script("const t = document.querySelector('#social-post-text'); t.value = arguments[0];"
                + " t.dispatchEvent(new Event('input', {bubbles: true}));"
                + " if (arguments[1] && document.querySelector('#friends-option')) document.querySelector('#friends-option').click(); return 1;", text, toFriends);
        // the composer's own button: every prompt in the app shares this id, and one of those
        // mounted elsewhere would be the button waited on and clicked instead
        String button = "document.querySelector('.social-post #prompt-button-id')";
        d.waitForScript("posting allowed", "!" + button + ".disabled", 10_000);
        // a post that fails says so in a toast that has faded long before a timeout here, so keep
        // every toast from the click on
        d.script("window.__toastsSeen = []; if (window.__toastWatch) window.__toastWatch.disconnect();"
                + " window.__toastWatch = new MutationObserver(() => document.querySelectorAll('.Vue-Toastification__toast').forEach(t => {"
                + "   const x = t.textContent.trim(); if (x && ! window.__toastsSeen.includes(x)) window.__toastsSeen.push(x); }));"
                + " window.__toastWatch.observe(document.body, {childList: true, subtree: true, characterData: true}); return 1;");
        // and count the composer's own steps, so a post that never closes can say whether the
        // click reached it at all, and whether it asked to be closed
        d.script("const feed = " + Page.VUE + ".of(document.querySelector('.newsfeed-view')), q = [feed]; let p = null;"
                + " while (q.length && ! p) { const c = q.shift(); if (typeof c.submitPost === 'function') p = c; else q.push(..." + Page.VUE + ".children(c)); }"
                + " window.__postCalls = {submit: 0, close: 0, errors: []};"
                + " if (p) { const s = p.submitPost, c = p.closeSocialPostForm;"
                + "   p.submitPost = function() { window.__postCalls.submit++; return s.apply(this, arguments); };"
                + "   p.closeSocialPostForm = function() { window.__postCalls.close++; return c.apply(this, arguments); }; }"
                + " window.addEventListener('error', e => window.__postCalls.errors.push(String(e.message)));"
                + " window.addEventListener('unhandledrejection', e => window.__postCalls.errors.push('rejected: ' + String(e.reason)));"
                + " return !! p;");
        d.script(button + ".click(); return 1;");
        // saving a post is a write and a share, which a busy runner can take over a minute over
        try {
            d.waitForScript("the composer closed", "!document.querySelector('#social-post-text')", 120_000);
        } catch (RuntimeException neverClosed) {
            sayWhereThePostIs(d);
            throw neverClosed;
        }
    }

    /** Sends what the open composer holds with every request the page makes going to a port
     *  nothing listens on, which fails the way an unreachable server does, then closes it. */
    static void failsOffline(WebDriver d, String what) {
        d.script("document.querySelectorAll('.Vue-Toastification__close-button').forEach(b => b.click()); return 1;");
        d.waitForScript("no toasts left", "!document.querySelector('.Vue-Toastification__toast')", 10_000);
        d.script("const t = document.querySelector('#social-post-text'); t.value = 'Sent offline';"
                + " t.dispatchEvent(new Event('input', {bubbles: true}));"
                + " const files = document.querySelector('.social-post__files'); window.__attached = files ? files.textContent : ''; return 1;");
        d.waitForScript("posting allowed", "!document.querySelector('.social-post #prompt-button-id').disabled", 30_000);
        d.script("if (! window.__online) { const open = window.__online = XMLHttpRequest.prototype.open;"
                + "   XMLHttpRequest.prototype.open = function(method, u, ...rest) {"
                + "     if (window.__offline) u = 'http://127.0.0.1:1/' + String(u).replace(/^https?:\\/\\/[^/]+\\//, '').replace(/^\\//, '');"
                + "     return open.call(this, method, u, ...rest); }; }"
                + " window.__offline = true; document.querySelector('.social-post #prompt-button-id').click(); return 1;");
        try {
            d.waitForScript(what + ", sent offline, to say so and give the composer back",
                    "!!document.querySelector('.Vue-Toastification__toast--error')"
                            + " && !document.querySelector('.social-post #prompt-button-id').disabled"
                            + " && ![...document.querySelectorAll('.Vue-Toastification__toast')].some(t => t.textContent.includes('feed-offline.bin'))"
                            // still attached, to send again
                            + " && (document.querySelector('.social-post__files') ? document.querySelector('.social-post__files').textContent : '') === window.__attached", 60_000);
        } finally {
            d.script("window.__offline = false; return 1;");
        }
        d.script("[...document.querySelectorAll('.social-post button')].find(b => b.textContent.trim() === 'Cancel').click(); return 1;");
        d.waitForScript("the composer closed", "!document.querySelector('#social-post-text')", 10_000);
    }

    /** A post is the write, then the share with the chosen group, then the composer closing,
     *  and a bare timeout names none of them - so say whether it is still busy, which groups
     *  it could share with and what the page has shown. Once the post is done the composer is
     *  gone from the feed and only its dialog stays, for as long as it takes to fade out. */
    static void sayWhereThePostIs(WebDriver d) {
        try {
            System.out.println("  the composer: " + d.script("const feed = " + Page.VUE + ".of(document.querySelector('.newsfeed-view')), q = [feed]; let p = null;"
                    + " while (q.length && ! p) { const c = q.shift(); if (typeof c.submitPost === 'function') p = c; else q.push(..." + Page.VUE + ".children(c)); }"
                    + " const text = document.querySelector('#social-post-text'), dialog = text && text.closest('.pg-dialog__mask');"
                    + " return JSON.stringify({open: !! p, posting: p && p.isPosting, spinner: p && p.showSpinner, shareWith: p && p.shareWith,"
                    + "   dialog: dialog && dialog.className, groups: Object.keys(feed.$store.state.socialData.groupsNameToUid),"
                    + "   friends: feed.$store.state.socialData.friends, text: p && p.post,"
                    + "   toastsSinceThePost: window.__toastsSeen || [],"
                    + "   calls: window.__postCalls,"
                    + "   toasts: [...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.textContent.trim())});"));
        } catch (RuntimeException e) {
            System.out.println("  the composer could not be read: " + e.getMessage());
        }
    }

    /** Clicks the control with that label in the part of the feed holding the given text. */
    static void clickNear(WebDriver d, String text, String label) {
        d.script("let n = [...document.querySelectorAll('.post-content')].find(p => p.textContent.includes(arguments[0]));"
                + " const hit = el => [...el.querySelectorAll('i, button')].find(b => b.textContent.trim() === arguments[1]);"
                + " while (n && ! hit(n)) n = n.parentElement;"
                + " hit(n).click(); return 1;", text, label);
    }

    /** A mouse click at the row's end, in its padding and away from its word: the old menu put its
     *  handler on a link around the word, so such a click did nothing. */
    static void menuItem(WebDriver d, String label) {
        List<?> at = (List<?>) d.script("const li = [...document.querySelectorAll('#editMenu li')].find(e => e.textContent.trim() === arguments[0]);"
                + " li.scrollIntoView({block: 'nearest'}); const r = li.getBoundingClientRect(), word = document.createRange();"
                + " word.selectNodeContents(li);"
                + " if (r.right - 4 <= word.getBoundingClientRect().right) throw new Error('no room beside ' + arguments[0]);"
                + " return [r.right - 4, r.top + r.height / 2];", label);
        d.performActions(List.of(Map.of("type", "pointer", "id", "mouse", "parameters", Map.of("pointerType", "mouse"),
                "actions", List.of(
                        Map.of("type", "pointerMove", "origin", "viewport", "duration", 0,
                                "x", Math.round(((Number) at.get(0)).doubleValue()), "y", Math.round(((Number) at.get(1)).doubleValue())),
                        Map.of("type", "pointerDown", "button", 0),
                        Map.of("type", "pointerUp", "button", 0)))));
    }

    static void openPostMenu(WebDriver d, String text) {
        d.script("let n = [...document.querySelectorAll('.post-content')].find(p => p.textContent.includes(arguments[0]));"
                + " const hit = el => el.querySelector('.fa-ellipsis-h, .feed-post__more');"
                + " while (n && ! hit(n)) n = n.parentElement;"
                + " hit(n).click(); return 1;", text);
        d.waitForScript("the post's menu", "!!document.querySelector('#editMenu')", 10_000);
    }
}
