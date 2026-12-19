<template>
<transition name="modal">
<div class="pg-dialog__mask" @click="close">
    <div class="pg-dialog pg-dialog--prompt" role="dialog" aria-modal="true" aria-label="App Installation" @click.stop>
        <header class="pg-dialog__head">
            <h3 class="pg-dialog__title">App Installation</h3>
            <DialogClose @close="close"/>
        </header>
        <div class="pg-dialog__body">
            <Confirm
                    v-if="showConfirm"
                    v-on:hide-confirm="showConfirm = false"
                    :confirm_message='confirm_message'
                    :confirm_body="confirm_body"
                    :consumer_cancel_func="confirm_consumer_cancel_func"
                    :consumer_func="confirm_consumer_func">
            </Confirm>
            <AppTemplatePrompt
              v-if="showPrompt"
              @hide-prompt="closePrompt()"
              :message="prompt_message"
              :placeholder="prompt_placeholder"
              :max_input_size="prompt_max_input_size"
              :value="prompt_value"
              :consumer_func="prompt_consumer_func"
              :action="prompt_action"
              :appIconBase64Image="appIconBase64Image"
            />
            <div v-if="appProperties != null" class="app-install">
                <dl class="pg-facts">
                <div class="pg-facts__item">
                    <dt>Name</dt>
                    <dd>{{appProperties.displayName}} <span class="app-install__version">{{appProperties.version}}</span></dd>
                </div>
                <div class="pg-facts__item">
                    <dt>Description</dt>
                    <dd>{{appProperties.description}}</dd>
                </div>
                <div class="pg-facts__item" v-if="appProperties.author.length > 0">
                    <dt>Author</dt>
                    <dd>{{appProperties.author}}</dd>
                </div>
                <div class="pg-facts__item" v-if="appProperties.fileExtensions.length > 0">
                    <dt>Associated File extensions</dt>
                    <dd>{{appProperties.fileExtensions.join(", ")}}</dd>
                </div>
                <div class="pg-facts__item" v-if="appProperties.mimeTypes.length > 0">
                    <dt>Associated Mime types</dt>
                    <dd>{{appProperties.mimeTypes.join(", ")}}</dd>
                </div>
                <div class="pg-facts__item" v-if="appProperties.fileTypes.length > 0">
                    <dt>Associated File types</dt>
                    <dd>{{appProperties.fileTypes.join(", ")}}</dd>
                </div>
                </dl>
                <!-- notes with no label of their own, between the facts and the permissions -->
                <p v-if="appProperties.folderAction==true" class="app-install__note">Is a Folder Action</p>
                <p v-if="appProperties.template.length > 0 && !appProperties.template.includes('instance')" class="app-install__note">Multiple instances of App can be installed</p>
                <p v-if="appProperties.tile != null" class="app-install__note">Can show previews in your newsfeed, including of files other people share with you</p>
                <dl v-if="appProperties.permissions.length > 0 || !appHasFileAssociation" class="pg-facts">
                <div class="pg-facts__item" v-if="!appHasFileAssociation && appProperties.permissions.length == 0">
                    <dt>Permissions</dt>
                    <dd>None Required</dd>
                </div>
                    <div class="pg-facts__item" v-if="appProperties.permissions.length > 0">
                        <dt>Permissions</dt>
                        <dd>
                            <ul class="app-install__permissions">
                                <li v-for="permission in appProperties.permissions">{{ convertPermissionToHumanReadable(permission) }}</li>
                            </ul>
                        </dd>
                    </div>
                </dl>
            </div>
        </div>
        <footer v-if="appProperties != null" class="pg-dialog__foot">
            <div class="pg-dialog__actions">
                <span class="pg-dialog__spacer"></span>
                <button type="button" class="pg-btn" @click="close">Cancel</button>
                <button type="button" class="pg-btn pg-btn--primary" @click="installNewApp()">Install</button>
            </div>
        </footer>
        <div v-if="showSpinner" class="pg-dialog__loading"><Spinner :message="spinnerMessage"></Spinner></div>
    </div>
</div>
</transition>
</template>

