const ProgressBar = require("../../components/drive/ProgressBar.vue");
const i18n = require("../../i18n/index.js");
const transfers = require("../transfers/index.js");

// Address Book as published in Custom Apps, before it came with Peergos, in the menu
const isCustomAppsAddressBook = props => props.name == "addressbook" && props.author == "peergos";

module.exports = {
    data() {
        return {
            currentAppSchema: "1"
        };
    },
    mixins:[i18n],
    computed: {
        ...Vuex.mapState([
        "context",
        "sandboxedApps",
        'mirrorBatId',
        ])
    },
  methods: {
      initSandboxedApps() {
          let that = this;
          let future = peergos.shared.util.Futures.incomplete();
          let register = appDirectories => that.loadAllAppProperties(appDirectories).thenApply(sandboxedAppsPropsList => {
              that.registerApps(sandboxedAppsPropsList);
              // Registering is what marks the apps loaded, so with none to register - when the only
              // one was the Custom Apps Address Book, which the launcher now leaves out - nothing
              // would, and the launcher and the app installer would wait for good
              if (sandboxedAppsPropsList.length == 0)
                  that.$store.commit("SET_SANDBOXED_APPS", []);
              future.complete(true);
          });
          // the apps can't be listed: none this session, rather than a launcher and an app
          // installer that wait for good (and no default app written over ones not seen)
          let unlisted = t => {
              console.log(t);
              that.$toast.error(that.translate("SANDBOX.APPS.UNREAD"), {timeout: false, id: 'apps-unread'});
              that.$store.commit("SET_SANDBOXED_APPS", []);
              future.complete(false);
              return null;
          };
          this.context.getByPath(this.context.username + "/.apps").thenApply(appsDirOpt => {
              if (appsDirOpt.ref != null) {
                  appsDirOpt.get().getChildren(that.context.crypto.hasher, that.context.network).thenApply(children => {
                      register(children.toArray());
                  }).exceptionally(unlisted);
              } else {
                  // an account made outside the web ui has no .apps until it first signs in here, and
                  // with nothing loaded the launcher and the app installer wait for good. Load it as an
                  // empty one, which installs the default app
                  register([]);
              }
          }).exceptionally(unlisted);
          return future;
      },
      convertPermissionToHumanReadable: function(permission) {
          if (permission === 'STORE_APP_DATA') {
              return this.translate("SANDBOX.APP.DATA");
          } else if (permission === 'EDIT_CHOSEN_FILE') {
              return this.translate("SANDBOX.EDIT.FILE");
          } else if (permission === 'READ_CHOSEN_FOLDER') {
              return this.translate("SANDBOX.READ.FOLDER");
          } else if (permission === 'EXCHANGE_MESSAGES_WITH_FRIENDS') {
              return this.translate("SANDBOX.MESSAGES");
          } else if (permission === 'USE_MAILBOX') {
              return this.translate("SANDBOX.MAILBOX");
          } else if (permission === 'MANAGE_CONTACTS') {
              return this.translate("SANDBOX.CONTACTS");
          } else if (permission === 'ACCESS_PROFILE_PHOTO') {
              return this.translate("SANDBOX.PROFILE.PHOTO");
          } else if (permission === 'CSP_UNSAFE_EVAL') {
              return this.translate("SANDBOX.UNSAFE");
          } else {
              this.$toast.error(this.translate("SANDBOX.UNSAFE") + ': ' + permission, {timeout:false});
          }
      },
      isString: function(x) { //https://stackoverflow.com/a/9436948
        return typeof x === 'string' || x instanceof String;
      },
      verifyJSONFile: function(file, appPath) {
          let that = this;
          let future = peergos.shared.util.Futures.incomplete();
          this.readJSONFile(file).thenApply(props => {
              let that = this;
              if (props == null) {
                  future.complete({props: null, errors: ['Unable to read peergos-app.json. See console for details']});
              } else {
                  let errors = [];
                  let mandatoryFields = ["displayName", "description", "launchable"];
                  let stringFields = ["displayName", "description", "version", "author", "appIcon", "source", "template", "chatId", "templateIconBase64"];
                  let existingCreateMenuItems = ["upload files","upload folder","new folder","new file", "new app"];
                  let validPermissions = ["STORE_APP_DATA", "EDIT_CHOSEN_FILE", "READ_CHOSEN_FOLDER",
                    "EXCHANGE_MESSAGES_WITH_FRIENDS", "USE_MAILBOX", "MANAGE_CONTACTS", "ACCESS_PROFILE_PHOTO", "CSP_UNSAFE_EVAL"];
                  let validTemplateValues = ["messaging", "messaging-instance"];
                  // these share .apps/<name> with built-in data, which uninstalling an app would delete
                  let reservedAppNames = ["calendar", "contacts", "launcher", "htmlviewer"];
                  // the sandbox gives the app named "chat" every conversation no other app created
                  let storeOnlyAppNames = ["chat"];
                  let fromAppStore = that.isString(appPath) && appPath.startsWith("/peergos/recommended-apps/");
                  mandatoryFields.forEach(field => {
                      if (props[field] == null) {
                          errors.push("Missing property " + field);
                      }
                  });
                  stringFields.forEach(field => {
                      let prop = props[field];
                      if (!that.isString(prop)) {
                          errors.push("Property not of type String: " + field);
                      }
                  });
                  if (errors.length == 0) {
                      if (props.schemaVersion != this.currentAppSchema) {
                          errors.push("Invalid schemaVersion property. Must be: " + this.currentAppSchema);
                      }
                        if (!(props.permissions.constructor === Array)) {
                            errors.push("Invalid App Permissions. Must be an array. Can be empty []");
                        } else {
                            props.permissions.forEach(permission => {
                                let permissionIndex = validPermissions.findIndex(v => v === permission);
                                if (permissionIndex == -1) {
                                    errors.push("Invalid permission: " + permission);
                                }
                            });
                        }
                        // in the menu now, where a copy installed from Custom Apps wouldn't be shown
                        if (isCustomAppsAddressBook(props)) {
                            errors.push("Address Book is part of Peergos now: open it from the menu");
                        } else if (!that.isString(props.name) || !/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(props.name)) {
                            // it is the app's folder name and part of its chat ids
                            errors.push("Invalid name property. Use only letters, digits, dash and underscore");
                        } else if (reservedAppNames.includes(props.name.toLowerCase())) {
                            errors.push("Invalid name property. The name '" + props.name + "' is reserved");
                        } else if (storeOnlyAppNames.includes(props.name.toLowerCase()) && !fromAppStore) {
                            errors.push("Invalid name property. The name '" + props.name + "' is reserved for the App Store app");
                        }
                        if (props.displayName.length > 25) {
                            errors.push("Invalid displayName property. Length must not exceed 25 characters");
                        }
                        if (!that.validateDisplayName(props.displayName)) {
                            errors.push("Invalid displayName property. Use only alphanumeric characters plus dash and underscore");
                        }
                      const versionStr = props.version;
                      try {
                        peergos.shared.util.Version.parse(versionStr);
                      } catch {
                          errors.push("Invalid version property. Must be of format: major.minor.patch-suffix");
                      }
                      if (props.description.length > 100) {
                          errors.push("Invalid description property. Length must not exceed 100 characters");
                      }
                      if (!(typeof props.launchable == "boolean")) {
                          errors.push("Invalid launchable property. Must have boolean value of true or false");
                      }
                      if (!(typeof props.folderAction == "boolean")) {
                          errors.push("Invalid folderAction property. Must have boolean value of true or false");
                      }
                      if (props.author.length > 32) {
                          errors.push("Invalid Author property. Length must not exceed 32 characters");
                      }
                      if (props.source.length > 256) {
                          errors.push("Invalid Source property. Length must not exceed 256 characters");
                      }
                      if (!(props.newFileExtensions.constructor === Array)) {
                          errors.push("Invalid newFileExtensions property. Must be an array. Can be empty []");
                      } else {
                          let newFileExtensions = [];
                          props.newFileExtensions.forEach(newFileExtension => {
                              var ok = true;
                              if (newFileExtension.extension == null || !that.isString(newFileExtension.extension)) {
                                  errors.push("Invalid newFileExtensions property. Expecting extension property");
                                  ok = false;
                              }
                              if (newFileExtension.name == null || !that.isString(newFileExtension.name)) {
                                  errors.push("Invalid newFileExtensions property. Expecting name property");
                                  ok = false;
                              }
                              if (ok) {
                                  newFileExtensions.push({extension: newFileExtension.extension.toLowerCase(), name: newFileExtension.name});
                              }
                          });
                          props.newFileExtensions = newFileExtensions;
                      }
                      if (!(props.fileExtensions.constructor === Array)) {
                          errors.push("Invalid fileExtensions property. Must be an array. Can be empty []");
                      } else {
                          props.fileExtensions.forEach(extension => {
                              if (!that.isString(extension)) {
                                  errors.push("Invalid fileExtensions property. Element value not of type String");
                              }
                          });
                      }
                      if (!(props.mimeTypes.constructor === Array)) {
                          errors.push("Invalid mimeTypes property. Must be an array. Can be empty []");
                      } else {
                          props.mimeTypes.forEach(mimeType => {
                              if (!that.isString(mimeType)) {
                                  errors.push("Invalid mimeTypes property. Element value not of type String");
                              }
                          });
                      }
                      if (!(props.fileTypes.constructor === Array)) {
                          errors.push("Invalid fileTypes property. Must be an array. Can be empty []");
                      } else {
                          props.fileTypes.forEach(fileType => {
                              if (!that.isString(fileType)) {
                                  errors.push("Invalid fileTypes property. Element value not of type String");
                              }
                          });
                      }
                      that.validateTile(props, errors);
                      if (props.template.length > 0) {
                          let templateIndex = validTemplateValues.findIndex(v => v === props.template);
                          if (templateIndex == -1) {
                              errors.push("Invalid template type: " + props.template);
                          } else {
                              let permissionIndex = props.permissions.findIndex(v => v === "EXCHANGE_MESSAGES_WITH_FRIENDS");
                              if (permissionIndex == -1) {
                                  errors.push("Template App must have permission: EXCHANGE_MESSAGES_WITH_FRIENDS");
                              }
                              if (props.appIcon.length == 0) {
                                  errors.push("Template App must have an AppIcon");
                              }
                          }
                      }
                  }
                    if (errors.length == 0 && appPath != null) {
                      that.validateAppIconImage(props.appIcon, appPath, errors).thenApply(isIconOK => {
                          future.complete({props:props, errors: errors});
                      });
                    } else {
                      future.complete({props:props, errors: errors});
                    }
              }
          });
          return future;
      },
      // A tile runs on other people's files as the feed scrolls, so its page must
      // be a plain path inside the app and it only covers types named explicitly.
      validateTile: function(props, errors) {
          let tile = props.tile;
          if (tile == null)
              return;
          if (typeof tile !== 'object' || Array.isArray(tile)) {
              errors.push("Invalid tile property. Must be an object with a page property");
              return;
          }
          let page = tile.page;
          if (!this.isString(page) || page.length > 128 || !page.endsWith('.html')
                  || !/^[A-Za-z0-9_-][A-Za-z0-9_.\/-]*$/.test(page)
                  || page.split('/').some(part => part == '' || part == '.' || part == '..')) {
              errors.push("Invalid tile.page property. Must be a relative path to an html file inside the app");
          }
          if (tile.height != null && !(Number.isInteger(tile.height) && tile.height >= 64 && tile.height <= 480)) {
              errors.push("Invalid tile.height property. Must be a whole number from 64 to 480");
          }
          if (props.folderAction) {
              errors.push("Invalid tile property. A folder action cannot have a tile");
          }
          let named = list => list.filter(v => v != '*' && v.trim().length > 0).length > 0;
          if (!named(props.fileExtensions) && !named(props.mimeTypes) && !named(props.fileTypes)) {
              errors.push("Invalid tile property. A tile needs fileExtensions, mimeTypes or fileTypes other than *");
          }
      },
      validateAppIconImage: function(iconFilename, appPath, errors) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            if (iconFilename.length == 0) {
                future.complete(true);
            } else {
                this.context.getByPath(appPath + '/assets/').thenApply(assetsDirOpt => {
                    if (assetsDirOpt.ref == null) {
                        errors.push("Invalid App icon. App assets directory not found");
                        future.complete(false);
                    } else {
                        assetsDirOpt.get().getChild(iconFilename, that.context.crypto.hasher, that.context.network).thenApply(function(iconFileOpt) {
                            if (iconFileOpt.ref == null) {
                                errors.push("Invalid App icon. Image file not found: " + iconFilename); //Image format not supported?");
                                future.complete(false);
                            } else {
                                let type = iconFileOpt.ref.props.getType();
                                if(type != 'image') {
                                    errors.push("Invalid App icon. Image format not supported");
                                    future.complete(false);
                                } else {
                                    future.complete(true);
                                }
                            }
                        });
                    }
                });
            }
            return future;
      },
      validateDisplayName: function(displayName) {
          if (displayName === '')
              return false;
          if (displayName.includes('.') || displayName.includes('..'))
              return false;
          if (!displayName.match(/^[a-z\d\-_\s]+$/i)) {
              return false;
          }
          return true;
      },
      readJSONFile: function(file) {
          let future = peergos.shared.util.Futures.incomplete();
          if (file == null) {
                future.complete(null);
          } else {
              let fileProps = file.getFileProperties();
              var low = fileProps.sizeLow();
              if (low < 0) low = low + Math.pow(2, 32);
              let size = low + (fileProps.sizeHigh() * Math.pow(2, 32));
              // composed, so that a read failing anywhere reaches the handler at the end
              file.getInputStream(this.context.network, this.context.crypto, fileProps.sizeHigh(), fileProps.sizeLow(), (progress) => {}).thenCompose(reader => {
                  let data = convertToByteArray(new Int8Array(size));
                  return reader.readIntoArray(data, 0, data.length).thenApply(read => {
                      try {
                          let props = JSON.parse(new TextDecoder().decode(data));
                          if (props.schemaVersion == null) {
                              props.schemaVersion = this.currentAppSchema;
                          }
                          if (props.version == null) {
                              props.version = "0.0.1";
                          }
                          if (props.source == null) {
                              props.source = "";
                          }
                          if (props.author == null) {
                              props.author = "";
                          }
                          if (props.folderAction == null) {
                              props.folderAction = false;
                          }
                          if (props.appIcon == null) {
                              props.appIcon = '';
                          }
                          if (props.template == null) {
                              props.template = '';
                          }
                          if (props.chatId == null) {
                              props.chatId = '';
                          }
                          if (props.templateIconBase64 == null) {
                              props.templateIconBase64 = '';
                          }
                          if (props.newFileExtensions == null) {
                              props.newFileExtensions = [];
                          }
                          if (props.fileExtensions == null) {
                              props.fileExtensions = [];
                          }
                          if (props.mimeTypes == null) {
                              props.mimeTypes = [];
                          }
                          if (props.fileTypes == null) {
                              props.fileTypes = [];
                          }
                          if (props.permissions == null) {
                              props.permissions = [];
                          }
                          if (props.tile === undefined) {
                              props.tile = null;
                          }
                          props.name = props.name != null ? props.name : props.displayName.replaceAll(' ', '').toLowerCase().trim();
                          future.complete(props);
                      } catch (ex) {
                          console.log(ex);
                          future.complete(null);
                      }
                  });
              }).exceptionally(throwable => {
                  // the answer a manifest that doesn't parse gets, rather than none at all, which
                  // leaves whoever asked waiting for good
                  console.log(throwable);
                  future.complete(null);
                  return null;
              });
          }
          return future;
      },
        readAppProperties: function(appName, appFolderLocation) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            let fromRecommendedApps = appFolderLocation != null && appFolderLocation == "/peergos/recommended-apps/";
            let folderLocation = appFolderLocation != null && appFolderLocation.length > 0 ? appFolderLocation : this.context.username + "/.apps/";
            this.context.getByPath(folderLocation + appName).thenApply(appDirOpt => {
                if (appDirOpt.ref != null) {
                    appDirOpt.get().getChild("peergos-app.json", that.context.crypto.hasher, that.context.network).thenApply(function(propFileOpt) {
                        if (propFileOpt.ref == null) {
                            console.log('peergos-app.json not found! App: ' + appName);
                            future.complete(null);
                        } else {
                            let props = propFileOpt.ref.getFileProperties();
                            that.readJSONFile(propFileOpt.ref).thenApply(res => {
                                if (res == null) {
                                    console.log('Properties not found! App: ' + appName);
                                    future.complete(null);
                                } else {
                                    future.complete(res);
                                }
                            });
                        }
                    }).exceptionally(t => future.completeExceptionally(t));
                } else {
                    console.log('App directory not found! App: ' + appName);
                    future.complete(null);
                }
            }).exceptionally(t => future.completeExceptionally(t));
            return future;
        },
      readAllAppProperties: function(appDirectories) {
          let that = this;
          let accumulator = [];
          let future = peergos.shared.util.Futures.incomplete();
          let appCount = appDirectories.length;
          // the default app, if it isn't there: on a first sign-in, or after one that couldn't write
          // it. Read back once written, so it has the defaults every other app gets from readJSONFile:
          // installing a template app looks at every installed app's template
          let done = () => accumulator.some(p => p.name == "htmlviewer") ? future.complete(accumulator) :
            that.installDefaultApp().thenApply(written => written == null ?
                future.complete(accumulator) :
                that.readAppProperties(written.name).thenApply(props => {
                    if (props != null)
                        accumulator.push(props);
                    future.complete(accumulator);
                }).exceptionally(t => future.complete(accumulator)));
          if (appCount == 0) {
            done();
          } else {
              // an app whose manifest can't be reached is left out, as one that can't be read is
              let counted = res => {
                  if (res == null) {
                    appCount = appCount -1;
                  } else {
                    accumulator.push(res);
                  }
                  if (accumulator.length == appCount) {
                      done();
                  }
              };
              appDirectories.forEach(currentApp => {
                  currentApp.getChild("peergos-app.json", this.context.crypto.hasher, this.context.network).thenApply(function(propFileOpt) {
                      that.readJSONFile(propFileOpt.ref).thenApply(counted);
                  }).exceptionally(t => counted(null));
              });
          }
          return future;
      },
      installDefaultApp: function() {
          let that = this;
          let path = ".apps/htmlviewer";
          let appDir = peergos.client.PathUtils.directoryToPath(path.split('/'));
          // composed, so that a failure anywhere reaches the handler at the end
          return this.context.getByPath("/" + this.context.username).thenCompose(rootOpt =>
              rootOpt.get().getOrMkdirs(appDir, that.context.network, true, that.mirrorBatId, that.context.crypto)).thenCompose(dir => {
                let encoder = new TextEncoder();
                let props = {"schemaVersion": "1", "displayName": "HTML Viewer", "name": "htmlviewer",
                    "version": "1.0.0-initial", "author": "peergos", "folderAction": false,
                    "description": "for viewing HTML files", "source": "",
                    "launchable": false,
                    "fileExtensions": [], "mimeTypes": [], "fileTypes": [], "permissions": []
                };
                let uint8Array = encoder.encode(JSON.stringify(props, null, 2));
                let bytes = convertToByteArray(uint8Array);
                let reader = new peergos.shared.user.fs.AsyncReader.ArrayBacked(bytes);
                return dir.uploadFileJS("peergos-app.json", reader, 0, bytes.byteLength,
                    true, that.mirrorBatId, that.context.network, that.context.crypto, function (len) { },
                    that.context.getTransactionService(), f => peergos.shared.util.Futures.of(true),
                    transfers.never
                ).thenApply(res => props);
          }).exceptionally(t => {
              // the apps load without it, rather than wait for it for the rest of the session
              console.log(t);
              return null;
          });
      },
      loadAllAppProperties: function(appDirectoryNames) {
          var appDirectories = appDirectoryNames.filter(n => n.getName() != "calendar" &&
                                    n.getName() != "contacts" && n.getName() != "launcher");
          let future = peergos.shared.util.Futures.incomplete();
          this.readAllAppProperties(appDirectories).thenApply(props => {
              // the same app on the same contacts as the menu's, so it isn't shown a second time.
              // Its files stay, for an older Peergos elsewhere that still opens it from there.
              future.complete(props.filter(p => ! isCustomAppsAddressBook(p)));
          });
          return future;
      },
        registerApps: function(sandboxedAppsPropsList) {
            let that = this;
            sandboxedAppsPropsList.forEach(props => {
                that.registerApp(props);
            });
        },
        deRegisterApp: function(app) {
            let appFileExtensionRegistrationMap = new Map();
            let appMimeTypeRegistrationMap = new Map();
            let appFileTypeRegistrationMap = new Map();

            let appFileExtensionWildcardRegistrationList =
                    this.sandboxedApps.appFileExtensionWildcardRegistrationList.filter(entry => entry.name != app.name);
            let appMimeTypeWildcardRegistrationList =
                    this.sandboxedApps.appMimeTypeWildcardRegistrationList.filter(entry => entry.name != app.name);
            let appFileTypeWildcardRegistrationList =
                    this.sandboxedApps.appFileTypeWildcardRegistrationList.filter(entry => entry.name != app.name);

            let appsInstalled = this.sandboxedApps.appsInstalled.slice();
            let appIndex = appsInstalled.findIndex(v => v.name === app.name);
            if (appIndex > -1) {
                appsInstalled.splice(appIndex, 1);
                this.$store.commit("SET_SANDBOXED_APPS", appsInstalled);
            }
            this.sandboxedApps.appFileExtensionRegistrationMap.forEach(function(value, key) {
                let updatedList = [];
                value.forEach(entry => {
                    if (entry.name != app.name) {
                        updatedList.push(entry);
                    }
                });
                if (updatedList.length > 0) {
                    appFileExtensionRegistrationMap.set(key, updatedList);
                }
            });
            this.sandboxedApps.appMimeTypeRegistrationMap.forEach(function(value, key) {
                let updatedList = [];
                value.forEach(entry => {
                    if (entry.name != app.name) {
                        updatedList.push(entry);
                    }
                });
                if (updatedList.length > 0) {
                    appMimeTypeRegistrationMap.set(key, updatedList);
                }
            });
            this.sandboxedApps.appFileTypeRegistrationMap.forEach(function(value, key) {
                let updatedList = [];
                value.forEach(entry => {
                    if (entry.name != app.name) {
                        updatedList.push(entry);
                    }
                });
                if (updatedList.length > 0) {
                    appFileTypeRegistrationMap.set(key, updatedList);
                }
            });
            this.$store.commit("SET_FILE_EXTENSION_REGISTRATIONS", appFileExtensionRegistrationMap);
            this.$store.commit("SET_MIMETYPE_REGISTRATIONS", appMimeTypeRegistrationMap);
            this.$store.commit("SET_FILETYPE_REGISTRATIONS", appFileTypeRegistrationMap);

            this.$store.commit("SET_FILE_EXTENSION_WILDCARD_REGISTRATIONS", appFileExtensionWildcardRegistrationList);
            this.$store.commit("SET_MIMETYPE_WILDCARD_REGISTRATIONS", appMimeTypeWildcardRegistrationList);
            this.$store.commit("SET_FILETYPE_WILDCARD_REGISTRATIONS", appFileTypeWildcardRegistrationList);
        },
        registerApp: function(props) {
            var appsInstalled = this.sandboxedApps.appsInstalled.slice();
            let appIndex = appsInstalled.findIndex(v => v.name === props.name);
            if (appIndex > -1) {
                this.deRegisterApp(props);
            }
            appsInstalled = this.sandboxedApps.appsInstalled.slice();
            let appFileExtensionRegistrationMap = new Map(this.sandboxedApps.appFileExtensionRegistrationMap);
            let appMimeTypeRegistrationMap = new Map(this.sandboxedApps.appMimeTypeRegistrationMap);
            let appFileTypeRegistrationMap = new Map(this.sandboxedApps.appFileTypeRegistrationMap);

            let appFileExtensionWildcardRegistrationList = this.sandboxedApps.appFileExtensionWildcardRegistrationList.slice();
            let appMimeTypeWildcardRegistrationList = this.sandboxedApps.appMimeTypeWildcardRegistrationList.slice();
            let appFileTypeWildcardRegistrationList = this.sandboxedApps.appFileTypeWildcardRegistrationList.slice();

            let editPermission = props.permissions.filter(p => p == 'EDIT_CHOSEN_FILE').length > 0;
            let contextMenuText = editPermission ? 'Edit in ' + props.displayName : 'View in ' + props.displayName;

            let hasFileExtensions = props.fileExtensions.length > 0
                && props.fileExtensions[0].trim().length > 0
                && props.fileExtensions[0] != '*';
            let createFile = editPermission && hasFileExtensions;
            let openFile = props.launchable && !props.folderAction && !createFile
                && (props.fileExtensions.length > 0 || props.mimeTypes.length > 0 || props.fileTypes.length > 0);
            let openFileFilters = {fileExtensions: props.fileExtensions, mimeTypes: props.mimeTypes, fileTypes: props.fileTypes};
            let primaryFileExtension = hasFileExtensions ? props.fileExtensions[0] : '';

            let item = {name: props.name, displayName: props.displayName,
                createFile: createFile, openFile: openFile, openFileFilters: openFileFilters, launchable: props.launchable,
                folderAction: props.folderAction, appIcon: props.appIcon, contextMenuText: contextMenuText,
                source: props.source, version: props.version, createFile: createFile, primaryFileExtension: primaryFileExtension,
                templateIconBase64: props.templateIconBase64, chatId: props.chatId, template : props.template, newFileExtensions: props.newFileExtensions,
                tile: props.tile};

            appsInstalled.push(item);
            props.fileExtensions.forEach(extension => {
                if (extension == '*') {
                    appFileExtensionWildcardRegistrationList.push(item);
                } else {
                    let currentMapping = appFileExtensionRegistrationMap.get(extension);
                    if (currentMapping == null) {
                        currentMapping = [item];
                    } else {
                        currentMapping.push(item);
                    }
                    appFileExtensionRegistrationMap.set(extension.toLowerCase(), currentMapping);
                }
            });
            props.mimeTypes.forEach(mimeType => {
                if (mimeType == '*') {
                    appMimeTypeWildcardRegistrationList.push(item);
                } else {
                    let currentMapping = appMimeTypeRegistrationMap.get(mimeType);
                    if (currentMapping == null) {
                        currentMapping = [item];
                    } else {
                        currentMapping.push(item);
                    }
                    appMimeTypeRegistrationMap.set(mimeType, currentMapping);
                }
            });
            props.fileTypes.forEach(fileType => {
                if (fileType == '*') {
                    appFileTypeWildcardRegistrationList.push(item);
                } else {
                    let currentMapping = appFileTypeRegistrationMap.get(fileType);
                    if (currentMapping == null) {
                        currentMapping = [item];
                    } else {
                        currentMapping.push(item);
                    }
                    appFileTypeRegistrationMap.set(fileType, currentMapping);
                }
            });
            this.$store.commit("SET_FILE_EXTENSION_REGISTRATIONS", appFileExtensionRegistrationMap);
            this.$store.commit("SET_MIMETYPE_REGISTRATIONS", appMimeTypeRegistrationMap);
            this.$store.commit("SET_FILETYPE_REGISTRATIONS", appFileTypeRegistrationMap);

            this.$store.commit("SET_FILE_EXTENSION_WILDCARD_REGISTRATIONS", appFileExtensionWildcardRegistrationList);
            this.$store.commit("SET_MIMETYPE_WILDCARD_REGISTRATIONS", appMimeTypeWildcardRegistrationList);
            this.$store.commit("SET_FILETYPE_WILDCARD_REGISTRATIONS", appFileTypeWildcardRegistrationList);

            this.$store.commit("SET_SANDBOXED_APPS", appsInstalled);
        },
  }
}
