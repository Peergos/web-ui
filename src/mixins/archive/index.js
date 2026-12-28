// Browsing into a zip archive from the drive view.
//
// An archive is not a real directory, so this is a mode of the drive rather than a new kind of
// file: the drive path is allowed to descend into a file whose mime type is application/zip, and
// its entries are rendered through the same table by presenting the same duck typed shape that
// buildCapWrapper produces. Because the archive is identified by its path, the breadcrumb, the
// url and the back button keep working exactly as they do for directories.
//
// Listing an archive of any size costs a read of its tail; opening one entry costs a seek and a
// read of only that entry. See peergos.shared.user.fs.archive.ZipReader.

const ProgressBar = require("../../components/drive/ProgressBar.vue");
const storage = require("../storage/index.js");
const transfers = require("../transfers/index.js");

const ZIP_MIMETYPE = "application/zip";

// An archive records no mime type for its entries, and reading the first bytes of each one to
// sniff it would cost a request per row, so the icon and the download type come from the name.
const MIMETYPE_BY_EXTENSION = {
    png: "image/png", jpg: "image/jpg", jpeg: "image/jpg", gif: "image/gif", bmp: "image/bmp",
    webp: "image/webp", svg: "image/svg+xml", ico: "image/x-icon", tif: "image/tiff",
    tiff: "image/tiff", heic: "image/heic", avif: "image/avif",
    mp4: "video/mp4", webm: "video/webm", mov: "video/quicktime", avi: "video/x-msvideo",
    mkv: "video/x-matroska", mpg: "video/mpeg", mpeg: "video/mpeg",
    mp3: "audio/mpeg", ogg: "audio/ogg", oga: "audio/ogg", wav: "audio/wav", flac: "audio/flac",
    m4a: "audio/mp4", opus: "audio/opus",
    pdf: "application/pdf", zip: "application/zip", gz: "application/x-gzip",
    tar: "application/x-tar", rar: "application/x-rar-compressed", "7z": "application/x-7z-compressed",
    doc: "application/msword",
    docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    xls: "application/vnd.ms-excel",
    xlsx: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    ppt: "application/vnd.ms-powerpoint",
    pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    odt: "application/vnd.oasis.opendocument.text",
    ods: "application/vnd.oasis.opendocument.spreadsheet",
    odp: "application/vnd.oasis.opendocument.presentation",
    txt: "text/plain", md: "text/x-markdown", log: "text/plain", csv: "text/csv",
    html: "text/html", htm: "text/html", css: "text/css", js: "text/javascript",
    json: "application/json", xml: "text/xml", yaml: "text/yaml", yml: "text/yaml",
    java: "text/x-java", py: "text/x-python", c: "text/x-c", h: "text/x-c", sh: "text/x-sh"
};

