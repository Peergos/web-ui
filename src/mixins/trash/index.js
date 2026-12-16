// The trash: what Drive deletes goes to <user>/.trash, and is deleted for good from there, by hand or
// once it has been there longer than the user's setting:
//   <user>/.trash/<id>             what was deleted, under a name of its own so nothing clashes
//   <user>/.trash/<id>.json        {"name", "folder", "deleted", "size"}: what it was called, where it was,
//                                  when it went (UTC) and its size, which a folder only gets once counted
//   <user>/.trash/settings.json    {"days"}
// A record per item, so two devices trashing at once never write the same file. The record goes before
// the move, and one whose item has not arrived a day later is deleted with the rest.
const callbacks = require("../callbacks/index.js");
const downloader = require("../downloader/index.js");
const uriDecoder = require("../uridecoder/index.js");

const TRASH = ".trash";
const SETTINGS = "settings.json";
const ITEM = /^[0-9a-f]{32}$/;
const RECORD = /^[0-9a-f]{32}\.json$/;
const DAY = 24 * 60 * 60 * 1000;
// when this page last cleared out the trash, and the clear out under way, which a second one waits for
let lastPurge = 0;
let purging = null;
// the folder sizes being counted, by item, which a second count waits for
const sizing = new Map();
// the latest reading of the trash, so an older one finishing late doesn't show on the storage line
let trashReading = 0;

