/* The sidebar as an account arranges it, in .apps/launcher/data/sidebar.json beside shortcuts.json:
 *   {"version": 1, "order": ["Launcher", "Drive", "app:notes", ...], "hidden": ["Sync"]}
 * order: every entry the account has placed - a view by its name, an installed app as "app:" and its
 * name. hidden: the views taken off. A view that neither names is one a later release added, and
 * shows after the view it follows by default. Names this version doesn't know are kept as they are. */
const launcherMixin = require("../launcher/index.js");
const offlineMixin = require("../offline/index.js");
const i18n = require("../../i18n/index.js");

const FILE = "sidebar.json", VERSION = 1, APP = "app:", FIXED = "Launcher";
// the views in their usual order, each with its label and its glyph
const VIEWS = {
    Launcher: {label: "APPNAV.LAUNCHER", icon: "launcher"},
    Drive: {label: "APPNAV.DRIVE", icon: "folder"},
    SharedWith: {label: "APPNAV.SHAREDWITH", icon: "shared"},
    Sync: {label: "APPNAV.SYNC", icon: "sync"},
    Mount: {label: "APPNAV.MOUNT", icon: "drive"},
    NewsFeed: {label: "APPNAV.NEWSFEED", icon: "news"},
    Social: {label: "APPNAV.SOCIAL", icon: "social"},
    Calendar: {label: "APPNAV.CAL", icon: "calendar"},
    AddressBook: {label: "APPNAV.ADDRESSBOOK", icon: "address-book"},
    // last, above the storage line that says how much it holds
    Trash: {label: "APPNAV.TRASH", icon: "trash"},
};
const NAMES = Object.keys(VIEWS);

// what a list in the file may hold: names, each once
const strings = list => Array.isArray(list) ? Array.from(new Set(list.filter(x => typeof x === "string"))).slice(0, 500) : [];

// the saved order, with each view it doesn't name put after the one it follows by default
function placed(order) {
    const all = order.slice();
    NAMES.forEach((view, i) => {
        if (! all.includes(view))
            all.splice(i == 0 ? 0 : all.indexOf(NAMES[i - 1]) + 1, 0, view);
    });
    return all;
}

// one change, made to what is saved now rather than to what this page last read
function change(layout, op) {
    let order = layout.order, hidden = layout.hidden;
    if (op.move != null) {
        order = placed(order).filter(id => id != op.move);
        const at = op.before == null ? -1 : order.indexOf(op.before);
        order.splice(at < 0 ? order.length : at, 0, op.move);
    }
    if (op.hide != null && op.hide != FIXED && ! hidden.includes(op.hide))
        hidden = hidden.concat(op.hide);
    if (op.show != null)
        hidden = hidden.filter(id => id != op.show);
    if (op.add != null && ! order.includes(APP + op.add))
        order = placed(order).concat(APP + op.add);
    if (op.remove != null)
        order = order.filter(id => id != APP + op.remove);
    return {version: layout.version, order: order, hidden: hidden};
}

const read = map => ({version: map.get("version"), order: strings(map.get("order")), hidden: strings(map.get("hidden"))});

// the file as it was last read or written, and the changes that are shown and not yet saved, one saved after another
let saved = {order: [], hidden: []}, unsaved = [], saving = Promise.resolve();
// written by a later version in a way this one can't follow: the usual sidebar, and no change to it
const newer = () => saved.version > VERSION;
const shown = () => newer() ? {order: [], hidden: []} : unsaved.reduce(change, saved);
// why a change is not kept, said once however many changes it ends
function refuse(vm) {
    const why = newer() ? "APPNAV.EDIT.NEWER" : "APPNAV.EDIT.UNSAVED";
    vm.$toast.error(vm.translate(why), {id: why});
}

module.exports = {
    VIEWS, APP, FIXED,
    mixins: [launcherMixin, offlineMixin, i18n],
    methods: {
        // the entries to show: the placed ones that are views not taken off, or apps that are installed and open from the grid
        sidebarEntries() {
            const layout = this.$store.state.sidebar;
            const apps = this.$store.state.sandboxedApps.appsInstalled;
            return placed(layout.order).filter(id => id.startsWith(APP)
                ? apps.some(a => a.launchable && a.name == id.substring(APP.length))
                : NAMES.includes(id) && (id == FIXED || ! layout.hidden.includes(id)));
        },
        // unread (offline, say), the sidebar is the usual one, and nothing is written
        loadSidebar(launcher) {
            return this.loadJsonMapFile(launcher, FILE).thenApply(map => {
                saved = read(map);
            }).exceptionally(t => null).thenApply(() => this.$store.commit("SET_SIDEBAR_LAYOUT", shown()));
        },
        /* Shown at once, then saved: read again, changed and written, so a change made on another
           device since this page loaded is kept. If it can't be saved the sidebar goes back. */
        changeSidebar(op) {
            const that = this;
            if (newer())
                return refuse(this);
            unsaved.push(op);
            this.$store.commit("SET_SIDEBAR_LAYOUT", shown());
            saving = saving.then(() => new Promise(done => {
                const end = () => {
                    unsaved.shift();
                    that.$store.commit("SET_SIDEBAR_LAYOUT", shown());
                    done();
                };
                const failed = t => {
                    console.log("sidebar not saved: " + t);
                    that.noteOffline(t);
                    refuse(that);
                    end();
                    return null;
                };
                peergos.shared.user.App.init(that.$store.state.context, "launcher").thenApply(launcher => {
                    that.loadJsonMapFile(launcher, FILE).thenApply(map => {
                        saved = read(map);
                        if (newer())
                            return failed("a newer version wrote it");
                        const next = change(saved, op);
                        map.set("version", VERSION);
                        map.set("order", next.order);
                        map.set("hidden", next.hidden);
                        that.updateJsonMapFile(launcher, FILE, map).thenApply(() => {
                            saved = next;
                            end();
                        }).exceptionally(failed);
                    }).exceptionally(failed);
                }).exceptionally(failed);
            }));
        },
    },
};