module.exports = {
    data() {
        return {
            // {reader, path: the archive's drive path, entry: the path within it, stamp, file}
            archive: null
        };
    },

    methods: {
        isArchiveFile(props) {
            return ! props.isDirectory && props.mimeType == ZIP_MIMETYPE;
        },

        archiveMimeType(name) {
            const dot = name.lastIndexOf(".");
            if (dot < 0)
                return "application/octet-stream";
            const mimeType = MIMETYPE_BY_EXTENSION[name.substring(dot + 1).toLowerCase()];
            return mimeType == null ? "application/octet-stream" : mimeType;
        },

        leaveArchive() {
            this.archive = null;
        },

        /** Enter, or move within, an archive, and list what is at entryPath.
         */
        openArchiveAt(file, filePath, entryPath, selectedFilename, callback) {
            const that = this, from = this.getPath;
            const props = file.getFileProperties();
            // the index is only valid for this version of the file
            const stamp = this.getFileSize(props) + "@" + props.modified.toString();
            const current = this.archive;
            if (current != null && current.path == filePath && current.stamp == stamp) {
                this.archive = {reader: current.reader, path: filePath, entry: entryPath, stamp: stamp, file: file};
                this.showArchiveEntries(selectedFilename, callback);
                return;
            }
            this.showSpinner = true;
            peergos.shared.user.fs.archive.ZipReader.openJS(file, this.context.network, this.context.crypto)
                .thenApply(function(reader) {
                    if (that.movedOnFrom(from, callback))
                        return;
                    that.archive = {reader: reader, path: filePath, entry: entryPath, stamp: stamp, file: file};
                    that.showArchiveEntries(selectedFilename, callback);
                }).exceptionally(function(throwable) {
                    if (that.movedOnFrom(from, callback))
                        return null;
                    that.archive = null;
                    that.showSpinner = false;
                    that.$toast.error(that.translate("DRIVE.ARCHIVE.UNREADABLE") + " " + throwable.getMessage());
                    that.changePath(that.archiveParentPath(filePath));
                    that.updateCurrentDirectory(selectedFilename, callback);
                    return null;
                });
        },

        showArchiveEntries(selectedFilename, callback) {
            const that = this;
            const archive = this.archive;
            let entries;
            try {
                entries = archive.reader.listDirectoryJS(archive.entry);
            } catch (err) {
                this.showSpinner = false;
                this.$toast.error(this.translate("DRIVE.MISSING.FOLDER"));
                this.changePath(this.archiveParentPath(this.getPath));
                this.updateCurrentDirectory(selectedFilename, callback);
                return;
            }
            this.files = entries.map(function(entry) {
                return that.buildArchiveEntry(archive, entry);
            });
            this.showSpinner = false;
            this.opening = false;
            this.selectedFiles = selectedFilename == null ?
                [] :
                this.files.filter(function(f) { return f.getName() == selectedFilename; });
            if (callback != null)
                callback();
        },

        /** A drive path that resolves to nothing may still point inside an archive, so try
         *  successively shorter prefixes until one exists: if it is a zip file, the rest of the
         *  path is a path within it.
         */
        findArchive(candidate, remainder, onFound, onMissing) {
            const that = this;
            const index = candidate.lastIndexOf("/");
            if (index <= 0) { // no component left that could be a file
                onMissing();
                return;
            }
            this.context.getByPath(candidate).thenApply(function(fileOpt) {
                if (fileOpt.isPresent()) {
                    if (that.isArchiveFile(fileOpt.get().getFileProperties()))
                        onFound(fileOpt.get(), candidate, remainder);
                    else // a directory, or a file that isn't an archive: the path is simply wrong
                        onMissing();
                    return null;
                }
                const name = candidate.substring(index + 1);
                that.findArchive(candidate.substring(0, index),
                                 remainder.length == 0 ? name : name + "/" + remainder,
                                 onFound, onMissing);
                return null;
            }).exceptionally(function(throwable) {
                onMissing();
                return null;
            });
        },

        archiveParentPath(path) {
            if (path.endsWith("/"))
                path = path.substring(0, path.length - 1);
            const index = path.lastIndexOf("/");
            return index < 0 ? "/" : path.substring(0, index);
        },

        /** The same shape the drive table expects of a file, over a zip entry.
         */
        buildArchiveEntry(archive, entry) {
            const that = this;
            const name = entry.getName();
            const isDir = entry.isDirectory;
            const size = entry.getSize();
            const mimeType = isDir ? "" : this.archiveMimeType(name);
            const type = peergos.shared.user.fs.FileProperties.getType(mimeType, isDir);
            const childCount = isDir ? archive.reader.listDirectoryJS(entry.path).length : 0;
            return {
                isWrapper: false,
                isArchiveEntry: true,
                entry: entry,
                // an entry has no capability of its own, so a download names the archive's
                archiveFile: archive.file,
                thumbnail: null,
                directChildrenCount: childCount,
                props: {
                    name: name,
                    isDirectory: isDir,
                    isHidden: false,
                    modified: entry.modified,
                    created: entry.modified,
                    thumbnail: {ref: null},
                    mimeType: mimeType,
                    // an entry is not a peergos file, so it has no hash of its own to be an etag
                    treeHash: {isPresent: function() { return false; }},
                    getType: function() {
                        return type;
                    },
                    sizeLow: function() {
                        return size % 4294967296;
                    },
                    sizeHigh: function() {
                        return Math.floor(size / 4294967296);
                    }
                },
                getFileProperties: function() {
                    return this.props;
                },
                getLatest: function(network) {
                    // an entry only exists in the version of the archive we opened
                    const future = peergos.shared.util.Futures.incomplete();
                    future.complete(this);
                    return future;
                },
                isDirectory: function() {
                    return isDir;
                },
                isWritable: function() {
                    return false;
                },
                getName: function() {
                    return name;
                },
                getBase64Thumbnail: function() {
                    return "";
                },
                getInputStream: function(net, crypto, sizeHigh, sizeLow, progress) {
                    return that.readArchiveEntry(archive, entry, progress);
                },
                getBufferedInputStream: function(net, crypto, sizeHigh, sizeLow, nChunks, progress) {
                    return that.readArchiveEntry(archive, entry, progress);
                },
                getVersionInputStream: function(net, crypto, nChunks, progress) {
                    return that.readArchiveEntry(archive, entry, progress);
                },
                samePointer: function(other) {
                    return other.isArchiveEntry === true && other.entry.path == entry.path;
                },
                name: name
            };
        },

        /** Download a directory inside an archive as a new zip, which is the only way to get a
         *  whole folder out: there is no capability to it to share or copy.
         */
        downloadArchiveFolder() {
            if (this.selectedFiles.length != 1)
                return;
            this.closeMenu();
            const folder = this.selectedFiles[0];
            if (this.reflectArchiveZip([folder.entry.path], folder.getName() + ".zip"))
                return;
            this.downloadArchiveAsZip(this.collectArchiveFiles(folder.entry.path, folder.getName()),
                    folder.getName() + ".zip",
                    this.translate("DRIVE.DOWNLOAD.FOLDER").replace("$NAME", folder.getName()));
        },

        /** The same for a selection, which may mix entries and directories.
         */
        downloadArchiveSelection() {
            const that = this;
            const selectionName = this.archive.file.getName().replace(/\.zip$/i, "") + "-selection.zip";
            if (this.reflectArchiveZip(this.selectedFiles.map(function(f) { return f.entry.path; }), selectionName))
                return;
            const files = [];
            this.selectedFiles.forEach(function(selected) {
                if (selected.isDirectory())
                    files.push.apply(files, that.collectArchiveFiles(selected.entry.path, selected.getName()));
                else
                    files.push({path: "", file: selected});
            });
            this.downloadArchiveAsZip(files, selectionName, this.translate("DRIVE.DOWNLOAD.FOLDERS"));
        },

        /** On android the download manager fetches the zip from the local server itself, so the
         *  server builds it from the archive: a download written by a service worker never reaches
         *  the download manager, which is a separate process.
         */
        reflectArchiveZip(entryPaths, zipFilename) {
            if (! this.isLocalhostAndroid())
                return false;
            const cap = this.archive.file.toLink().substring(1); // without the #
            const paths = entryPaths.map(function(path) {
                return "path=" + encodeURIComponent(path);
            }).join("&");
            const link = document.createElement('a');
            link.type = "application/zip";
            link.href = "http://localhost:" + window.location.port + "/peergos/v0/reflector/entry-zip/" + cap
                    + "?" + paths + "&name=" + encodeURIComponent(zipFilename);
            link.dispatchEvent(new MouseEvent('click'));
            this.selectedFiles = [];
            return true;
        },

        downloadArchiveAsZip(files, zipFilename, title) {
            const that = this;
            if (files.length == 0) {
                this.$toast(this.translate("DRIVE.EMPTY.FOLDER").replace("$NAME", zipFilename));
                return;
            }
            let total = 0;
            files.forEach(function(f) {
                total += that.getFileSize(f.file.getFileProperties());
            });
            const progress = {
                show: true,
                title: title,
                done: 0,
                max: total,
                startTime: Date.now()
            };
            progress.toastId = 'zip-' + zipFilename + '-' + Date.now();
            progress.transfer = transfers.start(progress.toastId, 'download');
            this.$toast({component: ProgressBar, props: progress}, {icon: false, timeout: false, id: progress.toastId, closeButton: false});
            this.zipFiles(zipFilename, files, progress).thenApply(function(res) {
                that.selectedFiles = [];
                return res;
            }).exceptionally(function(throwable) {
                that.$toast.error(throwable.getMessage());
                return null;
            });
        },

        /** Copy an entry, or a whole directory of them, out of the archive into a Peergos folder.
         *
         *  There is no capability to an entry inside an archive, so this is not a copy in the
         *  Peergos sense: every byte is read, decompressed and uploaded again, client side.
         */
        pasteFromArchive(target, clipboard) {
            const that = this;
            const archive = clipboard.archiveCopy.archive;
            const entry = clipboard.archiveCopy.entry;
            const targetPath = target === this.currentDir ?
                    this.getPath :
                    this.getPath + target.getFileProperties().name;

            const files = entry.isDirectory ?
                    this.collectArchiveEntries(archive, entry.path, entry.getName()) :
                    [{path: "", entry: entry}];
            if (files.length == 0) {
                this.$toast(this.translate("DRIVE.EMPTY.FOLDER").replace("$NAME", entry.getName()));
                return;
            }
            let total = 0;
            files.forEach(function(f) {
                total += f.entry.getSize();
            });
            const spaceAfter = this.checkAvailableSpace(total);
            if (spaceAfter < 0) {
                this.$toast.error(this.translate("DRIVE.COPY.SPACE.ERROR")
                        .replace("$SPACE", storage.convertBytesToHumanReadable('' + -spaceAfter)),
                    {timeout: false, id: 'upload'});
                return;
            }

            const toastId = 'archive-copy-' + entry.getName() + '-' + Date.now();
            const progress = {
                show: true,
                title: this.translate("DRIVE.COPYING.TITLE"),
                stats: '',
                done: 0,
                max: total,
                startTime: Date.now(),
                lastUpdateTime: 0
            };
            progress.transfer = transfers.start(toastId, 'upload');
            this.$toast({component: ProgressBar, props: progress}, {icon: false, timeout: false, id: toastId, closeButton: false});
            const future = peergos.shared.util.Futures.incomplete();
            this.copyNextArchiveFile(archive, targetPath, files, 0, progress, toastId, future);
            future.thenApply(function(res) {
                transfers.finish(progress.transfer);
                that.$toast.dismiss(toastId);
                that.selectedFiles = [];
                that.updateUsage();
                that.updateCurrentDir();
                return res;
            }).exceptionally(function(throwable) {
                transfers.finish(progress.transfer);
                that.$toast.dismiss(toastId);
                if (! transfers.isCancelled(progress.transfer))
                    that.$toast.error(throwable.getMessage(), {timeout: false});
                that.updateUsage();
                that.updateCurrentDir();
                return null;
            });
        },

        copyNextArchiveFile(archive, targetPath, files, index, progress, toastId, future) {
            const that = this;
            if (index == files.length) {
                future.complete(true);
                return;
            }
            if (transfers.isCancelled(progress.transfer)) {
                future.completeExceptionally(new Error("Upload cancelled!"));
                return;
            }
            const item = files[index];
            const directory = item.path == "" ? targetPath : targetPath + "/" + item.path;
            this.ensureDirectory(directory).thenCompose(function(dir) {
                return that.uploadArchiveFile(archive, dir, item.entry, progress, toastId);
            }).thenApply(function(res) {
                that.copyNextArchiveFile(archive, targetPath, files, index + 1, progress, toastId, future);
                return res;
            }).exceptionally(function(throwable) {
                future.completeExceptionally(throwable);
                return null;
            });
        },

        uploadArchiveFile(archive, dir, entry, progress, toastId) {
            const that = this;
            const size = entry.getSize();
            let low = size % 4294967296;
            if (low > 2147483647)
                low -= 4294967296;
            const high = Math.floor(size / 4294967296);
            return archive.reader.readJS(entry).thenCompose(function(reader) {
                return dir.uploadFileJS(entry.getName(), reader, high, low, true,
                    that.getMirrorBatId(dir), that.context.network, that.context.crypto,
                    function(read) {
                        progress.done += read.value_0;
                        const now = Date.now();
                        if (now - progress.lastUpdateTime > 500) {
                            progress.lastUpdateTime = now;
                            progress.stats = storage.formatTransferStats(progress.done, progress.max, progress.startTime);
                            that.$toast.update(toastId, {content: {component: ProgressBar, props: {
                                title: progress.title,
                                stats: progress.stats,
                                done: progress.done,
                                max: progress.max
                            }}});
                        }
                    },
                    that.context.getTransactionService(),
                    function(f) {
                        return peergos.shared.util.Futures.of(false);
                    },
                    progress.transfer != null ? progress.transfer.isCancelled : transfers.never);
            });
        },

        /** The directory at a path, creating it and any missing parent if it isn't there yet.
         */
        ensureDirectory(path) {
            const that = this;
            const trimmed = path.endsWith("/") ? path.substring(0, path.length - 1) : path;
            const future = peergos.shared.util.Futures.incomplete();
            this.context.getByPath(trimmed).thenApply(function(existing) {
                if (existing.isPresent()) {
                    future.complete(existing.get());
                    return null;
                }
                const index = trimmed.lastIndexOf("/");
                const name = trimmed.substring(index + 1);
                that.ensureDirectory(trimmed.substring(0, index))
                    .thenCompose(function(parent) {
                        return parent.mkdir(name, that.context.network, false,
                                that.getMirrorBatId(parent), that.context.crypto);
                    })
                    .thenCompose(function(updated) {
                        return that.context.getByPath(trimmed);
                    })
                    .thenApply(function(created) {
                        future.complete(created.get());
                        return created;
                    })
                    .exceptionally(function(throwable) {
                        future.completeExceptionally(throwable);
                        return null;
                    });
                return null;
            }).exceptionally(function(throwable) {
                future.completeExceptionally(throwable);
                return null;
            });
            return future;
        },

        /** Every file entry under a directory in the archive, with its path relative to that
         *  directory's parent.
         */
        collectArchiveEntries(archive, entryPath, relativePath) {
            const res = [];
            const children = archive.reader.listDirectoryJS(entryPath);
            for (let i = 0; i < children.length; i++) {
                const child = children[i];
                if (child.isDirectory)
                    res.push.apply(res, this.collectArchiveEntries(archive, child.path,
                            relativePath + "/" + child.getName()));
                else
                    res.push({path: relativePath, entry: child});
            }
            return res;
        },

        /** Every file under a directory in the archive, each with its path relative to that
         *  directory's parent, which is the shape the zip writer wants.
         */
        collectArchiveFiles(entryPath, relativePath) {
            const archive = this.archive;
            const res = [];
            const children = archive.reader.listDirectoryJS(entryPath);
            for (let i = 0; i < children.length; i++) {
                const child = children[i];
                if (child.isDirectory)
                    res.push.apply(res, this.collectArchiveFiles(child.path, relativePath + "/" + child.getName()));
                else
                    res.push({path: relativePath, file: this.buildArchiveEntry(archive, child)});
            }
            return res;
        },

        // changing an archive

        /** An archive can be written to if the file itself can be.
         */
        canWriteToArchive() {
            return this.archive != null && this.archive.file.isWritable();
        },

        /** The archive as it stands now. Every write replaces the file, so the one we opened with
         *  is stale as soon as anything has been written.
         */
        currentArchiveFile() {
            return this.context.getByPath(this.archive.path).thenApply(function(opt) {
                return opt.get();
            });
        },

        /** A write moves the archive's size and modification time, so everything cached about it,
         *  including its index, has to be read again.
         */
        archiveChanged() {
            this.archive = null;
            this.showSpinner = false;
            this.updateCurrentDir();
        },

        archiveWriteFailed(throwable, title) {
            this.showSpinner = false;
            this.errorTitle = title;
            this.errorBody = throwable.getMessage();
            this.showError = true;
            this.archiveChanged();
        },

        /** Add files to the directory of the archive that is being looked at.
         *
         *  A dropped folder arrives as the files inside it, each carrying the path it came from,
         *  which becomes its path in the archive.
         */
        uploadIntoArchive(browserFiles) {
            const that = this;
            const files = [];
            for (let i = 0; i < browserFiles.length; i++)
                files.push(browserFiles[i]);
            if (files.length == 0)
                return;
            let total = 0;
            files.forEach(function(file) {
                total += file.size;
            });
            const base = this.archive.entry == "" ? "" : this.archive.entry + "/";
            const entries = files.map(function(file) {
                const reader = new peergos.shared.user.fs.BrowserFileReader(new browserio.JSFileReader(file));
                return peergos.shared.user.fs.archive.ZipWriter.newEntryJS(base + that.archiveEntryPath(file),
                    reader, file.size, file.lastModified);
            });
            this.addEntriesToArchive(entries, total);
        },

        /** Where a file being uploaded belongs, relative to the directory being looked at: the
         *  folder walk stamps the path onto each file, and a folder input has it as its own field.
         */
        archiveEntryPath(file) {
            const directory = file.directory != null ? file.directory : this.extractDirectory(file);
            const within = directory.replace(/^\/+/, '');
            return (within.length == 0 ? '' : within + '/') + file.name;
        },

        /** Write entries into the archive, all of them in one rewrite of its tail: a write per file
         *  would rewrite that tail once per file, and leave every earlier tail behind as dead
         *  weight in the archive.
         */
        addEntriesToArchive(entries, total) {
            const that = this;
            if (entries.length == 0)
                return;
            const toastId = 'archive-add-' + this.archive.path;
            const progress = {
                show: true,
                title: this.translate("DRIVE.ARCHIVE.ADDING"),
                stats: '',
                done: 0,
                max: total * 2, // read once to compress, once to write
                startTime: Date.now(),
                lastUpdateTime: 0
            };
            this.showSpinner = true;
            this.$toast({component: ProgressBar, props: progress}, {icon: false, timeout: false, id: toastId});
            this.currentArchiveFile().thenCompose(function(archiveFile) {
                return peergos.shared.user.fs.archive.ZipWriter.addFilesJS(archiveFile, entries,
                    that.context.network, that.context.crypto, function(read) {
                        progress.done += read.value_0;
                        const now = Date.now();
                        if (now - progress.lastUpdateTime > 500) {
                            progress.lastUpdateTime = now;
                            progress.stats = storage.formatTransferStats(progress.done, progress.max, progress.startTime);
                            that.$toast.update(toastId, {content: {component: ProgressBar, props: {
                                title: progress.title,
                                stats: progress.stats,
                                done: progress.done,
                                max: progress.max
                            }}});
                        }
                    });
            }).thenApply(function(res) {
                that.$toast.dismiss(toastId);
                that.updateUsage();
                that.archiveChanged();
                return res;
            }).exceptionally(function(throwable) {
                that.$toast.dismiss(toastId);
                that.archiveWriteFailed(throwable, that.translate("DRIVE.ARCHIVE.ADD.ERROR"));
                return null;
            });
        },

        /** What a paste into the archive would add: files copied elsewhere in the drive, or an
         *  entry copied out of an archive, this one included.
         */
        archiveClipboard() {
            const multi = this.clipboardMultiSelect;
            if (multi != null && multi.op != null && multi.fileTreeNodes != null && multi.fileTreeNodes.length > 0)
                return multi.fileTreeNodes.some(function(f) { return f.isArchiveEntry === true; }) ?
                        null : {op: multi.op, files: multi.fileTreeNodes};
            const single = this.clipboard;
            if (single == null || single.op == null || single.fileTreeNode == null)
                return null;
            if (single.archiveCopy != null)
                return {op: single.op, source: single.archiveCopy.archive, entry: single.archiveCopy.entry};
            return {op: single.op, files: [single.fileTreeNode]};
        },

        isPasteToArchiveAvailable(chosen) {
            if (this.archive == null || ! this.canWriteToArchive())
                return false;
            if (chosen.length > 1)
                return false;
            // a paste lands in the directory being looked at, or in a directory selected in it
            if (chosen.length == 1 && ! chosen[0].isDirectory())
                return false;
            return this.archiveClipboard() != null;
        },

        /** Paste files copied elsewhere in the drive into the archive.
         *
         *  Like copying out of an archive, this is not a copy in the Peergos sense: every byte is
         *  read, compressed and written into the archive, so a folder of any size goes through the
         *  browser. Nothing is held while it happens, since each file is read as it is reached.
         */
        pasteIntoArchive() {
            const that = this;
            const clipboard = this.archiveClipboard();
            if (clipboard == null)
                return;
            if (clipboard.op == "cut") {
                this.$toast.error(this.translate("DRIVE.ARCHIVE.PASTE.CUT"));
                return;
            }
            const target = this.selectedFiles.length == 1 ? this.selectedFiles[0] : null;
            const base = target != null ?
                    target.entry.path + "/" :
                    (this.archive.entry == "" ? "" : this.archive.entry + "/");
            this.selectedFiles = [];
            if (clipboard.entry != null) {
                this.pasteEntryIntoArchive(clipboard.source, clipboard.entry, base);
                return;
            }
            const accumulator = {entries: [], pending: new Map()};
            clipboard.files.forEach(function(file) {
                const name = file.getFileProperties().name;
                if (file.isDirectory())
                    accumulator.pending.set(name, '');
                else
                    accumulator.entries.push({path: name, file: file});
            });
            if (accumulator.pending.size == 0) {
                this.addDriveEntriesToArchive(base, accumulator.entries);
                return;
            }
            const future = peergos.shared.util.Futures.incomplete();
            future.thenApply(function(res) {
                that.addDriveEntriesToArchive(base, accumulator.entries);
                return res;
            });
            this.showSpinner = true;
            clipboard.files.forEach(function(file) {
                if (file.isDirectory())
                    that.collectDriveEntries(file, file.getFileProperties().name, accumulator, future);
            });
        },

        /** Walk a folder in the drive for the path every file in it will have in the archive. An
         *  empty folder is kept as a directory of its own, since no file's path implies it.
         */
        collectDriveEntries(file, prefix, accumulator, future) {
            const that = this;
            file.getChildren(this.context.crypto.hasher, this.context.network).thenApply(function(children) {
                const arr = children.toArray();
                if (arr.length == 0)
                    accumulator.entries.push({path: prefix, file: file});
                for (let i = 0; i < arr.length; i++) {
                    const child = arr[i];
                    const props = child.getFileProperties();
                    const path = prefix + "/" + props.name;
                    if (props.isDirectory) {
                        accumulator.pending.set(path, '');
                        that.collectDriveEntries(child, path, accumulator, future);
                    } else {
                        accumulator.entries.push({path: path, file: child});
                    }
                }
                accumulator.pending.delete(prefix);
                if (accumulator.pending.size == 0)
                    future.complete(true);
                return true;
            }).exceptionally(function(throwable) {
                that.showSpinner = false;
                that.$toast.error(throwable.getMessage(), {timeout: false});
            });
        },

        /** Paste an entry copied out of an archive into this one, which may be the same archive.
         */
        pasteEntryIntoArchive(source, entry, base) {
            const that = this;
            const destination = base + entry.getName();
            if (source.path == this.archive.path
                    && (destination == entry.path || destination.startsWith(entry.path + "/"))) {
                this.$toast.error(this.translate("DRIVE.ARCHIVE.PASTE.SELF"));
                return;
            }
            const items = entry.isDirectory ?
                    this.collectArchiveSubtree(source, entry.path, entry.getName()) :
                    [{path: entry.getName(), entry: entry}];
            let total = 0;
            items.forEach(function(item) {
                total += item.entry.getSize();
            });
            const entries = items.map(function(item) {
                return peergos.shared.user.fs.archive.ZipWriter.entryFromArchiveJS(base + item.path,
                    source.reader, item.entry);
            });
            this.addEntriesToArchive(entries, total);
        },

        /** Every entry under a directory in an archive, with the path it will have once pasted. An
         *  empty directory is one of them, since no file's path implies it.
         */
        collectArchiveSubtree(source, entryPath, relativePath) {
            const children = source.reader.listDirectoryJS(entryPath);
            if (children.length == 0)
                return [{path: relativePath, entry: source.reader.getEntryJS(entryPath)}];
            const res = [];
            for (let i = 0; i < children.length; i++) {
                const child = children[i];
                const path = relativePath + "/" + child.getName();
                if (child.isDirectory)
                    res.push.apply(res, this.collectArchiveSubtree(source, child.path, path));
                else
                    res.push({path: path, entry: child});
            }
            return res;
        },

        addDriveEntriesToArchive(base, items) {
            const that = this;
            let total = 0;
            items.forEach(function(item) {
                const props = item.file.getFileProperties();
                if (! props.isDirectory)
                    total += props.sizeHigh() * 4294967296 + (props.sizeLow() >>> 0);
            });
            const entries = items.map(function(item) {
                return peergos.shared.user.fs.archive.ZipWriter.entryFromFileJS(base + item.path, item.file,
                    that.context.network, that.context.crypto);
            });
            this.addEntriesToArchive(entries, total);
        },

        /** Remove entries, overwriting the bytes they leave behind rather than only unlisting them.
         */
        deleteFromArchive(entries) {
            const that = this;
            const paths = entries.map(function(entry) {
                return entry.entry.path;
            });
            this.showSpinner = true;
            this.currentArchiveFile().thenCompose(function(archiveFile) {
                return peergos.shared.user.fs.archive.ZipWriter.removeJS(archiveFile, paths, true,
                    that.context.network, that.context.crypto, function(read) {});
            }).thenApply(function(updated) {
                that.selectedFiles = [];
                that.updateUsage();
                that.archiveChanged();
                return updated;
            }).exceptionally(function(throwable) {
                that.archiveWriteFailed(throwable, that.translate("DRIVE.ARCHIVE.DELETE.ERROR"));
                return null;
            });
        },

        renameInArchive(entry, newName) {
            const that = this;
            this.showSpinner = true;
            this.currentArchiveFile().thenCompose(function(archiveFile) {
                return peergos.shared.user.fs.archive.ZipWriter.renameJS(archiveFile, entry.entry.path, newName,
                    that.context.network, that.context.crypto, function(read) {});
            }).thenApply(function(updated) {
                that.selectedFiles = [];
                that.updateUsage();
                that.archiveChanged();
                return updated;
            }).exceptionally(function(throwable) {
                that.archiveWriteFailed(throwable, that.translate("DRIVE.ARCHIVE.RENAME.ERROR"));
                return null;
            });
        },

        /** A reader over one entry's decompressed bytes, reporting progress as they are read.
         */
        readArchiveEntry(archive, entry, progress) {
            return archive.reader.readJS(entry).thenApply(function(reader) {
                if (progress == null)
                    return reader;
                const wrapper = {
                    readIntoArray: function(res, offset, length) {
                        return reader.readIntoArray(res, offset, length).thenApply(function(read) {
                            progress(read);
                            return read;
                        });
                    },
                    seekJS: function(high32, low32) {
                        return reader.seekJS(high32, low32).thenApply(function(sought) {
                            return wrapper;
                        });
                    },
                    reset: function() {
                        return reader.reset().thenApply(function(reset) {
                            return wrapper;
                        });
                    },
                    close: function() {
                        reader.close();
                    }
                };
                wrapper.seek = wrapper.seekJS;
                return wrapper;
            });
        },

        /** The viewer that can open an entry, or null if none can.
         *
         *  A viewer qualifies by taking the file object it is handed, or by asking for what it
         *  wants by path: the html and markdown viewers do the latter, and both take
         *  [archiveFileAt] so that those paths are answered out of the archive.
         */
        archiveViewer(file) {
            if (file.isDirectory())
                return null;
            const app = this.getApp(file, this.getPath, false);
            return ["Gallery", "pdf", "editor", "hex", "htmlviewer", "markup"].indexOf(app) >= 0 ? app : null;
        },

        /** The entry at a drive path that points inside the archive being looked at, wrapped so
         *  that an app sandbox can read it without knowing it came out of a zip. This is what lets
         *  a page in an archive load the images, styles and pages next to it.
         */
        archiveFileAt(path) {
            if (this.archive == null || path == null)
                return null;
            // not every caller has a leading slash on the path it asks about
            const absolute = path.startsWith("/") ? path : "/" + path;
            const prefix = this.archive.path + "/";
            if (! absolute.startsWith(prefix))
                return null;
            const within = absolute.substring(prefix.length);
            const entry = this.archive.reader.getEntryJS(
                    within.endsWith("/") ? within.substring(0, within.length - 1) : within);
            return entry == null ? null : this.buildArchiveEntry(this.archive, entry);
        }
    }
};