<script>
const DialogClose = require("../dialog/DialogClose.vue");
const callbacks = require("../../mixins/callbacks/index.js");
const AppTemplatePrompt = require("../prompt/AppTemplatePrompt.vue");
const Confirm = require("../confirm/Confirm.vue");
const Spinner = require("../spinner/Spinner.vue");
const mixins = require("../../mixins/mixins.js");
const downloaderMixin = require("../../mixins/downloader/index.js");
const sandboxMixin = require("../../mixins/sandbox/index.js");
const i18n = require("../../i18n/index.js");
const transfers = require("../../mixins/transfers/index.js");
const archiveMixin = require("../../mixins/archive/index.js");

module.exports = {
    components: {
        DialogClose,
        AppTemplatePrompt,
        Confirm,
        Spinner
    },
    data: function() {
        return {
            showSpinner: false,
            spinnerMessage: '',
            appProperties: null,
            appHasFileAssociation: false,
            showConfirm: false,
            confirm_message: "",
            confirm_body: "",
            confirm_consumer_cancel_func: () => {},
            confirm_consumer_func: () => {},
            installAppFromFolder: "",
            isTemplateApp: false,
            prompt_message: '',
            prompt_placeholder: '',
            prompt_max_input_size: 16,
            prompt_value: '',
            prompt_consumer_func: () => { },
            prompt_action: 'ok',
            showPrompt: false,
            messenger: null,
            closed: false,
            templateAppSeparator: "!",
            appIconBase64Image: "",
            installedApps: [],
            // installing from a folder inside a zip: the archive's reader and that folder's path in it
            archiveReader: null,
            archiveFolder: "",
        }
    },
    props: ['appPropsFile','installFolder', "appInstallSuccessFunc", "templateInstanceAppName", "templateInstanceTitle", "templateAppIconBase64", "templateInstanceChatId", "appArchive"],
    mixins:[mixins, downloaderMixin, sandboxMixin, i18n],
    computed: {
        ...Vuex.mapState([
            'quotaBytes',
            'usageBytes',
            'context',
            'mirrorBatId',
            "sandboxedApps",
        ]),
    },
    created: function() {
        this.messenger = new peergos.shared.messaging.Messenger(this.context);
        this.installAppFromFolder = this.installFolder.endsWith('/')  ?
            this.installFolder.substring(0, this.installFolder.length -1) : this.installFolder;
        if (this.appArchive != null) {
            this.archiveReader = this.appArchive.reader;
            this.archiveFolder = this.appArchive.entry;
        }
        this.initAppInstall();
    },
    beforeUnmount: function() {
        this.closed = true;
    },
    methods: {
        initAppInstall() {
            let that = this;
            if (that.closed)
                return;
            if(!that.sandboxedApps.appsLoaded) {
                setTimeout( () => { that.initAppInstall();}, 1000);
            } else {
                that.installedApps = that.sandboxedApps.appsInstalled.slice();
                that.loadAppProperties();
            }
        },
        getMirrorBatId(file) {
            return file.getOwnerName() == this.context.username ? this.mirrorBatId : java.util.Optional.empty()
        },
        close: function () {
            this.$emit("hide-app-installation");
        },
        indicateAppInstallSuccess: function (appName) {
            this.appInstallSuccessFunc(appName);
        },
        loadAppProperties: function() {
            let that = this;
            this.showSpinner = true;
            let verified = this.archiveReader == null ?
                this.verifyJSONFile(this.appPropsFile, this.installAppFromFolder) :
                this.verifyJSONFile(this.appPropsFile, null).thenApply(res => {
                    if (res.errors.length == 0)
                        that.validateArchiveAppIcon(res.props.appIcon, res.errors);
                    return res;
                });
            verified.thenApply((res) => {
                // closed while the manifest was read: its answer is for an install no one is waiting on
                if (that.closed)
                    return;
                that.showSpinner = false;
                if (res.errors.length > 0) {
                    that.showError("Unable to install App: " + res.errors.join(', '));
                    that.close();
                } else {
                    that.appHasFileAssociation = res.props.fileExtensions.length > 0
                        || res.props.mimeTypes.length > 0
                        || res.props.fileTypes.length > 0;
                    that.isTemplateApp = res.props.template.length > 0;
                    that.appProperties = res.props;
                }
            });
        },
        checkAvailableSpace: function(fileSize) {
            return Number(this.quotaBytes.toString()) - (Number(this.usageBytes.toString()) + fileSize);
        },
        confirmReplaceAppInstall(oldDisplayName, oldVersion, newDisplayName, newVersion, replaceFunction, cancelFunction) {
            this.confirm_message = 'App: ' + oldDisplayName + ' ' + oldVersion + ' currently installed';
            this.confirm_body = this.isTemplateApp || oldDisplayName == newDisplayName ?
                "Are you sure you want to replace with version: " + newVersion + "?" :
                "Warning: '" + newDisplayName + "' " + newVersion + " will replace '" + oldDisplayName + "' and get access to its data. Are you sure?";
            this.confirm_consumer_cancel_func = cancelFunction;
            this.confirm_consumer_func = replaceFunction;
            this.showConfirm = true;
        },
        installNewApp: function() {
            if (this.appProperties == null) {
                return;
            }
            let displayName = this.appProperties.displayName;
            let newVersion = this.appProperties.version;
            let that = this;
            let appName = this.appProperties.name;
            this.showSpinner = true;
            let actualAppName = this.isTemplateApp
                && this.templateInstanceAppName != null
                && this.templateInstanceAppName.length > 0 ? this.templateInstanceAppName : appName;
            this.context.getByPath("/" + this.context.username + "/.apps/" + actualAppName).thenApply(appOpt => {
                if (appOpt.ref != null) {
                    that.readAppProperties(actualAppName).thenApply(props => {
                        if (props == null) {
                            that.installApp();
                        } else {
                            let oldVersion = props.version;
                            that.showSpinner = false;
                            that.confirmReplaceAppInstall(props.displayName, oldVersion, displayName, newVersion,
                                () => {
                                    that.showConfirm = false;
                                    that.showSpinner = true;
                                    if (this.isTemplateApp) {
                                        that.installTemplateApp(props);
                                    } else {
                                        that.installApp(props);
                                    }
                                },
                                () => {
                                    that.showConfirm = false;
                                    that.close();
                                }
                            );
                        }
                    }).exceptionally(t => {
                        that.showSpinner = false;
                        that.showError(t.getMessage ? t.getMessage() : "" + t);
                    });
                } else {
                    if (this.isTemplateApp) {
                        that.installTemplateApp();
                    } else {
                        that.installApp();
                    }
                }
            }).exceptionally(t => {
                that.showSpinner = false;
                that.showError(t.getMessage ? t.getMessage() : "" + t);
            });
        },
        uuid() {
          return ([1e7]+-1e3+-4e3+-8e3+-1e11).replace(/[018]/g, c =>
            (c ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> c / 4).toString(16)
          ).substring(0, 12);
        },
        getTemplateAppTitle(oldProperties, callback) {
            if (oldProperties != null) {
                callback(oldProperties.displayName);
            } else if(this.templateInstanceTitle != null&& this.templateInstanceTitle.length > 0) {
                callback(this.templateInstanceTitle);
            } else if(this.appProperties.template.includes('instance')) {
                callback(this.appProperties.displayName, "");
            }else {
                let that = this;
                this.prompt_placeholder = this.translate("NEW.TEMPLATE.APP.NAME.LABEL");
                this.prompt_message = this.translate("NEW.TEMPLATE.APP.NAME.MESSAGE") + " " + this.appProperties.displayName;
                this.prompt_value = '';
                this.prompt_action = this.translate("PROMPT.OK");
                this.prompt_consumer_func = function (prompt_result, appIconBase64) {
                    if (prompt_result === null)
                        return;
                    let title = prompt_result.trim();
                    if (title === '')
                        return;
                    if (title === '.' || title === '..')
                        return;
                    if (title.includes("/"))
                        return;
                    if (!that.validateDisplayName(title)) {
                        return;
                    }
                    that.showSpinner = true;
                    callback(that.appProperties.displayName + " - " + title, appIconBase64);
                };
                let iconFile = this.archiveReader == null ?
                    this.context.getByPath(this.installAppFromFolder + '/assets/' + this.appProperties.appIcon).thenApply(iconFileOpt => iconFileOpt.ref) :
                    peergos.shared.util.Futures.of(this.archiveFile('assets/' + this.appProperties.appIcon));
                iconFile.thenCompose(file => {
                    if (file != null) {
                        let fileProps = file.getFileProperties();
                        var low = fileProps.sizeLow();
                        if (low < 0) low = low + Math.pow(2, 32);
                        let size = low + (fileProps.sizeHigh() * Math.pow(2, 32));
                        return file.getInputStream(that.context.network, that.context.crypto, fileProps.sizeHigh(), fileProps.sizeLow(), (progress) => {}).thenCompose(reader => {
                            let data = convertToByteArray(new Int8Array(size));
                            return reader.readIntoArray(data, 0, data.length).thenApply(read => {
                                var str = "";
                                for (let i = 0; i < data.length; i++) {
                                    str = str + String.fromCharCode(data[i] & 0xff);
                                }
                                that.appIconBase64Image = "data:image/png;base64," + window.btoa(str);
                            });
                        });
                    }
                    return peergos.shared.util.Futures.of(null);
                }).exceptionally(t => console.log(t)).thenApply(done => {
                    // the name is asked for even when there is no icon to show
                    that.showSpinner = false;
                    that.showPrompt = true;
                });
            }
        },
        closePrompt() {
            this.showPrompt = false;
        },
        createNewTemplateApp: function(appName, displayName, appIconBase64, chatId) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            if (chatId.length > 0) {
                future.complete(chatId);
            } else {
                this.messenger.createAppChat(appName).thenApply(function(controller){
                    let chatId = controller.chatUuid;
                    that.messenger.setGroupProperty(controller, "title", displayName).thenApply(function(updatedController) {
                        that.messenger.setGroupProperty(updatedController, "iconBase64", appIconBase64).thenApply(function(updatedController2) {
                            future.complete(chatId);
                        }).exceptionally(err => {
                            console.log('iconBase64 call failed: ' + err);
                            future.complete(null);
                        });
                    }).exceptionally(err => {
                        console.log('setTitle call failed: ' + err);
                        future.complete(null);
                    });
                }).exceptionally(err => {
                    console.log('Unable to create chat. error:' + err);
                    future.complete(null);
                });
            }
            return future;
        },
        extractChatOwner: function(chatUuid) {
            let withoutPrefix = chatUuid.substring(chatUuid.indexOf("$") +1);
            return withoutPrefix.substring(0,withoutPrefix.indexOf("$"));
        },
        installTemplateApp: function(oldProperties) {
            let that = this;
            if (oldProperties == null && this.appProperties.template.includes('instance') && this.templateInstanceChatId == null) {
                let existingInstanceApps = this.installedApps.filter(a => a.template.includes('instance'))
                    .filter(a => this.extractChatOwner(a.chatId) == this.context.username);
                if (existingInstanceApps.filter(a => a.displayName == this.appProperties.displayName).length > 0 ) {
                    this.showError("App already installed!");
                    this.showSpinner = false;
                    return;
                }
            }
            this.getTemplateAppTitle(oldProperties, (displayName, selectedAppIconBase64) => {
                var appName = "";
                if (oldProperties != null) {
                    appName = oldProperties.name;
                } else if(that.templateInstanceAppName != null&& that.templateInstanceAppName.length > 0) {
                    appName = that.templateInstanceAppName;
                }else {
                    appName = that.appProperties.name + that.templateAppSeparator + that.uuid();
                }
                that.withSourceSize((srcDirectory, apparentSize) => {
                    let spaceAfterOperation = that.checkAvailableSpace(apparentSize);
                    if (spaceAfterOperation < 0) {
                        that.showError("App installation size exceeds available Space.  Please free up " + that.convertBytesToHumanReadable('' + -spaceAfterOperation) + " and try again");
                        that.showSpinner = false;
                    } else {
                        that.spinnerMessage = "Installing App: " + displayName;
                        var existingChatId = "";
                        var appIconBase64 = selectedAppIconBase64;
                        if (oldProperties != null) {
                            existingChatId = oldProperties.chatId;
                            appIconBase64 = oldProperties.templateIconBase64;
                        } else if(that.templateInstanceChatId != null && that.templateInstanceChatId.length > 0) {
                            existingChatId = that.templateInstanceChatId;
                            appIconBase64 = that.templateAppIconBase64;
                        }
                        that.createNewTemplateApp(appName, displayName, appIconBase64, existingChatId).thenApply(chatId => {
                            if (chatId == null) {
                                that.showError("App installation failed");
                                that.showSpinner = false;
                            } else {
                                peergos.shared.user.App.init(that.context, appName).thenApply(ready => {
                                    that.attemptAppInstall(0, srcDirectory, appName, displayName, chatId, appIconBase64, oldProperties != null);
                                });
                            }
                        });
                    }
                });
            });
        },
        installApp: function(oldProperties) {
           let that = this;
           let displayName = this.appProperties.displayName;
           let appName = this.appProperties.name;
           that.withSourceSize((srcDirectory, apparentSize) => {
               let spaceAfterOperation = that.checkAvailableSpace(apparentSize);
               if (spaceAfterOperation < 0) {
                   that.showError("App installation size exceeds available Space.  Please free up " + that.convertBytesToHumanReadable('' + -spaceAfterOperation) + " and try again");
                   that.showSpinner = false;
               } else {
                   that.spinnerMessage = "Installing App: " + displayName;
                   peergos.shared.user.App.init(that.context, appName).thenApply(ready => {
                         that.attemptAppInstall(0, srcDirectory, appName, displayName);
                   });
               }
           });
        },
        /** The source folder (null for one in an archive) and the space installing it will take. */
        withSourceSize(callback) {
            if (this.archiveReader != null) {
                let apparentSize = 4096;
                this.archiveFiles(this.archiveFolder).forEach(entry => {
                    let size = entry.getSize();
                    apparentSize += size + (4096 - (size % 4096));
                });
                callback(null, apparentSize);
                return;
            }
            let that = this;
            this.context.getByPath(this.installAppFromFolder).thenCompose(srcDirectoryOpt =>
                that.calculateTotalSize(srcDirectoryOpt.ref, that.installAppFromFolder).thenApply(statistics => {
                    callback(srcDirectoryOpt.ref, statistics.apparentSize);
                })
            ).exceptionally(throwable => {
                // the app's folder couldn't be read, so nothing was installed
                that.showError("Unable to install App. Please try again");
                that.showSpinner = false;
                return null;
            });
        },
        archivePath(relativePath) {
            return this.archiveFolder.length == 0 ? relativePath : this.archiveFolder + "/" + relativePath;
        },
        /** The archive entry at a path relative to the app folder, or null. */
        archiveFile(relativePath) {
            let entry = this.archiveReader.getEntryJS(this.archivePath(relativePath));
            if (entry == null || entry.isDirectory)
                return null;
            let size = entry.getSize();
            let low = size % 4294967296;
            if (low > 2147483647)
                low -= 4294967296;
            let reader = this.archiveReader;
            return {
                getFileProperties: () => ({
                    name: entry.getName(),
                    sizeLow: () => low,
                    sizeHigh: () => Math.floor(size / 4294967296),
                }),
                getInputStream: () => reader.readJS(entry),
            };
        },
        archiveFiles(entryPath) {
            let res = [];
            this.archiveReader.listDirectoryJS(entryPath).forEach(child => {
                if (child.isDirectory)
                    res.push(...this.archiveFiles(child.path));
                else
                    res.push(child);
            });
            return res;
        },
        validateArchiveAppIcon(iconFilename, errors) {
            if (iconFilename.length == 0)
                return;
            let icon = this.archiveReader.getEntryJS(this.archivePath("assets/" + iconFilename));
            if (icon == null || icon.isDirectory) {
                errors.push("Invalid App icon. Image file not found: " + iconFilename);
            } else if (peergos.shared.user.fs.FileProperties.getType(archiveMixin.methods.archiveMimeType(iconFilename), false) != 'image') {
                errors.push("Invalid App icon. Image format not supported");
            }
        },
        /** The files of a folder of the app in the archive, as uploads to the same place in the installed app;
         *  null if the archive has no such folder.
         */
        gatherArchiveFolder(folderName) {
            let future = peergos.shared.util.Futures.incomplete();
            let root = this.archivePath(folderName);
            let dir = this.archiveReader.getEntryJS(root);
            if (dir == null || !dir.isDirectory) {
                future.complete(null);
                return future;
            }
            let prefix = this.archiveFolder.length == 0 ? 0 : this.archiveFolder.length + 1;
            let byFolder = new Map();
            this.archiveFiles(root).forEach(entry => {
                let folder = entry.getParentPath().substring(prefix);
                if (!byFolder.has(folder))
                    byFolder.set(folder, []);
                byFolder.get(folder).push(entry);
            });
            let entries = [...byFolder.entries()];
            let total = entries.reduce((n, [folder, files]) => n + files.length, 0);
            let uploads = new Map();
            let opened = 0;
            let failed = false;
            let finish = () => {
                let folders = entries.map(([folder, files]) => new peergos.shared.user.fs.FileWrapper.FolderUploadProperties(
                    peergos.client.JsUtil.asList(folder.split('/')),
                    peergos.client.JsUtil.asList(files.map(entry => uploads.get(entry.path)))));
                future.complete(folders);
            };
            if (total == 0) {
                finish();
                return future;
            }
            entries.forEach(([folder, files]) => files.forEach(entry => {
                this.archiveReader.readJS(entry).thenApply(reader => {
                    let size = entry.getSize();
                    let low = size % 4294967296;
                    if (low > 2147483647)
                        low -= 4294967296;
                    uploads.set(entry.path, new peergos.shared.user.fs.FileWrapper.FileUploadProperties(entry.getName(),
                        callbacks.supplier(() => reader), Math.floor(size / 4294967296), low,
                        java.util.Optional.empty(), java.util.Optional.empty(), false, true, x => {}));
                    if (++opened == total)
                        finish();
                }).exceptionally(throwable => {
                    if (!failed) {
                        failed = true;
                        future.completeExceptionally(throwable);
                    }
                    return null;
                });
            }));
            return future;
        },
        attemptAppInstall: function(attemptCount, srcDirectory, appName, displayName, chatId, appIconBase64, isUpdateInstall) {
           let that = this;
           peergos.shared.user.App.init(this.context, appName).thenApply(ready => {
                 that.gatherDataFiles(appName, srcDirectory)
                    .thenApply(dataFiles =>
                        that.copyAppFiles(dataFiles, appName, displayName, chatId, appIconBase64, isUpdateInstall)
                            .thenApply(installed => {
                                if (!installed) {
                                    if (attemptCount < 3) {
                                        that.attemptAppInstall(attemptCount + 1, srcDirectory, appName, displayName, chatId, appIconBase64, isUpdateInstall);
                                    } else {
                                        that.showSpinner = false;
                                        that.spinnerMessage = "";
                                        that.showError("Unable to install App. Please try again");
                                    }
                                }
                            })


                    );
           });
        },
        gatherDataFiles: function(appName, appDirectory) {
            if (this.archiveReader != null)
                return this.gatherArchiveFolder('data').thenApply(folders =>
                    folders == null || folders.length == 0 ? [] : peergos.client.JsUtil.asList(folders));
            let future = peergos.shared.util.Futures.incomplete();
            let dataFolderName = 'data';
            let that = this;
            appDirectory.getChild(dataFolderName, this.context.crypto.hasher, this.context.network).thenApply(dataFolderOpt => {
                if (dataFolderOpt.ref != null) {
                    let dataFolderEntries = [{directory: dataFolderOpt.ref, path: that.installAppFromFolder + "/" + dataFolderName}];
                    that.gatherDataFilesRecursively(dataFolderEntries, 0, future, []);
                } else {
                    future.complete([]);
                }
            });
            return future;
        },
        gatherDataFilesRecursively: function(directoryEntries, index, future, accumulator) {
            if (index == directoryEntries.length) {
                let appFiles = peergos.client.JsUtil.asList(accumulator);
                future.complete(appFiles);
            } else {
                let that = this;
                let directoryEntry = directoryEntries[index];
                let fileProperties = directoryEntry.directory.getFileProperties();
                if (fileProperties.isHidden) {
                    this.gatherDataFilesRecursively(directoryEntries, index +1, future, accumulator);
                } else {
                    directoryEntry.directory.getChildren(this.context.crypto.hasher, this.context.network).thenApply(function(children) {
                        let arr = children.toArray();
                        let fileUploadList = [];
                        var lastEntryWasFolder = false;
                        let files = [];
                        arr.forEach(file => {
                            let fileProps = file.getFileProperties();
                            if (fileProps.isDirectory) {
                                directoryEntries.push({directory: file, path: directoryEntry.path + "/" + fileProps.name});
                            } else {
                                files.push(file);
                            }
                        });
                        if (files.length == 0) {
                            this.gatherDataFilesRecursively(directoryEntries, index +1, future, accumulator);
                        } else {
                            var filesProcessedCounter = 0;
                            files.forEach( (file) => {
                                let fileProps = file.getFileProperties();
                                file.getInputStream(that.context.network, that.context.crypto, fileProps.sizeHigh(), fileProps.sizeLow(), function(read){})
                                    .thenApply(function(reader) {
                                        filesProcessedCounter++;
                                        let fup = new peergos.shared.user.fs.FileWrapper.FileUploadProperties(fileProps.name, callbacks.supplier(() => reader),
                                            (fileProps.size_0 - (fileProps.size_0 % Math.pow(2, 32))) / Math.pow(2, 32), fileProps.size_0, java.util.Optional.empty(), java.util.Optional.empty(), false,
                                            true, x => {});
                                        fileUploadList.push(fup);
                                        if (filesProcessedCounter == files.length) {
                                            let basePath = that.installAppFromFolder;
                                            let relativePath = directoryEntry.path.substring(basePath.length);
                                            let pathList = peergos.client.JsUtil.asList(relativePath.split('/').filter(n => n.length > 0));
                                            let filePropsList = peergos.client.JsUtil.asList(fileUploadList);
                                            let folderUP = new peergos.shared.user.fs.FileWrapper.FolderUploadProperties(pathList, filePropsList);
                                            accumulator.push(folderUP);
                                            that.gatherDataFilesRecursively(directoryEntries, index +1, future, accumulator);
                                        }
                                });
                            });
                        }
                    });
                }
            }
        },
        copyAssetsFolder(appName) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            if (this.archiveReader != null) {
                this.gatherArchiveFolder('assets').thenApply(folders => {
                    if (folders == null) {
                        future.complete(false);
                    } else {
                        that.copyAllDataFiles(folders.length == 0 ? [] : peergos.client.JsUtil.asList(folders), appName)
                            .thenApply(res => future.complete(res));
                    }
                }).exceptionally(throwable => {
                    console.log('unable to copy app assets. error: ' + throwable.getMessage());
                    future.complete(false);
                    return null;
                });
                return future;
            }
            let appFolderPath = "/" + this.context.username + "/.apps/" + appName;
            this.context.getByPath(this.installAppFromFolder + '/assets').thenApply(srcAssetsDirOpt => {
                if (srcAssetsDirOpt.ref != null) {
                    that.context.getByPath(appFolderPath).thenApply(destAppDirOpt => {
                        srcAssetsDirOpt.ref.copyTo(destAppDirOpt.ref, that.context)
                            .thenApply(function () {
                                future.complete(true);
                            }).exceptionally(function (throwable) {
                                console.log('unable to copy app assets. error: ' + throwable.getMessage());
                                future.complete(false);
                            });
                    });
                }else {
                    future.complete(false);
                }
            });
            return future;
        },
        deleteAssetsFolder(appName) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            let folderPath = "/" + this.context.username + "/.apps/" + appName;
            this.context.getByPath(folderPath).thenApply(appDirOpt => {
                if (appDirOpt.ref != null) {
                    appDirOpt.ref.getChild('assets', that.context.crypto.hasher, that.context.network).thenApply(assetsFolderToDeleteOpt => {
                        if (assetsFolderToDeleteOpt.ref != null) {
                            that.removeFile(folderPath + '/assets', assetsFolderToDeleteOpt.ref, appDirOpt.ref).thenApply(res => {
                                future.complete(true);
                            });
                        } else {
                            future.complete(true);
                        }
                    });
                }else {
                    future.complete(false);
                }
            });
            return future;
        },
        removeFile: function(filename, file, parent) {
            let future = peergos.shared.util.Futures.incomplete();
            let that = this;
            let filePath = peergos.client.PathUtils.directoryToPath(filename.split('/').filter(n => n.length > 0));
            file.remove(parent, filePath, this.context).thenApply(function(b){
                future.complete(true);
            }).exceptionally(function(throwable) {
                console.log('Unexpected error: ' + throwable);
                future.complete(false);
            });
            return future;
        },
        copyAppFiles: function(appDataFiles, app, displayName, chatId, appIconBase64, isUpdateInstall) {
            let future = peergos.shared.util.Futures.incomplete();
            let that = this;
            this.deleteAssetsFolder(app).thenApply(res => {
                that.copyAssetsFolder(app).thenApply(res2 => {
                    that.copyAllDataFiles(appDataFiles, app, displayName).thenApply(res3 => {
                        if (res && res2 && res3) {
                            that.updateAppManifest(app, displayName, chatId, appIconBase64).thenApply(function(props){
                                that.appProperties = props;
                                that.showSpinner = false;
                                that.spinnerMessage = "";
                                that.registerApp(that.appProperties);
                                that.showMessage("Installed App: " + displayName);
                                that.indicateAppInstallSuccess(app);
                                that.close();
                                future.complete(true);
                            });
                        } else {
                            future.complete(false);
                        }
                    });
                });
            });
            return future;
        },
        copyAllDataFiles: function(appDataFiles, app, displayName) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            if (appDataFiles.length == 0) {
                future.complete(true);
            } else {
                var commitWatcher = callbacks.supplier(function() {
                    return true;
                });
                let folderStream = appDataFiles.stream();
                let resumeFileUpload = function(f) {
                    let resumeFuture = peergos.shared.util.Futures.incomplete();
                    resumeFuture.complete(true);
                    return resumeFuture;
                }
                let destinationPath = "/" + this.context.username + "/.apps/" + app;
                this.context.getByPath(destinationPath).thenApply(appDirOpt => {
                    appDirOpt.ref.uploadSubtree(folderStream, that.getMirrorBatId(appDirOpt.ref), that.context.network,
                        that.context.crypto, that.context.getTransactionService(),
                        f => resumeFileUpload(f),
                        f => peergos.shared.util.Futures.of(true),
                        commitWatcher, transfers.never).thenApply(res => {
                            future.complete(true);
                        }).exceptionally(function (throwable) {
                            console.log('Unable to install App. Error: ' +  + throwable.getMessage());
                            future.complete(false);
                        });
                });
            }
            return future;
        },
        updateAppManifest: function(appName, appDisplayName, chatId, appIconBase64) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            let manifest = this.archiveReader != null ? peergos.shared.util.Futures.of(this.appPropsFile) :
                this.context.getByPath(this.installAppFromFolder + '/peergos-app.json').thenApply(propsFileOpt => propsFileOpt.ref);
            manifest.thenApply(propsFile => {
                that.readJSONFile(propsFile).thenApply(props => {
                    props.source = props.source.length > 0 ? props.source : that.installAppFromFolder;
                    if (that.isTemplateApp) {
                        props.name = appName;
                        if (appDisplayName.length > 0) {
                            props.displayName = appDisplayName;
                        }
                        if (chatId != null && chatId.length > 0) {
                            props.chatId = chatId;
                        }
                        if (appIconBase64 != null && appIconBase64.length > 0) {
                            props.templateIconBase64 = appIconBase64;
                        }
                    }
                    let encoder = new TextEncoder();
                    let uint8Array = encoder.encode(JSON.stringify(props, null, 2));
                    let bytes = convertToByteArray(uint8Array);
                    let reader = new peergos.shared.user.fs.AsyncReader.ArrayBacked(bytes);
                    let filename = 'peergos-app.json';
                    that.context.getByPath("/" + that.context.username + "/.apps/" + appName).thenApply(appDirOpt => {
                          appDirOpt.get().uploadFileJS(filename, reader, 0, bytes.byteLength,
                              true, that.getMirrorBatId(appDirOpt.get()), that.context.network, that.context.crypto, function (len) { },
                              that.context.getTransactionService(), f => peergos.shared.util.Futures.of(true),
                              transfers.never
                          ).thenApply(function (res) {
                              future.complete(props);
                          }).exceptionally(function (throwable) {
                              console.log('unable to update manifest: ' + filename + ' error: ' + throwable.getMessage());
                              future.complete(props);
                          })
                    });
                });
            });
            return future;
        },
        showMessage: function(message) {
            this.$toast(message)
        },
        showError: function(message) {
            this.$toast.error(message, {timeout:false});
        }
    }
}
</script>
<style>
.app-install {
	display: flex;
	flex-direction: column;
	gap: 14px;
}

.app-install__version {
	color: var(--pg-muted);
	font-size: var(--text-small);
}

.app-install__permissions {
	margin: 0;
	padding-left: 18px;
}

.app-install__note {
	margin: 0;
	font-size: 15px;
}
</style>