module.exports = {
    mixins: [downloader, uriDecoder],
    data: function() {
        return {
            TRASH_DEFAULT_DAYS: 30,
            TRASH_DAY_CHOICES: [7, 30, 90, 365],
        };
    },
    methods: {
        trashFailed: function(t) {
            let message = t != null && t.getMessage != null && t.getMessage() != null ? t.getMessage() : "" + t;
            try {
                // the server's message is url encoded, a + for each space
                message = this.uriDecode(message);
            } catch (e) {}
            this.$toast.error(this.translate("TRASH.ERROR").replace("$MESSAGE", () => message), {timeout: false});
        },
        trashCall: function(future) {
            return new Promise((resolve, reject) => {
                future.thenApply(res => resolve(res)).exceptionally(t => {
                    reject(t);
                    return null;
                });
            });
        },
        // Only what is ours goes to our trash: a friend's folder or a link's has no trash of ours to keep it.
        canTrash: function(dir) {
            return dir != null && ! this.$store.state.isSecretLink && dir.getOwnerName() == this.context.username;
        },
        trashPath: function(parts) {
            return peergos.client.PathUtils.directoryToPath([this.context.username, TRASH].concat(parts || []));
        },
        getTrashFolder: async function(create) {
            if (! create) {
                let opt = await this.trashCall(this.context.getByPath(this.context.username + "/" + TRASH));
                return opt.isPresent() ? opt.get() : null;
            }
            let root = (await this.trashCall(this.context.getByPath(this.context.username))).get();
            let mirrorBatId = await this.$store.dispatch('updateMirrorBatId');
            return await this.trashCall(root.getOrMkdirs(peergos.client.PathUtils.directoryToPath([TRASH]),
                this.context.network, true, mirrorBatId, this.context.crypto));
        },
        newTrashId: function() {
            return Array.from(crypto.getRandomValues(new Uint8Array(16)), b => b.toString(16).padStart(2, "0")).join("");
        },
        writeTrashFile: async function(trash, name, json) {
            let bytes = convertToByteArray(new TextEncoder().encode(JSON.stringify(json)));
            return await this.trashCall(trash.uploadOrReplaceFile(name, new peergos.shared.user.fs.AsyncReader.build(bytes),
                0, bytes.length, this.context.network, this.context.crypto, x => {}));
        },
        readTrashFile: async function(file) {
            let props = file.getFileProperties();
            let size = this.getFileSize(props);
            let reader = await this.trashCall(file.getInputStream(this.context.network, this.context.crypto,
                props.sizeHigh(), props.sizeLow(), x => {}));
            let data = convertToByteArray(new Int8Array(size));
            let read = 0;
            while (read < size)
                read += await this.trashCall(reader.readIntoArray(data, read, size - read));
            // one that has been damaged says nothing, rather than stopping the rest
            try {
                let json = JSON.parse(new TextDecoder().decode(new Uint8Array(data)));
                return json != null && typeof json == "object" ? json : {};
            } catch (e) {
                return {};
            }
        },
        // folder: the path of the folder it is in, as Drive has it
        moveToTrash: async function(file, parent, folder) {
            let trash = (await this.getTrashFolder(false)) || (await this.getTrashFolder(true));
            let id = this.newTrashId();
            let record = {
                name: file.getName(),
                folder: "/" + folder.join("/"),
                deleted: new Date().toISOString(),
                size: file.isDirectory() ? null : this.getFileSize(file.getFileProperties()),
            };
            trash = await this.writeTrashFile(trash, id + ".json", record);
            await this.trashCall(file.moveToTrash(trash, parent, peergos.client.PathUtils.toPath(folder, file.getName()), id, this.context));
            return id;
        },
        // The default only when there is no setting: one that can't be read fails, so nothing expires early
        getTrashDays: async function(trash) {
            let children = await this.trashCall(trash.getChildren(this.context.crypto.hasher, this.context.network));
            let settings = children.toArray([]).find(f => f.getName() == SETTINGS);
            if (settings == null)
                return this.TRASH_DEFAULT_DAYS;
            let days = (await this.readTrashFile(settings)).days;
            if (! Number.isInteger(days) || days <= 0)
                throw new Error("The trash setting is not a number of days: " + days);
            return days;
        },
        setTrashDays: async function(days) {
            await this.writeTrashFile(await this.getTrashFolder(true), SETTINGS, {days: days});
        },
        // Everything in the trash, newest first. A record without its item is an orphan once it is a day old: before
        // then the item may still be on its way from another device. One that can't be read now waits too.
        listTrash: async function() {
            let trash = await this.getTrashFolder(false);
            if (trash == null)
                return {trash: null, entries: [], orphans: []};
            let children = (await this.trashCall(trash.getChildren(this.context.crypto.hasher, this.context.network))).toArray([]);
            let records = new Map(children.filter(f => RECORD.test(f.getName())).map(f => [f.getName().slice(0, -5), f]));
            let entries = await Promise.all(children.filter(f => ITEM.test(f.getName())).map(async item => {
                let id = item.getName();
                let recordFile = records.get(id);
                records.delete(id);
                let record = {}, unread = false;
                if (recordFile != null) {
                    try {
                        record = await this.readTrashFile(recordFile);
                    } catch (e) {
                        unread = true;
                        console.log("unreadable trash record " + id + ": " + e);
                    }
                }
                let deleted = typeof record.deleted == "string" ? new Date(record.deleted) : null;
                return {
                    id: id,
                    file: item,
                    record: recordFile,
                    name: typeof record.name == "string" ? record.name : id,
                    folder: typeof record.folder == "string" ? record.folder : "/" + this.context.username,
                    deleted: deleted != null && ! isNaN(deleted) ? deleted : null,
                    size: typeof record.size == "number" ? record.size : null,
                    // a record that can't be read now is neither written over nor expired by
                    unread: unread,
                };
            }));
            entries.sort((a, b) => (b.deleted || 0) - (a.deleted || 0));
            let orphans = [];
            for (const recordFile of records.values()) {
                try {
                    // one without a date has nothing on its way
                    if (! (Date.now() - new Date((await this.readTrashFile(recordFile)).deleted).getTime() < DAY))
                        orphans.push(recordFile);
                } catch (e) {}
            }
            return {trash: trash, entries: entries, orphans: orphans};
        },
        bytesIn: function(entries) {
            return entries.reduce((sum, e) => sum + (e.size || 0), 0);
        },
        // what has been in the trash longer than days
        expiredIn: function(entries, days) {
            let now = Date.now();
            return entries.filter(e => e.deleted != null && now - e.deleted.getTime() > days * DAY);
        },
        // A folder's size is counted here, once it is in the trash, so that moving it there stays quick
        countTrashSizes: async function(entries) {
            for (const entry of entries.filter(e => e.size == null && e.record != null && ! e.unread)) {
                let counting = sizing.get(entry.id);
                if (counting == null) {
                    counting = this.countTrashSize(entry).finally(() => sizing.delete(entry.id));
                    sizing.set(entry.id, counting);
                }
                try {
                    entry.size = await counting;
                } catch (t) {
                    console.log("Counting a folder in the trash failed: " + t);
                }
            }
        },
        // into its record, unless it has left the trash meanwhile
        countTrashSize: async function(entry) {
            let counted = await this.trashCall(this.calculateTotalSize(entry.file, "/" + this.context.username + "/" + TRASH + "/"));
            let trash = await this.getTrashFolder(false);
            if (trash != null && await this.trashCall(trash.hasChild(entry.id, this.context.crypto.hasher, this.context.network)))
                await this.writeTrashFile(trash, entry.id + ".json", {name: entry.name, folder: entry.folder,
                    deleted: entry.deleted != null ? entry.deleted.toISOString() : null, size: counted.actualSize});
            return counted.actualSize;
        },
        // What the storage line will show from this reading of the trash, while it is the latest
        trashBytesShower: function() {
            let reading = ++trashReading;
            return entries => {
                if (reading == trashReading)
                    this.$store.commit("SET_TRASH_BYTES", this.bytesIn(entries));
            };
        },
        // Deletes for good, in one commit: the items with their records, and any records given on their own
        deleteFromTrash: async function(trash, entries, orphans) {
            let files = entries.flatMap(e => e.record != null ? [e.file, e.record] : [e.file]).concat(orphans || []);
            if (files.length == 0)
                return;
            await this.trashCall(peergos.shared.user.fs.FileWrapper.deleteChildren(trash, peergos.client.JsUtil.asList(files),
                this.trashPath(), this.context));
        },
        // Back where it was, under its own name unless that is taken now. A folder that has gone since is made again.
        restoreFromTrash: async function(trash, entry) {
            // a record not read for the list says where it goes
            if (entry.unread) {
                let record = await this.readTrashFile(entry.record);
                entry = Object.assign({}, entry, {
                    name: typeof record.name == "string" ? record.name : entry.name,
                    folder: typeof record.folder == "string" ? record.folder : entry.folder,
                });
            }
            let parts = entry.folder.split("/").filter(n => n.length > 0);
            if (parts[0] != this.context.username)
                parts = [this.context.username];
            let root = (await this.trashCall(this.context.getByPath(this.context.username))).get();
            let mirrorBatId = await this.$store.dispatch('updateMirrorBatId');
            let target = parts.length == 1 ? root :
                await this.trashCall(root.getOrMkdirs(peergos.client.PathUtils.directoryToPath(parts.slice(1)),
                    this.context.network, false, mirrorBatId, this.context.crypto));
            let taken = new Set((await this.trashCall(target.getChildren(this.context.crypto.hasher, this.context.network)))
                .toArray([]).map(f => f.getName()));
            let name = this.freeName(entry.name, entry.file.isDirectory(), taken);
            await this.trashCall(entry.file.moveToAs(target, trash, this.trashPath([entry.id]), name, this.context,
                callbacks.supplier(() => peergos.shared.util.Futures.of(true))));
            // a record that has gone meanwhile doesn't undo the restore: one left behind goes as an orphan
            if (entry.record != null)
                await this.deleteFromTrash(trash, [], [entry.record])
                    .catch(t => console.log("Deleting a restored item's trash record failed: " + t));
            return parts.concat([name]);
        },
        // Undo of a move to the trash: each item goes back as Restore puts it. The trash is read again for each,
        // as a restore changes it, and one that has left it meanwhile is passed over. Says where they went.
        restoreTrashed: async function(ids) {
            let paths = [];
            for (const id of ids) {
                let trash = await this.getTrashFolder(false);
                let children = (await this.trashCall(trash.getChildren(this.context.crypto.hasher, this.context.network))).toArray([]);
                let file = children.find(f => f.getName() == id), record = children.find(f => f.getName() == id + ".json");
                if (file != null && record != null)
                    paths.push(await this.restoreFromTrash(trash, {id: id, file: file, record: record, name: id,
                        folder: "/" + this.context.username, unread: true}));
            }
            return paths;
        },
        // path: as restoreFromTrash gives it
        toastRestored: function(path) {
            let name = path[path.length - 1], folder = "/" + path.slice(0, -1).join("/");
            this.$toast(this.translate("TRASH.RESTORED").replace(/\$NAME|\$FOLDER/g, m => m == "$NAME" ? name : folder));
        },
        // "report.pdf", then "report (1).pdf", "report (2).pdf" and so on
        freeName: function(name, isDirectory, taken) {
            if (! taken.has(name))
                return name;
            let dot = isDirectory ? -1 : name.lastIndexOf(".");
            let stem = dot > 0 ? name.slice(0, dot) : name;
            let ext = dot > 0 ? name.slice(dot) : "";
            for (let i = 1; ; i++) {
                let candidate = stem + " (" + i + ")" + ext;
                if (! taken.has(candidate))
                    return candidate;
            }
        },
        // When Drive opens, at most once an hour after one that worked. Nothing waits for it, and a failure only
        // means it is tried again next time.
        purgeTrashInBackground: function() {
            if (this.$store.state.isSecretLink || this.$store.state.offline || Date.now() - lastPurge < 60 * 60 * 1000)
                return;
            this.refreshTrashBytes(this.purgeTrash().then(listing => {
                lastPurge = Date.now();
                if (listing.purged)
                    this.$store.dispatch("updateUsage");
                return listing;
            }));
        },
        // What the trash holds, for the storage line: what is known at once, then what counting its folders finds
        refreshTrashBytes: function(listed) {
            let show = this.trashBytesShower();
            (listed || this.listTrash()).then(async listing => {
                show(listing.entries);
                await this.countTrashSizes(listing.entries);
                show(listing.entries);
            }).catch(t => console.log("Reading the trash failed: " + t));
        },
        // Deletes what has been in the trash longer than the setting allows, and what is left of failed moves.
        // Says what is left. One at a time: two would delete the same folders.
        purgeTrash: function() {
            if (purging == null)
                purging = this.purgeTrashNow().finally(() => { purging = null; });
            return purging;
        },
        purgeTrashNow: async function() {
            let listing = await this.listTrash();
            if (listing.trash == null)
                return listing;
            let days;
            try {
                days = await this.getTrashDays(listing.trash);
            } catch (e) {
                console.log("Nothing expires from the trash this time: " + e);
                return listing;
            }
            // an item whose record has gone, or has no date, gets a new one, or it would never expire
            let undated = listing.entries.filter(e => ! e.unread && (e.record == null || e.deleted == null));
            for (const entry of undated)
                await this.writeTrashFile(listing.trash, entry.id + ".json",
                    {name: entry.name, folder: entry.folder, deleted: new Date().toISOString(), size: entry.size});
            let expired = this.expiredIn(listing.entries, days);
            let purged = expired.length > 0 || listing.orphans.length > 0;
            if (purged)
                await this.deleteFromTrash(listing.trash, expired, listing.orphans);
            if (! purged && undated.length == 0)
                return listing;
            let after = await this.listTrash();
            after.purged = purged;
            return after;
        },
    },
};
