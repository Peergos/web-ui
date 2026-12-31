<template>
	<article class="app-view calendar-view">
		<AppHeader>
			<template #primary>
				<h1>{{ translate("CALENDAR.TITLE") }}</h1>
			</template>
		</AppHeader>
		<main>
            <Spinner v-if="showSpinner && ! showConfirm" :message="spinnerMessage"></Spinner>
	    <iframe id="calendar-iframe" :src="frameSrc" allow="clipboard-write" style="width:100%; flex:1; min-height:0" frameBorder="0"></iframe>
            <Choice
                v-if="showChoice"
                v-on:hide-choice="showChoice = false"
                :choice_message='choice_message'
                :choice_body="choice_body"
                :choice_consumer_func="choice_consumer_func"
                :choice_options="choice_options">
            </Choice>
            <AppPrompt
                v-if="showPrompt"
                v-on:hide-prompt="showPrompt = false"
                :message="prompt_message"
                :placeholder="prompt_placeholder"
                :max_input_size="prompt_max_input_size"
                :value="prompt_value"
                :consumer_func="prompt_consumer_func"/>
            <Confirm
                v-if="showConfirm"
                v-on:hide-confirm="showConfirm = false"
                :confirm_message='confirm_message'
                :confirm_body="confirm_body"
                :consumer_cancel_func="confirm_consumer_cancel_func"
                :consumer_func="confirm_consumer_func">
            </Confirm>
            <!-- Sharing is a privileged action, so it happens here rather than in
                 the frame: the app can ask for this dialog, but every recipient,
                 every link and every revocation is chosen in Peergos' own UI. -->
            <Share
                v-if="showShare"
                v-on:hide-share-with="closeShare"
                v-on:update-files="updateSharedFile()"
                :data="sharedWithData"
                :fromApp="true"
                :displayName="shareDisplayName"
                :allowReadWriteSharing="true"
                :allowCreateSecretLink="true"
                :autoOpenSecretLink="true"
                :files="filesToShare"
                :path="pathToShare"
                :followernames="followernames"
                :friendnames="friendnames"
                :groups="groups">
            </Share>
		</main>
	</article>
</template>

<script>
const callbacks = require("../mixins/callbacks/index.js");
const AppHeader = require("../components/AppHeader.vue");
const Choice = require('../components/choice/Choice.vue');
const Confirm = require("../components/confirm/Confirm.vue");
const ProgressBar = require("../components/drive/ProgressBar.vue");
const AppPrompt = require("../components/prompt/AppPrompt.vue");
const Share = require("../components/drive/DriveShare.vue");
const Spinner = require("../components/spinner/Spinner.vue");
const i18n = require("../i18n/index.js");
const transfers = require("../mixins/transfers/index.js");
const names = require("../mixins/names/index.js");

const routerMixins = require("../mixins/router/index.js");
const offlineMixin = require("../mixins/offline/index.js");

// Reminders outlive this view: opening the drive should not cancel an alarm
// the user set in the calendar, and a view is destroyed the moment it is
// switched away from. They are replaced whenever the app sends a new list, and
// each one checks at fire time that the account it was armed for is still the
// one signed in.
let reminderTimers = [];
let reminderGeneration = 0;

module.exports = {
    components: {
        Choice,
        Confirm,
		AppHeader,
		ProgressBar,
		AppPrompt,
		Share,
		Spinner
	},
	data: function() {
        return {
            // read once: rebinding it on a theme change would reload the app and lose
            // whatever is open in it, and the host's ping carries later changes
            frameSrc: null,
            APPS_DIR_NAME: '.apps',
            CALENDAR_DIR_NAME: 'calendar',
            DATA_DIR_NAME: 'data',
            CALENDAR_FILE_EXTENSION: '.ics',
            // Entries someone else owns, kept as a snapshot of their file beside a pointer
            // back to it. Flat like tasks/, and read in full on every load.
            SHARED_DIR_NAME: 'shared',
            CONFIG_FILENAME: 'App.config',
            NEW_CALENDAR_FILENAME: 'calendar.inf',
            // A sweep walks every stored month so the app can search and
            // export the whole calendar, not just the months the grid has
            // fetched. Caps are generous but finite: a walk is bounded work,
            // never an open-ended crawl of someone's whole history.
            MAX_SWEEP_MONTHS: 600,
            MAX_SWEEP_EVENTS: 50000,
            MAX_SWEEP_QUEUE: 4,
            SWEEP_READS_AT_ONCE: 4,
            sweepToken: 0,
            sweepActive: null,
            sweepQueue: [],
            // Bumped for every load, so buckets read for a load the app has
            // already replaced are dropped rather than posted into it.
            loadToken: 0,
            // Year asks for a dozen months at once: read two at a time, or the month on screen,
            // read with the load, is drawn behind them
            additionalQueue: [],
            additionalReading: 0,
            // What the frame was last sent, so a frame that comes up after it can be given
            // the same thing rather than nothing at all.
            lastLoad: null,
            // the text of each entry's file by its path, as the app was given it or last saved it - see
            // writeEntry; null for one deleted here
            entryTexts: Object.create(null),
            // the entries whose save was not made, while more is queued for them - see queueForEntry
            takenBack: Object.create(null),
            // An entry a link asked to open, such as a reminder tapped on the phone, held until
            // the frame has been sent the calendars it lives in.
            requestedEntry: null,
            // When the frame was last given a mail draft: see openMailDraft.
            lastMailDraft: 0,
            // Both undone in beforeUnmount: the window outlives this view.
            messageListener: null,
            shareRetry: null,
            // Writes this host has started and not yet seen land, by entry id. A share
            // request for an entry can arrive while its own write is still in flight.
            pendingWrites: Object.create(null),
            // the imports still uploading - see saveAllEvents and afterWritesSettle
            bulkImports: [],
            // each shared calendar's folder as resolveCalendarWritability found it, for the
            // load that follows - see updateCalendarList
            writabilityProbes: Object.create(null),
            listenerRetry: null,
            // the start failed (offline, say) and is to be tried again when the connection is back
            startRetry: false,
            showSpinner: false,
            // Whether the view is working, apart from whether it is saying so: the spinner
            // waits before appearing and lingers once up, so it answers "is anything on
            // screen", not "has this finished". Anything that needs the second one - the
            // browser tests wait here before signing out mid-write - reads this.
            busy: false,
            spinnerTimer: null,
            spinnerShownAt: 0,
            spinnerMessage: "",
            calendarProperties: null,
            showPrompt: false,
            prompt_message: '',
            prompt_placeholder: '',
            prompt_max_input_size: null,
            prompt_value: '',
            prompt_consumer_func: () => {},
            showConfirm: false,
            confirm_message: "",
            confirm_body: "",
            confirm_consumer_cancel_func: () => {},
            confirm_consumer_func: () => {},
            showChoice: false,
            choice_message: '',
            choice_body: '',
            choice_consumer_func: () => {},
            choice_options: [],
            isIframeInitialised: false,
            importFile: null,
            // its name, which the app's import question shows
            importFilename: null,
            // numbers each import's progress bar, and names the last one raised - see saveAllEvents
            bulkImportCount: 0,
            bulkImportBar: null,
            // The one file a secret link to an entry grants, kept so a writable one can be
            // written back through the capability it arrived with.
            linkedFile: null,
            // The path the opened entry came from and how old it was, which is what a
            // snapshot of someone else's entry points back at.
            openedFilePath: null,
            openedFileStamp: null,
            importCalendarPath: null,
            owner: null,
            loadCalendarAsGuest: false,
            isCalendarReadOnly: false,
            hasEmail: false,
            // The share dialog's own state; nothing in the frame writes to it.
            showShare: false,
            shareDisplayName: '',
            sharedWithData: {read_shared_with_users: [], edit_shared_with_users: []},
            filesToShare: [],
            pathToShare: []
        }
    },
	computed: {
		...Vuex.mapState([
			'context',
			'socialData',
			'isDark',
		]),
		...Vuex.mapGetters([
			'isSecretLink',
			'getPath',
			'currentFilename',
			'currentTheme',
		]),
		followernames: function() {
			return this.socialData.followers;
		},
		friendnames: function() {
			return this.socialData.friends;
		},
		groups: function() {
			return {groupsNameToUid: this.socialData.groupsNameToUid,
				groupsUidToName: this.socialData.groupsUidToName};
		},
	},
	watch: {
	    // the start that failed offline is tried again as soon as the connection is back
	    '$store.state.offline': function(isOffline) {
		if (! isOffline && this.startRetry)
		    this.startCalendar();
	    },
		isDark() {
			this.postMessage({type: 'setTheme', currentTheme: this.currentTheme});
		}
	},
	mixins:[routerMixins, i18n, offlineMixin],
    created() {
        let that = this;
        this.frameSrc = this.frameUrl();
        // Until the start has succeeded, the frame's refresh is a request to try it again.
        this.messageListener = function (e) {
            if (e.origin !== "null" && e.origin !== that.frameDomain()) return;
            if (that.startRetry && e.data != null && e.data.type === 'refresh')
                that.startCalendar();
        };
        window.addEventListener('message', this.messageListener);
        this.startCalendar();
    },
	mounted(){
        document.body.style.overflow = 'hidden';
        window.addEventListener('hashchange', this.onHashChange);
    },
    beforeUnmount(){
        document.body.style.overflow = '';
        window.removeEventListener('hashchange', this.onHashChange);
        this.cancelSweeps();
        clearTimeout(this.listenerRetry);
        clearTimeout(this.shareRetry);
        clearTimeout(this.spinnerTimer);
        if (this.messageListener != null) {
            window.removeEventListener('message', this.messageListener);
            this.messageListener = null;
        }
    },
    methods: {
    /** The app's folder and the calendars' properties, then the listener for the frame. If
     *  that cannot be read (offline, say) the spinner comes down and the reason is said, and
     *  it is tried again when the connection is back or the frame asks for a refresh, rather
     *  than a spinner, or an empty grid, for good. */
    startCalendar: function() {
        let that = this;
        this.startRetry = false;
        this.displaySpinner();
        let failed = function(t) {
            that.startRetry = true;
            that.removeSpinner();
            that.$toast.error(that.translate(that.noteOffline(t) ? 'CALENDAR.OFFLINE' : 'CALENDAR.ERROR.LOAD'), {timeout: false, id: 'calendar-start'});
            return null;
        };
        this.getInputParameters().thenApply(inputParameters => {
            that.loadInputParameters(inputParameters).thenApply(loadedParameters => {
                if (loadedParameters == null) {
                    // a shared calendar's path or file that could not be reached is tried again too
                    that.startRetry = that.$store.state.offline;
                    that.removeSpinner();
                } else {
                    that.importFile = loadedParameters.importFile;
                    that.importFilename = loadedParameters.importFilename || null;
                    that.importCalendarPath = loadedParameters.importCalendarPath;
                    that.owner = loadedParameters.owner;
                    that.hasEmail = loadedParameters.hasEmail;
                    that.loadCalendarAsGuest = that.isSecretLink;
                    that.isCalendarReadOnly = that.isSecretLink && !loadedParameters.isWritable;
                    peergos.shared.user.App.init(that.context, "calendar").thenApply(calendar => {
                        if (that.loadCalendarAsGuest) {
                            that.$toast.dismiss('calendar-start');
                            that.startListener(calendar);
                        } else {
                            that.getPropertiesFile(calendar).thenApply(props => {
                                that.calendarProperties = props;
                                that.$toast.dismiss('calendar-start');
                                that.startListener(calendar)
                            }).exceptionally(failed);
                        }
                    }).exceptionally(failed);
                }
            }).exceptionally(failed);
        });
    },
    getInputParameters: function() {
        let that = this;
        let future = peergos.shared.util.Futures.incomplete();
        const props = this.getPropsFromUrl() || {};
        const args = props.args || {};
        this.requestedEntry = this.entryFromArgs(args);
        // a link that only names the app means the user's own calendars
        if (props.path == null && this.context != null && ! this.isSecretLink)
            props.path = this.context.username;

        let filename = args.filename;
        let isFile = filename != null && filename.length > 0;
        if (!isFile) {
            //loading calendar from left hand menu + shared calendar importing
            future.complete({path: props.path, filename: null});
        } else {
            //shared calendar item importing
            future.complete({path: props.path, filename: filename});
        }
        return future;
    },
    loadInputParameters: function(inputParameters) {
      let future = peergos.shared.util.Futures.incomplete();
      if (inputParameters == null) {
        future.complete(null);
        return future;
      }
      let path = inputParameters.path
      let filename = inputParameters.filename;
      let query = new URLSearchParams(window.location.search)
      let hasEmail = query.get("email") == "true";
      let that = this;
      if (filename == null) {
            if (path == that.context.username) {
                future.complete({importFile: null, importCalendarPath: null,
                    owner: that.context.username, hasEmail: hasEmail, isWritable: true});
            } else {
                that.context.getByPath(path).thenApply(dirOpt => {
                    if (! dirOpt.isPresent()) {
                        that.$toast.error(that.translate('CALENDAR.ERROR.LOAD'), {timeout:false});
                        future.complete(null);
                    } else {
                        let dir = dirOpt.get();
                        let dirParts = path.split('/').filter(s => s.length > 0);
                        future.complete({importFile: null, importCalendarPath: path,
                            owner: dirParts[0], hasEmail: hasEmail, isWritable: dir.isWritable()});
                    }
                }).exceptionally(function(throwable) {
                    that.$toast.error(that.translate(that.noteOffline(throwable) ? 'CALENDAR.OFFLINE' : 'CALENDAR.ERROR.LOAD'), {timeout:false});
                    future.complete(null);
                    return null;
                });
            }
      } else {
            that.context.getByPath(path + (path.endsWith("/") ? "" : '/') + filename).thenApply(fileOpt => {
                if (! fileOpt.isPresent()) {
                    that.$toast.error(that.translate('CALENDAR.ERROR.LOAD.FILE'), {timeout:false});
                    future.complete(null);
                    return;
                }
                let file = fileOpt.get();
                that.linkedFile = file;
                let props = file.getFileProperties();
                that.openedFilePath = path + (path.endsWith("/") ? "" : '/') + filename;
                that.openedFileStamp = that.sharedStamp(props);
                that.readFileText(file).thenApply(function(text) {
                    future.complete({importFile: text, importFilename: filename, importCalendarPath: null,
                        owner: file.getOwnerName(), hasEmail: hasEmail, isWritable: file.isWritable()});
                    return null;
                }).exceptionally(function(throwable) {
                    that.$toast.error(that.translate('CALENDAR.ERROR.LOAD.FILE'), {timeout:false});
                    future.complete(null);
                    return null;
                });
            }).exceptionally(function(throwable) {
                that.$toast.error(that.translate(that.noteOffline(throwable) ? 'CALENDAR.OFFLINE' : 'CALENDAR.ERROR.LOAD.FILE'), {timeout:false});
                future.complete(null);
                return null;
            });
      }
      return future;
    },
    getFileSize: function(props) {
            var low = props.sizeLow();
            if (low < 0) low = low + Math.pow(2, 32);
            return low + (props.sizeHigh() * Math.pow(2, 32));
    },
    frameUrl: function() {
        let theme = this.$store.getters.currentTheme;
        return this.frameDomain() + "/apps/calendar/index.html"
            + (theme ? "?theme=" + encodeURIComponent(theme) : "");
    },
    frameDomain: function() {
        return window.location.protocol + "//calendar." + window.location.host;
    },
    // Targeted at the frame's own origin rather than '*': these messages
    // carry the user's event contents and freshly minted secret links, and
    // frameUrl() builds the iframe's src from this same origin, so it can
    // never be anything else.
    postMessage: function(obj) {
    	var iframe = document.getElementById("calendar-iframe");
        // The view can be torn down with messages still to send - a sweep
        // being cancelled on the way out, say. Without this the retry below
        // reschedules itself against a frame that no longer exists.
        if (iframe == null) {
            return;
        }
        if (this.isIframeInitialised) {
            iframe.contentWindow.postMessage(obj, this.frameDomain());
        } else {
            let that = this;
            this.sendPing(iframe);
            window.setTimeout(function() {that.postMessage(obj);}, 30);
        }
    },
    sendPing: function(iframe) {
        let theme = this.$store.getters.currentTheme;
        iframe.contentWindow.postMessage({type: 'ping', currentTheme: theme, hasEmail: this.hasEmail}, this.frameDomain());
    },
    initialiseIFrameCommunication: function(iframe, callback, retryCount){
        if (this.isIframeInitialised) {
            callback();
        } else {
            if (retryCount == 0) {
                this.$toast.error("Unable to register service worker. Calendar will not work offline. \nTo enable offline usage, allow 3rd party cookies for " + window.location.protocol + "//[*]." + window.location.host + "\n Note: this is not tracking", {timeout:false});
                callback();
            }else {
                let that = this;
                this.sendPing(iframe);
                window.setTimeout(function() {that.initialiseIFrameCommunication(iframe, callback, retryCount - 1);}, 20);
            }
        }
    },
    startListener: function(calendar) {
	    var that = this;
	    var iframe = document.getElementById("calendar-iframe");
	    if (iframe == null) {
    		this.listenerRetry = setTimeout(function(){that.startListener(calendar)}, 1000);
	    	return;
	    }
        // One shape in both directions: `type` names the message and the rest
        // is its payload. Built without a prototype, so a message naming
        // "constructor" finds nothing to call.
        let handlers = Object.assign(Object.create(null), {
            pong: function() { that.isIframeInitialised = true; },
            // A frame announcing itself after we have already sent a load is a new document
            // in that frame: what we sent went to the one before it and is not coming back.
            // Send the whole load again, to whoever is in there now.
            hello: function() {
                let repeat = that.isIframeInitialised && that.lastLoad != null;
                that.isIframeInitialised = true;
                if (repeat) {
                    that.load(calendar, that.lastLoad.year, that.lastLoad.month);
                }
            },
            save: function(data) { that.saveEvent(calendar, data); },
            saveLinked: function(data) { that.saveLinkedEntry(data); },
            // In the same lane as everything else addressed to one entry: a second save
            // starting before the first had written the snapshot would read the old one
            // and refuse itself as somebody else's change.
            saveShared: function(data) {
                that.queueForEntry(that.sharedLane(data), function(done) {
                    that.saveSharedEntry(calendar, data, done);
                });
            },
            deleteShared: function(data) {
                that.queueForEntry(that.sharedLane(data), function(done) {
                    that.deleteSharedEntry(calendar, data, done);
                });
            },
            saveAll: function(data) { that.saveAllEvents(calendar, data); },
            delete: function(data) { that.deleteEvent(calendar, data); },
            deleteCalendar: function(data) { that.deleteCalendar(calendar, data); },
            emptyCalendar: function(data) { that.emptyCalendar(calendar, data); },
            removeSpinner: function() { that.removeSpinner(); },
            downloadIcs: function(data) { that.downloadIcsFile(data.filename, data.item); },
            emailEvent: function(data) { that.emailEvent(data); },
            sweep: function(data) { that.requestSweep(calendar, data); },
            loadAdditional: function(data) {
                let when = that.requestedMonth(data);
                if (when != null) that.loadAdditional(calendar, when.year, when.month);
            },
            reminders: function(data) { that.scheduleReminders(data.items); },
            // Read the store again from scratch: another device, a CalDAV
            // client or the phone's own calendar can have written since this
            // was opened, and nothing announces that.
            refresh: function(data) {
                let now = new Date();
                let when = that.requestedMonth(data) || {year: now.getFullYear(), month: now.getMonth() + 1};
                // A save still being written would be read back as missing, so it is waited for, under
                // the spinner, which keeps the pointer off the calendar: an entry opened meanwhile
                // would have the load land under its form.
                that.displaySpinner();
                that.afterWritesSettle(function() {
                    // the view was left while it waited
                    if (that.messageListener == null)
                        return;
                    // a save that lands takes its spinner down
                    that.displaySpinner();
                    // behind a link there is no list of calendars to read again, only the calendar it leads to
                    if (that.loadCalendarAsGuest && that.importCalendarPath != null) {
                        that.loadCalendars(calendar, when.year, when.month);
                        return;
                    }
                    that.getPropertiesFile(calendar).thenApply(function(props) {
                        that.calendarProperties = props;
                        that.load(calendar, when.year, when.month);
                    }).exceptionally(function(t) {
                        // A refresh reads; a failure here is not a save that went wrong.
                        that.removeSpinner();
                        that.showMessage(true, that.translate('CALENDAR.ERROR.LOAD'));
                        return null;
                    });
                });
            },
            requestAddCalendar: function(data) { that.addCalendarRequest(calendar, data.newColor, data.newName, data.requestId); },
            listCalendarIds: function(data) { that.listCalendarIds(calendar, data); },
            requestRenameCalendar: function(data) { that.renameCalendarRequest(calendar, data.calendar, data.newName); },
            requestCalendarColorChange: function(data) { that.calendarColorChangeRequest(calendar, data.calendarName, data.newColor); },
            openShare: function(data) { that.openShareDialog(data); },
            openLink: function(data) { that.openLinkRequest(data.url); },
            openMail: function(data) { that.openMailDraft(data.subject, data.body); }
        });
        // The `e.source` identity check is what actually gates this: only the
        // calendar frame's own window can be the source, whatever origin it
        // reports. "null" is accepted alongside the real origin because a
        // host embedding this page in a sandboxed context reports an opaque
        // one. Everything past this point is untrusted input and is validated
        // before use - see isSafeEventId/eventDirPath.
        // Kept so leaving the view can take it back off the window - a view
        // opened twice would otherwise leave the first listener behind.
        if (this.messageListener != null)
            window.removeEventListener('message', this.messageListener);
        this.messageListener = function (e) {
            if (e.origin !== "null" && e.origin !== that.frameDomain()) return;
            if (e.source !== iframe.contentWindow) return;
            let handler = e.data == null ? null : handlers[e.data.type];
            if (handler != null) handler(e.data);
        };
        window.addEventListener('message', this.messageListener);
        let date = new Date();
        let year = 1900 + date.getYear();
        let month = date.getMonth() + 1;
        that.initialiseIFrameCommunication(iframe, function(){
            if (that.importFile != null) {
                that.importICSFile(calendar, year, month);
            } else if (that.importCalendarPath != null) {
                if (that.loadCalendarAsGuest) {
                    let pathArr = that.importCalendarPath.split('/').filter(n => n.length > 0)
                    let calendarDirectory = pathArr[pathArr.length - 1];
                    that.readCalendarFile(calendar, that.owner, calendarDirectory).thenApply(function(json) {
                        that.calendarProperties = new Object();
                        that.calendarProperties.calendars = [];
                        // A writable secret link is the other way a calendar
                        // we do not own can be edited.
                        that.calendarProperties.calendars.push({name: json.name, owner: that.owner,
                           directory: calendarDirectory, color: json.color,
                           writable: !that.isCalendarReadOnly});
                       that.loadCalendars(calendar, year, month);
                    });
                } else {
                    that.importSharedCalendar(calendar, year, month);
                }
            } else {
                that.load(calendar, year, month);
            }
        }, 500);
	},
    // The same rules wherever a calendar's name is entered. It is only ever shown - its folder
    // is a random id - so any language will do, up to 64 characters: see names.shownName for
    // what is refused. Null means it was refused, with the reason on screen unless nothing was
    // given at all.
    acceptableCalendarName: function(supplied) {
        if (names.blank(supplied)) {
            return null;
        }
        let name = names.shownName(supplied);
        if (name == null || name.length > 64) {
            this.showMessage(true, this.translate('CALENDAR.INVALID.NAME'));
            return null;
        }
        return name;
    },

    calendarNameTaken: function(name) {
        if (! this.calendarExists(name)) {
            return false;
        }
        this.showMessage(true, this.nameExistsMessage(name));
        return true;
    },

    // Both calendar prompts ask the same question under the same rules: a name that is
    // allowed, not the one it already had, and not one another calendar is using.
    // `accepted` runs on the tick after the prompt closes, with the name it settled on.
    askForCalendarName: function(startingFrom, suppliedName, accepted) {
        let that = this;
        this.preparePrompt(startingFrom);
        this.prompt_consumer_func = function(answer) {
            if (answer === null || answer === startingFrom)
                return;
            let newName = that.acceptableCalendarName(answer);
            if (newName == null)
                return;
            setTimeout(function() {
                if (! that.calendarNameTaken(newName))
                    accepted(newName);
            });
        };
        this.askOrUseName(suppliedName);
    },
    renameCalendarRequest: function(calendar, calendarItem, suppliedName) {
        let that = this;
        this.askForCalendarName(calendarItem.name, suppliedName, function(newName) {
            let calendarToChange = that.findCalendar(calendarItem.name);
            if (calendarToChange == null)
                return;
            let previousName = calendarItem.name;
            calendarToChange.name = newName;
            calendarItem.name = newName;
            that.displaySpinner();
            that.updatePropertiesFile(calendar, that.calendarProperties).thenApply(res => {
                that.removeSpinner();
                that.postMessage({type: 'respondRenameCalendar', calendar: calendarItem});
            }).exceptionally(function(throwable) {
                calendarToChange.name = previousName;
                calendarItem.name = previousName;
                that.removeSpinner();
                that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE'));
                return null;
            });
        });
    },
    // `requestId` comes with a calendar an import makes to fill, which waits for an answer
    // either way: so every refusal and failure is answered too, as `failed`.
    addCalendarRequest: function(calendar, newColor, suppliedName, requestId) {
        let that = this;
        let refuse = function() {
            if (typeof requestId === 'number') {
                that.postMessage({type: 'respondAddCalendar', requestId: requestId, failed: true});
            }
        };
        if (!this.isHexColor(newColor)) {
            refuse();
            return;
        }
        if (typeof requestId === 'number') {
            let checked = suppliedName == null ? null : this.acceptableCalendarName(String(suppliedName));
            if (checked == null || this.calendarNameTaken(checked)) {
                refuse();
                return;
            }
        }
        this.askForCalendarName("", suppliedName, function(newName) {
            that.displaySpinner();
            let dirName = that.generateDirectoryName();
            let entry = {name: newName, directory: dirName, color: newColor, shareable: true};
            that.calendarProperties.calendars.push(entry);
            let failed = function(throwable) {
                that.dropCalendarEntry(entry);
                that.removeSpinner();
                that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE'));
                refuse();
                return null;
            };
            // Both chains are guarded rather than one: the inner future is
            // not returned, so a failure there never reaches the outer one.
            that.createCalendarFile(calendar, dirName, {name: newName, color: newColor}).thenApply(done => {
                that.updatePropertiesFile(calendar, that.calendarProperties).thenApply(res => {
                    that.removeSpinner();
                    that.postMessage({type: 'respondAddCalendar', newName: newName, newColor: newColor, requestId: requestId});
                }).exceptionally(failed);
            }).exceptionally(failed);
        });
    },
    preparePrompt: function(value) {
        this.prompt_placeholder = this.translate('CALENDAR.NEW.NAME');
        this.prompt_value = value;
        this.prompt_message = this.translate('CALENDAR.ENTER.NAME');
        this.prompt_max_input_size = 20;
    },
    // The app collects the name in its own modal, so a name that arrived with the request
    // runs straight through the checks rather than being asked for a second time.
    askOrUseName: function(suppliedName) {
        if (suppliedName != null && suppliedName.length > 0) {
            this.prompt_consumer_func(suppliedName);
            return;
        }
        this.showPrompt = true;
    },
    // A month named by the frame reaches a stored path, so it is read as a
    // number in range before it gets there rather than concatenated as it
    // arrived - the same guard eventDirPath applies on the way in.
    requestedMonth: function(data) {
        let year = parseInt(data.year, 10);
        let month = parseInt(data.month, 10);
        if (!(year >= 1 && year <= 9999) || !(month >= 1 && month <= 12)) {
            return null;
        }
        return {year: year, month: month};
    },
    // A colour crosses the frame boundary and is written into a file other
    // clients read, so the privileged half decides what a colour is rather
    // than trusting the app's own field to have been used.
    isHexColor: function(x) {
        return this.isString(x) && /^#[0-9a-f]{6}$/i.test(x);
    },
    isString: function(x) {
        return typeof x === 'string' || x instanceof String;
    },
    calendarColorChangeRequest: function(calendar, calendarName, newColor) {
        let that = this;
        if (!this.isHexColor(newColor)) {
            return;
        }
        let changed = null;
        let previousColor = null;
        for (var i=0;i < that.calendarProperties.calendars.length; i++) {
            let entry = that.calendarProperties.calendars[i];
            if (entry.name == calendarName) {
                changed = entry;
                previousColor = entry.color;
                entry.color = newColor;
                break;
            }
        }
        that.displaySpinner();
        that.updatePropertiesFile(calendar, that.calendarProperties).thenApply(res => {
            that.removeSpinner();
            that.postMessage({type: 'respondCalendarColorChange', calendarName: calendarName, newColor: newColor});
        }).exceptionally(function(throwable) {
            if (changed != null)
                changed.color = previousColor;
            that.removeSpinner();
            that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE'));
            return null;
        });
    },
    //https://stackoverflow.com/questions/105034/how-to-create-guid-uuid
    generateDirectoryName: function() {
      return ([1e7]+-1e3+-4e3+-8e3+-1e11).replace(/[018]/g, c =>
        (c ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> c / 4).toString(16)
      ).substring(0, 8);
    },
    importICSFile: function(calendar, year, month) {
        let that = this;
        if (that.loadCalendarAsGuest) {
            that.postMessage({type: 'importICSFile', contents: that.importFile,
                isSharedWithUs: that.owner != that.context.username, loadCalendarAsGuest: that.loadCalendarAsGuest,
                username: that.context.username, confirmImport: that.confirmImport,
                writable: !that.isCalendarReadOnly && that.linkedFile != null });
        } else if (that.owner != null && that.owner != that.context.username) {
            // Someone else's entry. Kept as a snapshot of their file beside a pointer to
            // it, so their later changes can reach it - a copy in a month of our own never
            // hears from them again. Where that cannot be done it is imported as before.
            let asBefore = function() {
                that.loadCalendars(calendar, year, month, {contents: that.importFile, filename: that.importFilename,
                    isSharedWithUs: true, loadCalendarAsGuest: false,
                    username: that.context.username});
            };
            that.snapshotSharedEntry(calendar).thenApply(function(kept) {
                if (kept) {
                    that.loadCalendars(calendar, year, month);
                } else {
                    asBefore();
                }
                return null;
            }).exceptionally(function(throwable) {
                asBefore();
                return null;
            });
        } else {
            let importCalendarEventParams = {contents: that.importFile,
                filename: that.importFilename,
                isSharedWithUs: false,
                loadCalendarAsGuest: that.loadCalendarAsGuest,
                username: that.context.username };
            this.loadCalendars(calendar, year, month, importCalendarEventParams);
        }
    },
    // --- Whole-calendar sweep ---------------------------------------------
    // Search and export need every stored month, not only the ones the grid
    // has fetched. The walk lists what actually exists - year directories,
    // then month directories - reads one month at a time and streams each
    // back as it lands, so results appear progressively and a big calendar
    // never blocks the view. Every accepted request gets exactly one
    // `sweepDone`, whatever fails along the way, so the app is never left
    // waiting on a reply that will not come.
    requestSweep: function(calendar, data) {
        let requestId = data.requestId;
        if (typeof requestId !== 'number' || !isFinite(requestId)) {
            return;
        }
        let reason = data.reason == 'export' ? 'export' : 'search';
        let job = {calendar: calendar, requestId: requestId, reason: reason, targets: [], dirs: {},
            months: 0, events: 0, failed: 0, capped: false, ended: false};
        let all = this.calendarProperties == null ? [] : this.calendarProperties.calendars;
        if (data.calendarName == null) {
            job.targets = all.slice();
        } else {
            // Fail closed on an unknown name, exactly as the save, delete and
            // share paths do - a name that resolves to nothing is answered,
            // not guessed at.
            job.targets = all.filter(function(c) { return c.name == data.calendarName; });
            if (job.targets.length == 0) {
                job.failed = 1;
                this.finishSweep(job, 'unknown-calendar');
                return;
            }
        }
        // Bounded queue: a user hammering the search box or the export item
        // cannot pile up walks faster than they finish.
        if (this.sweepQueue.length >= this.MAX_SWEEP_QUEUE) {
            job.failed = 1;
            this.finishSweep(job, 'busy');
            return;
        }
        // Raised on the way in rather than when the walk starts: an export
        // queued behind a search sweep would otherwise look like a click
        // that did nothing at all.
        if (reason == 'export') {
            this.displaySpinner();
        }
        this.sweepQueue.push(job);
        this.runNextSweep();
    },

    finishSweep: function(job, error) {
        this.postMessage({type: 'sweepDone', requestId: job.requestId, reason: job.reason,
            months: job.months, events: job.events, failed: job.failed,
            capped: job.capped, error: error == null ? null : error});
    },

    runNextSweep: function() {
        let that = this;
        if (this.sweepActive != null || this.sweepQueue.length == 0) {
            return;
        }
        let job = this.sweepQueue.shift();
        job.token = this.sweepToken;
        this.sweepActive = job;
        this.sweepListCalendar(job, 0, [], function(months) {
            that.sweepReadMonths(job, months);
        });
    },

    endSweep: function(job, error) {
        if (! this.answerSweep(job, error)) {
            return;
        }
        if (this.sweepActive === job) {
            this.sweepActive = null;
        }
        this.runNextSweep();
    },

    // Answers a job exactly once, whichever way it ends, and lifts the spinner
    // an export raised. Returns whether this call was the one that ended it.
    answerSweep: function(job, error) {
        if (job.ended) {
            return false;
        }
        job.ended = true;
        if (job.reason == 'export') {
            this.removeSpinner();
        }
        this.finishSweep(job, error);
        return true;
    },

    // The app that asked has thrown away the state it would have used the
    // answer for, so stop walking and answer everything still outstanding.
    cancelSweeps: function() {
        let that = this;
        this.sweepToken++;
        let queued = this.sweepQueue.splice(0, this.sweepQueue.length);
        let active = this.sweepActive;
        this.sweepActive = null;
        if (active != null) {
            that.answerSweep(active, 'cancelled');
        }
        queued.forEach(function(job) { that.answerSweep(job, 'cancelled'); });
    },

    // Every entry id stored in one calendar - its months, `recurring` and `tasks` - for the
    // import question to say how many of a file's entries are already here, months the grid
    // has not loaded included. Names only: nothing is read. Answered once, as `calendarIds`; a
    // directory that cannot be listed counts as empty, as an unknown calendar does - the save
    // still leaves alone whatever turns out to be stored already.
    listCalendarIds: function(calendar, data) {
        let that = this;
        let requestId = data.requestId;
        if (typeof requestId !== 'number' || !isFinite(requestId)) {
            return;
        }
        let cal = this.findCalendar(data.calendarName);
        let reply = function(ids) {
            that.postMessage({type: 'calendarIds', requestId: requestId, ids: ids});
        };
        if (cal == null) {
            reply([]);
            return;
        }
        let ids = [];
        let list = function(parts) {
            let future = peergos.shared.util.Futures.incomplete();
            let path = peergos.client.PathUtils.directoryToPath(cal.directory.split('/').concat(parts));
            calendar.dirInternal(path, cal.owner).thenApply(function(names) {
                future.complete(names.toArray([]).map(function(n) { return String(n); }));
            }).exceptionally(function(t) {
                future.complete([]);
                return null;
            });
            return future;
        };
        let take = function(names) {
            names.forEach(function(name) {
                if (name.endsWith(that.CALENDAR_FILE_EXTENSION)) {
                    ids.push(name.substring(0, name.length - that.CALENDAR_FILE_EXTENSION.length));
                }
            });
        };
        // Listed twelve at a time, as many months as a year view asks for at once, rather than
        // one after another: six years of months a tenth of a second away took 17s one at a
        // time and under 3s like this, and with no limit at all a calendar decades deep would
        // send hundreds of requests at once for no gain.
        let queue = [];
        let listing = 0;
        let next = function() {
            while (listing < 12 && queue.length > 0) {
                let parts = queue.shift();
                listing++;
                list(parts).thenApply(function(names) {
                    listing--;
                    if (parts.length == 1 && that.isSweepYear(parts[0])) {
                        names.filter(that.isSweepMonth).forEach(function(month) { queue.push([parts[0], month]); });
                    } else {
                        take(names);
                    }
                    if (listing == 0 && queue.length == 0) {
                        reply(ids);
                    } else {
                        next();
                    }
                    return null;
                });
            }
        };
        list([]).thenApply(function(top) {
            queue.push(['recurring'], ['tasks']);
            top.filter(that.isSweepYear).forEach(function(year) { queue.push([year]); });
            next();
            return null;
        });
    },

    // Directory names are data from the store, so they are matched against
    // the same bounds eventDirPath() writes with rather than trusted.
    isSweepYear: function(name) {
        let n = parseInt(name, 10);
        return /^[0-9]{1,4}$/.test(name) && n >= 1 && n <= 9999;
    },

    isSweepMonth: function(name) {
        let n = parseInt(name, 10);
        return /^[0-9]{1,2}$/.test(name) && n >= 1 && n <= 12;
    },

    sweepListCalendar: function(job, index, months, done) {
        let that = this;
        if (job.token !== this.sweepToken) {
            this.endSweep(job, 'cancelled');
            return;
        }
        if (index >= job.targets.length) {
            done(months);
            return;
        }
        let cal = job.targets[index];
        let next = function() { that.sweepListCalendar(job, index + 1, months, done); };
        job.dirs[cal.name] = this.calendarDirectory(cal);
        this.directoryNames(job.dirs[cal.name]).thenApply(function(names) {
            // Year directories only: `recurring` and `tasks` sit beside them
            // and are already sent in full at startup.
            let years = names.filter(that.isSweepYear)
                .sort(function(a, b) { return parseInt(b, 10) - parseInt(a, 10); });
            // An export is a copy of everything kept, so it reads the folders beside the
            // years too. A search leaves them alone: they are already in the app's memory,
            // and what the walk is for there is the months that are not. Reading them makes
            // an export say what is stored rather than what this session happens to hold -
            // an entry another device wrote since it opened is in one and not the other.
            if (job.reason === 'export') {
                months.push({cal: cal, dir: 'recurring'});
                months.push({cal: cal, dir: 'tasks'});
            }
            that.sweepListYears(job, cal, years, 0, months, next);
        }).exceptionally(function(t) { job.failed++; next(); });
    },

    sweepListYears: function(job, cal, years, index, months, done) {
        let that = this;
        if (job.token !== this.sweepToken) {
            this.endSweep(job, 'cancelled');
            return;
        }
        if (index >= years.length) {
            done();
            return;
        }
        let year = years[index];
        let next = function() { that.sweepListYears(job, cal, years, index + 1, months, done); };
        this.directoryNames(this.descend(job.dirs[cal.name], [year])).thenApply(function(names) {
            names.filter(that.isSweepMonth)
                .sort(function(a, b) { return parseInt(b, 10) - parseInt(a, 10); })
                .forEach(function(month) { months.push({cal: cal, year: year, month: month}); });
            next();
        }).exceptionally(function(t) { job.failed++; next(); });
    },

    // The months read a few at a time, and their batches posted in the order they were
    // listed: read one after another, every month waited out its own round trips, and a
    // search over some years of entries took as long as all of them put together.
    sweepReadMonths: function(job, months) {
        let that = this;
        let next = 0, reading = 0, posted = 0;
        let read = {};
        let post = function() {
            while (posted < months.length && read[posted] !== undefined) {
                let entry = months[posted];
                let items = read[posted];
                delete read[posted];
                posted++;
                if (items == null) {
                    continue;
                }
                job.months++;
                job.events += items.length;
                // Sent even when empty: an empty month is how the app
                // learns that entries another device deleted are gone.
                let batch = {type: 'sweepBatch', requestId: job.requestId,
                    calendarName: entry.cal.name, items: items};
                // The folders beside the years belong to no month, and saying they did
                // would have the app mark a month read that was never looked at.
                if (entry.dir == null) {
                    batch.yearMonth = parseInt(entry.year, 10) * 12 + (parseInt(entry.month, 10) - 1);
                }
                that.postMessage(batch);
            }
        };
        let more = function() {
            if (job.token !== that.sweepToken) {
                that.endSweep(job, 'cancelled');
                return;
            }
            if (posted >= months.length) {
                that.endSweep(job, null);
                return;
            }
            if (job.months >= that.MAX_SWEEP_MONTHS || job.events >= that.MAX_SWEEP_EVENTS) {
                job.capped = true;
                that.endSweep(job, null);
                return;
            }
            while (reading < that.SWEEP_READS_AT_ONCE && next < months.length) {
                let index = next++;
                let entry = months[index];
                let parts = entry.dir != null ? [entry.dir] : [entry.year, entry.month];
                reading++;
                let settled = function(items) {
                    reading--;
                    read[index] = items;
                    post();
                    more();
                    return null;
                };
                that.readEntriesIn(entry.cal.name, that.descend(job.dirs[entry.cal.name], parts))
                    .thenApply(settled)
                    // a month that could not be read is counted and passed over
                    .exceptionally(function(t) { job.failed++; return settled(null); });
            }
        };
        more();
    },

    loadAdditional: function(calendar, year, month) {
        let that = this;
        this.additionalQueue.push({year: year, month: month});
        let next = function() {
            while (that.additionalReading < 2 && that.additionalQueue.length > 0) {
                // the latest asked for first: a year paged to is read before the ones paged past
                let each = that.additionalQueue.pop();
                // one read for a load since replaced is dropped, rather than putting back what that
                // load read again; the load starts the count again
                let token = that.loadToken;
                let reading = that.getCalendarEventsForMonth(each.year, each.month);
                that.additionalReading++;
                reading.exceptionally(function(t) { return null; }).thenApply(function(events) {
                    if (token !== that.loadToken)
                        return null;
                    that.additionalReading--;
                    if (events != null)
                        that.postMonthEvents(each.year, each.month, events, false);
                    next();
                    return null;
                });
            }
        };
        next();
    },
    postMonthEvents: function(year, month, eventsThisMonth, isLoadBucket) {
        this.postMessage({type: 'loadAdditional', currentMonth: eventsThisMonth,
            yearMonth: year * 12 + (month - 1), loadBucket: isLoadBucket});
    },
    importSharedCalendar: function(calendar, year, month) {
        let that = this;
        let calendarDirectory = this.importCalendarPath.substring(this.importCalendarPath.lastIndexOf('/') +1);
        let existingCalendar = this.getCalendarForDirectory(calendarDirectory, this.owner);
        // However the import ends, the calendar still has to be loaded: only a load shell
        // fills the frame, and without one it has nothing to put an entry in.
        if (existingCalendar != null) {
            that.showMessage(true, that.translate("CALENDAR.ALREADY.IMPORTED").replace("$NAME", existingCalendar.name));
            that.load(calendar, year, month);
        } else {
            this.readCalendarFile(calendar, this.owner, calendarDirectory).thenApply(function(json) {
               that.removeSpinner();
               // the answer can take any time: the load after it asks again
               that.writabilityProbes = Object.create(null);
               that.confirmImportCalendar(json.name,
                   () => {
                        that.showConfirm = false;
                        that.importCalendar(calendar, year, month, calendarDirectory, json.name, json.color);
                   },
                   () => { that.showConfirm = false; that.load(calendar, year, month); }
               );
               return null;
            }).exceptionally(function(throwable) {
               that.showMessage(true, that.translate('CALENDAR.ERROR.LOAD'));
               that.load(calendar, year, month);
               return null;
            });
        }
    },
    importCalendar: function(calendar, year, month, directory, name, color) {
        let that = this;
        that.displaySpinner();
        let calendarName = name;
        var currentCalendarName = '' + calendarName;
        //make sure names are unique
        var done = false;
        var counter = 1;
        while (!done) {
            if (!that.calendarExists(currentCalendarName)) {
                done = true;
            } else {
                currentCalendarName = calendarName + ' (' + counter + ')';
                counter++;
            }
        }
        // The list is updated in memory before the file is written, so a
        // failed write has to take the entry back out - otherwise the view
        // keeps a calendar the stored file never got, and the next successful
        // write persists it.
        let entry = {name:currentCalendarName, owner: that.owner,
            directory: directory, color: color};
        that.calendarProperties.calendars.push(entry);
        that.updatePropertiesFile(calendar, that.calendarProperties).thenApply(res => {
            that.load(calendar, year, month);
        }).exceptionally(function(throwable) {
            that.dropCalendarEntry(entry);
            that.removeSpinner();
            that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE'));
            return null;
        });
    },
    // `onReset`, when given, runs once the app has been sent the `load` that resets it.
    load: function(calendar, year, month, onReset) {
        let that = this;
        that.updateCalendarList(calendar).thenApply(function(modified) {
            if (modified) {
                that.updatePropertiesFile(calendar, that.calendarProperties).thenApply(res => {
                    that.loadCalendars(calendar, year, month, undefined, onReset);
                    return null;
                }).exceptionally(t => {
                    // The list in memory is already right, and the write that failed is of the
                    // record of it. Loading anyway is what keeps a conflict on that one file
                    // from costing the whole view.
                    that.loadCalendars(calendar, year, month, undefined, onReset);
                    return null;
                });
            } else {
                that.loadCalendars(calendar, year, month, undefined, onReset);
            }
        });
    },
    // The calendars are all the app needs to paint the grid, so they go over
    // on their own and the stored entries follow, one message per bucket, as
    // each read lands. The buckets are read at the same time rather than one
    // after another: they are independent directories, and a phone waiting
    // for the slowest of them was waiting for all of them.
    loadCalendars: function(calendar, year, month, importCalendarEventParams, onReset) {
        let that = this;
        let token = ++this.loadToken;
        // made for the load that has now happened: a later one asks again
        this.writabilityProbes = Object.create(null);
        this.lastLoad = {year: year, month: month};
        this.entryTexts = Object.create(null);
        // asked for by the frame this load replaces
        this.additionalQueue = [];
        this.additionalReading = 0;
        let months = this.monthsAroundMonth(year, month);
        Vue.nextTick(function() {
            // Posted before the reads start, so no bucket can arrive at the
            // app ahead of the shell that clears the state it belongs to.
            // One message per month, plus the recurring folder, the tasks, and the entries
            // other people have shared with us.
            that.postLoadShell(year, month, months.length + 3, importCalendarEventParams);
            if (onReset) {
                onReset();
            }
            let readMonth = function(each) {
                that.getCalendarEventsForMonth(each.year, each.month).thenApply(function(events) {
                    if (token === that.loadToken)
                        that.postMonthEvents(each.year, each.month, events, true);
                    return null;
                });
            };
            // The month on screen and the repeating entries first - the two that draw on the
            // grid in view - and the rest once those two are listed, so their round trips
            // overlap the reading of the first two: started all together, the six reads shared
            // one thread, and the month in view was drawn last.
            let rest = function() {
                // Nothing of a load another has since replaced is kept, so nothing more of it is read.
                if (token !== that.loadToken)
                    return;
                months.slice(1).forEach(readMonth);
                that.readFromEachCalendar(['tasks']).thenApply(function(taskItems) {
                    if (token === that.loadToken)
                        that.postMessage({type: 'loadTasks', tasks: taskItems, loadBucket: true});
                });
                // Drawn from the snapshot alone, with nothing of the owner's read on the way to
                // the first paint: an entry someone shared has to be there whether or not their
                // data can be reached right now. Catching up with them happens after.
                that.readFromEachCalendar([that.SHARED_DIR_NAME]).thenApply(function(sharedEntries) {
                    if (token !== that.loadToken)
                        return null;
                    that.postMessage({type: 'loadShared', shared: sharedEntries, loadBucket: true});
                    // Moves first: an entry whose owner rescheduled it across a month sits at a
                    // path this snapshot does not know yet, and reconciling before looking there
                    // would find nothing and mark it detached for no reason.
                    that.repointMovedShares(calendar, token, sharedEntries).thenApply(function(updated) {
                        that.reconcileShared(calendar, token, updated);
                        return null;
                    });
                    return null;
                });
            };
            let waiting = 2;
            let listed = function() {
                if (--waiting == 0)
                    rest();
            };
            that.readFromEachCalendar([String(months[0].year), String(months[0].month)], listed).thenApply(function(events) {
                if (token === that.loadToken)
                    that.postMonthEvents(months[0].year, months[0].month, events, true);
                return null;
            });
            that.readFromEachCalendar(['recurring'], listed).thenApply(function(recurringEvents) {
                // Recurring entries are stored outside the months and carry
                // no yearMonth: they are not a month the grid can mark read.
                if (token === that.loadToken)
                    that.postMessage({type: 'loadAdditional', currentMonth: recurringEvents, loadBucket: true});
                return null;
            });
        });
    },

    // Identity, calendars and the month on screen - everything the first
    // paint needs. `pendingBuckets` is how many messages still owe it data,
    // which is what the app shows progress for and holds an import behind.
    postLoadShell: function(year, month, pendingBuckets, importCalendarEventParams) {
        let calendars = [];
        for (var i = 0; i < this.calendarProperties.calendars.length; i++) {
            let entry = this.calendarProperties.calendars[i];
            calendars.push({name: entry.name, color: entry.color, owner: entry.owner,
                shareable: entry.shareable, writable: entry.writable !== false});
        }
        let username = (this.loadCalendarAsGuest && !this.isCalendarReadOnly) ? this.owner : this.context.username;
        // A `load` resets the app's whole state, so anything a previous
        // frame asked for is answered and dropped rather than streamed
        // into a page that no longer has anywhere to put it.
        this.cancelSweeps();
        this.postMessage({type: 'load', yearMonth: year * 12 + (month - 1), username: username,
            calendars: calendars, pendingBuckets: pendingBuckets,
            importCalendarEventParams: importCalendarEventParams, isReadOnly: this.isCalendarReadOnly,
            // Carried with the state rather than left to the handshake alone, which only
            // ran once - a later load would otherwise paint a light calendar in a dark app.
            currentTheme: this.$store.getters.currentTheme});
        this.showRequestedEntry();
    },
    /** {id, at} from a link's args: the entry's UID and the start of the occurrence, in ms. */
    entryFromArgs: function(args) {
        let entry = args == null ? null : args.entry;
        if (entry == null || ! this.isString(entry.id) || typeof entry.at !== 'number' || ! isFinite(entry.at))
            return null;
        return {id: entry.id, at: entry.at};
    },
    showRequestedEntry: function() {
        if (this.requestedEntry == null || this.lastLoad == null)
            return;
        let entry = this.requestedEntry;
        this.requestedEntry = null;
        this.postMessage({type: 'showEntry', id: entry.id, at: entry.at});
        // a reload, or coming back to this page, by Back too, is not the user asking for it again
        if (! this.isSecretLink)
            this.updateHistory("Calendar", this.context.username, {}, false, true);
    },
    // A link followed while the calendar is already open: the view stays, so nothing else
    // would read it.
    onHashChange: function() {
        let props = this.getPropsFromUrl();
        let entry = props == null || props.app !== "Calendar" ? null : this.entryFromArgs(props.args);
        if (entry == null)
            return;
        this.requestedEntry = entry;
        this.showRequestedEntry();
    },
    postDeleteCalendar: function(calendar, data) {
        let that = this;
        // Matched by name: entries in calendarProperties.calendars carry no
        // id, so findIndex on one always returned -1 and splice(-1, 1)
        // dropped the last calendar instead of the deleted one.
        let index = this.calendarProperties.calendars.findIndex(v => v.name === data.calendarName);
        let removed = index === -1 ? null : this.calendarProperties.calendars.splice(index, 1)[0];
        this.updatePropertiesFile(calendar, this.calendarProperties).thenApply(res => {
            that.removeSpinner();
            that.mirrorToDevice();
            that.postMessage({type: 'respondDeleteCalendar', calendar: data});
        }).exceptionally(function(throwable) {
            // The list is updated before the file is written, so a failed
            // write has to take the entry back - and the app is told nothing,
            // which leaves the calendar it still shows the true state.
            if (removed != null) {
                that.calendarProperties.calendars.splice(index, 0, removed);
            }
            that.removeSpinner();
            that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE'));
            return null;
        });
    },
    deleteCalendar: function(calendar, data) {
        let that = this;
        let entry = this.findCalendar(data.calendarName);
        let calendars = this.calendarProperties.calendars;
        // The account's own first calendar is the one the app never offers to delete;
        // a name that resolves to nothing is refused rather than asked about.
        if (entry == null || (entry === calendars[0] && (entry.owner == null || entry.owner == this.context.username))) {
            this.showMessage(true, this.translate('CALENDAR.ERROR.DELETE'));
            return;
        }
        if (this.showConfirm) return;
        let isSharedCalendar = entry.owner != null && entry.owner != this.context.username;
        let proceed = () => { that.showConfirm = false;
        	    that.displaySpinner();
        	    if (isSharedCalendar) {
                    that.postDeleteCalendar(calendar, data);
        	    } else {
                    let directory = that.findCalendarDirectory(data.calendarName);
                    if (directory == null) {
                        that.removeSpinner();
                        that.showMessage(true, that.translate('CALENDAR.ERROR.DELETE'));
                        return;
                    }
                    let dirPath = peergos.client.PathUtils.directoryToPath([directory]);
                    calendar.deleteInternal(dirPath).thenApply(function(res) {
                        that.postDeleteCalendar(calendar, data);
                    }).exceptionally(function(throwable) {
                        if (throwable.toString() == "java.util.NoSuchElementException") { //Because calendar had no events
                            that.postDeleteCalendar(calendar, data);
                        } else {
                            that.removeSpinner();
                            that.showMessage(true, that.translate('CALENDAR.ERROR.DELETE'));
                            console.log(throwable.getMessage());
                        }
                    });
                }
            };
        // Always asked here: a dialog inside the frame cannot stand in for the
        // user's answer to this side.
        this.confirmDeleteCalendar(data.calendarName, proceed, () => { that.showConfirm = false;});
    },
    // Every event and task in one of our own calendars, gone; the calendar itself - its
    // calendar.inf, its place in the list and whoever it is shared with - stays. The app offers
    // it for the account's first calendar, the one that can't be deleted. Asked here every
    // time, as a delete is, and read back from the store afterwards, as a refresh is, so the
    // grid shows what is actually left.
    emptyCalendar: function(calendar, data) {
        let that = this;
        let entry = this.findCalendar(data.calendarName);
        // A calendar shared with us is its owner's to clear, even where we may write to it.
        if (entry == null || (entry.owner != null && entry.owner != this.context.username)) {
            this.showMessage(true, this.translate('CALENDAR.ERROR.EMPTY'));
            return;
        }
        if (this.showConfirm) return;
        let now = new Date();
        let when = this.requestedMonth(data) || {year: now.getFullYear(), month: now.getMonth() + 1};
        let proceed = function() {
            that.showConfirm = false;
            that.displaySpinner();
            that.afterWritesSettle(function() {
                that.removeCalendarContents(calendar, entry.directory).thenApply(function(failed) {
                    if (failed > 0) {
                        that.showMessage(true, that.translate('CALENDAR.ERROR.EMPTY'));
                    }
                    that.mirrorToDevice();
                    that.getPropertiesFile(calendar).thenApply(function(props) {
                        that.calendarProperties = props;
                        that.load(calendar, when.year, when.month);
                    }).exceptionally(function(t) {
                        that.removeSpinner();
                        that.showMessage(true, that.translate('CALENDAR.ERROR.LOAD'));
                        return null;
                    });
                    return null;
                });
            });
        };
        this.confirm_message = this.translate('CALENDAR.EMPTY.CONFIRM').replace('$NAME', data.calendarName);
        this.confirm_body = this.translate('CALENDAR.EMPTY.BODY');
        this.confirm_consumer_cancel_func = function() { that.showConfirm = false; };
        this.confirm_consumer_func = proceed;
        this.showConfirm = true;
    },
    // Runs `next` once nothing is writing: a save still queued for an entry, or an import
    // still uploading, would otherwise put a file back into the folders being cleared - or
    // fail half way because its folder went from under it - or be read back as missing by
    // a refresh. Whatever queued meanwhile is waited for too.
    afterWritesSettle: function(next) {
        let that = this;
        let pending = Object.values(this.pendingWrites).concat(this.bulkImports);
        if (pending.length == 0) {
            next();
            return;
        }
        let left = pending.length;
        let one = function() {
            left--;
            if (left == 0) {
                that.afterWritesSettle(next);
            }
        };
        pending.forEach(function(each) {
            each.thenApply(function(r) { one(); return null; })
                .exceptionally(function(t) { one(); return null; });
        });
    },
    // Everything in the calendar's directory but its calendar.inf: the year folders,
    // `recurring`, `tasks` and `shared` (our snapshots of other people's entries - theirs are
    // untouched). One at a time, since they are siblings in one directory. Completes with how
    // many could not be removed.
    removeCalendarContents: function(calendar, directory) {
        let that = this;
        let future = peergos.shared.util.Futures.incomplete();
        let dirPath = peergos.client.PathUtils.directoryToPath([directory]);
        calendar.dirInternal(dirPath, null).thenApply(function(names) {
            let children = names.toArray([]).map(function(n) { return String(n); })
                .filter(function(name) { return name != that.NEW_CALENDAR_FILENAME; });
            let failed = 0;
            let next = function(index) {
                if (index >= children.length) {
                    future.complete(failed);
                    return;
                }
                let path = peergos.client.PathUtils.directoryToPath([directory, children[index]]);
                calendar.deleteInternal(path).thenApply(function(r) {
                    next(index + 1);
                    return null;
                }).exceptionally(function(t) {
                    failed++;
                    next(index + 1);
                    return null;
                });
            };
            next(0);
            return null;
        }).exceptionally(function(t) {
            // A calendar nothing was ever saved in has no directory yet: already empty.
            future.complete(String(t).indexOf("NoSuchElementException") !== -1 ? 0 : 1);
            return null;
        });
        return future;
    },
    // The frame's sandbox opens no windows, so a link in an entry is opened from here: http or
    // https only, and once the user has read where it goes. The address shown is the parsed one,
    // which is what the browser will ask for; one with a name before the host reads as another
    // site, and is not asked about. A question already on screen is the one being answered:
    // nothing the frame sends, this or a delete or an empty, takes its place.
    openLinkRequest: function(url) {
        let that = this;
        let target;
        if (this.showConfirm) return;
        try { target = new URL(String(url)); } catch (e) { return; }
        if (target.protocol !== 'http:' && target.protocol !== 'https:') return;
        if (target.username || target.password) return;
        this.confirm_message = this.translate('CALENDAR.LINK.CONFIRM');
        this.confirm_body = target.href;
        this.confirm_consumer_cancel_func = function() { that.showConfirm = false; };
        this.confirm_consumer_func = function() {
            that.showConfirm = false;
            window.open(target.href, '_blank', 'noopener,noreferrer');
        };
        this.showConfirm = true;
    },
    // "Email event" as text, for the same reason: a draft in the user's mail app. The address is
    // written here, with nobody to send it to, so all the frame decides is what the draft says,
    // and that is kept to what RFC 6068 gives a mailto address: a subject of one line, a body
    // whose lines end in CRLF, and a length a mail app will take (the app has copied the whole
    // text): under 2048 characters as the address carries them, encoded, where a Greek letter
    // is six. One draft at a time: another asked for within two seconds is not opened.
    // A browser with registerProtocolHandler lets a web page be its mail handler, and a link
    // followed in place hands that page this tab. So there the link asks for a tab of its own:
    // Chromium opens one, and closes it again if a mail app took the address. Firefox ignores
    // what a mail link asks for, so in it a web handler still takes this tab: window.open would
    // spare it, and leave an empty tab behind each time a mail app took the address instead.
    openMailDraft: function(subject, body) {
        let now = Date.now();
        if (now - this.lastMailDraft < 2000) return;
        this.lastMailDraft = now;
        // Encoded a character at a time, up to `most` of the address: a cut never lands inside
        // one. Half of a surrogate pair cannot be encoded, and is left out.
        let fit = function(text, most) {
            let out = '';
            for (let ch of text) {
                let encoded;
                try { encoded = ch === '\n' ? '%0D%0A' : encodeURIComponent(ch); } catch (e) { continue; }
                if (out.length + encoded.length > most) return out + '...';
                out += encoded;
            }
            return out;
        };
        let link = document.createElement('a');
        link.href = 'mailto:?subject=' + fit(String(subject || '').replace(/[\r\n]+/g, ' '), 300)
            + '&body=' + fit(String(body || '').replace(/\r\n|\r/g, '\n'), 1700);
        if (typeof navigator.registerProtocolHandler === 'function') {
            link.target = '_blank';
            link.rel = 'noopener noreferrer';
        }
        link.click();
    },
    confirmDeleteCalendar: function(calendarName, deleteCalendarFunction, cancelFunction) {

        this.confirm_message= this.translate("CALENDAR.DELETE.CONFIRM").replace("$NAME", calendarName);
        this.confirm_body='';
        this.confirm_consumer_cancel_func = cancelFunction;
        this.confirm_consumer_func = deleteCalendarFunction;
        this.showConfirm = true;
    },
    // An event id originates in a .ics UID, which can come from any file the
    // user imports, and year/month arrive over postMessage - all three are
    // concatenated into a path below. The app sanitises ids at its own
    // boundary; this is the privileged side refusing to build a path out of
    // anything that could climb out of the event directory.
    // Tasks live beside the year buckets rather than inside one: a task
    // may have no due date at all, so there is no year/month to file it
    // under. Same fail-closed contract as eventDirPath - an unknown
    // calendar name resolves to nothing, never to a default.
    taskDirPath: function(calendarName) {
        let calendarDirectory = this.findCalendarDirectory(calendarName);
        return calendarDirectory == null ? null : calendarDirectory + "/tasks";
    },
    sharedDirPath: function(calendarName) {
        let calendarDirectory = this.findCalendarDirectory(calendarName);
        return calendarDirectory == null ? null : calendarDirectory + "/" + this.SHARED_DIR_NAME;
    },
    itemDirPath: function(item) {
        return item.isTask ? this.taskDirPath(item.calendarName)
            : this.eventDirPath(item.calendarName, item.year, item.month, item.isRecurring);
    },
    // The full path of one of a calendar's directories: ours and one shared with us can both be in "default".
    fullDirPath: function(calendarName, dirPath) {
        return [this.findCalendarOwner(calendarName) || this.context.username, this.APPS_DIR_NAME, this.CALENDAR_DIR_NAME,
            this.DATA_DIR_NAME, dirPath].join("/");
    },
    entryPath: function(item) {
        return this.fullDirPath(item.calendarName, this.itemDirPath(item)) + "/" + item.Id + this.CALENDAR_FILE_EXTENSION;
    },
    isSafeEventId: function(id) {
        return this.isString(id) && id.length > 0 && id.length <= 200
            && id !== '.' && id !== '..'
            && id.indexOf('/') === -1 && id.indexOf('\\') === -1
            && !/[\u0000-\u001f]/.test(id);
    },
    eventDirPath: function(calendarName, year, month, isRecurring) {
        let calendarDirectory = this.findCalendarDirectory(calendarName);
        if (calendarDirectory == null) {
            return null;
        }
        if (isRecurring) {
            return calendarDirectory + "/recurring";
        }
        let y = parseInt(year, 10);
        let m = parseInt(month, 10);
        if (!(y >= 1 && y <= 9999) || !(m >= 1 && m <= 12)) {
            return null;
        }
        return calendarDirectory + "/" + y + "/" + m;
    },
    // Guards the two entry points that turn an app message into a path.
    // Returns false (and clears the spinner it was raised under) rather than
    // letting a bad id or month reach PathUtils.
    isValidEventRequest: function(calendarName, year, month, id, isRecurring, isTask) {
        let dirPath = isTask ? this.taskDirPath(calendarName)
            : this.eventDirPath(calendarName, year, month, isRecurring);
        if (this.isSafeEventId(id) && dirPath != null) {
            return true;
        }
        this.removeSpinner();
        this.showMessage(true, this.translate('CALENDAR.ERROR.SAVE.EVENT'));
        return false;
    },
    removeCalendarEvent: function(calendar, calendarName, year, month, id, isRecurring, isTask) {
        let dirPath = isTask ? this.taskDirPath(calendarName)
            : this.eventDirPath(calendarName, year, month, isRecurring);
        let filename = id + this.CALENDAR_FILE_EXTENSION;
        let filePath = peergos.client.PathUtils.toPath(dirPath.split('/'), filename);
        return calendar.deleteInternal(filePath, this.findCalendarOwner(calendarName));
    },
    deleteEvent: function(calendar, item) {
	    const that = this;
	    that.displaySpinner();
	    if (!this.isValidEventRequest(item.calendarName, item.year, item.month, item.Id, item.isRecurring, item.isTask)) {
	        return;
	    }
	    // Queued like a write rather than only waiting for one: a delete that follows the
	    // create closely would otherwise land first and the write put the entry back, and a
	    // save arriving while this runs would race the removal of the file it is writing.
	    this.queueForEntry(item.Id, function(done) { that.removeStoredEvent(calendar, item, done); });
    },
    removeStoredEvent: function(calendar, item, done) {
	    const that = this;
        this.entryTexts[this.entryPath(item)] = null;
        this.removeCalendarEvent(calendar, item.calendarName, item.year, item.month, item.Id, item.isRecurring, item.isTask).thenApply(function(res) {
	        done();
        }).exceptionally(function(throwable) {
            // Deleting is asking for the entry to be gone, so an entry that is
            // already gone is the outcome, not a failure. It happens in
            // ordinary use: moving an entry deletes the copy at its old
            // placement, and another device - or an earlier move - may have
            // removed it first. Only a file still sitting there is an error.
            that.deletedFilePresent(calendar, item).thenApply(function(present) {
                if (present) {
                    that.showMessage(true, that.translate(item.isTask ? "CALENDAR.ERROR.DELETE.TASK" : "CALENDAR.ERROR.DELETE.EVENT"));
                }
                done();
            });
        });
    },
    /** Whether the file a delete just failed on is still in its directory. */
    deletedFilePresent: function(calendar, item) {
        let future = peergos.shared.util.Futures.incomplete();
        let dirPath = item.isTask ? this.taskDirPath(item.calendarName)
            : this.eventDirPath(item.calendarName, item.year, item.month, item.isRecurring);
        if (dirPath == null) {
            future.complete(false);
            return future;
        }
        let filename = item.Id + this.CALENDAR_FILE_EXTENSION;
        let path = peergos.client.PathUtils.directoryToPath(dirPath.split('/'));
        calendar.dirInternal(path, this.findCalendarOwner(item.calendarName)).thenApply(function(names) {
            future.complete(names.toArray([]).map(function(n) { return String(n); }).indexOf(filename) !== -1);
        }).exceptionally(function(t) {
            // The directory itself is unreadable or gone, so the entry is not
            // there either.
            future.complete(false);
            return null;
        });
        return future;
    },
    /* A spinner that arrives and leaves inside half a second reads as a flicker rather
       than as progress. It waits to see whether the work is slow enough to be worth
       saying so, and once it is up it stays long enough to be read. */
    displaySpinner: function() {
        this.busy = true;
        if (this.showSpinner) {
            // up already: call off a hide that is waiting out its minimum
            window.clearTimeout(this.spinnerTimer);
            this.spinnerTimer = null;
            return;
        }
        // a show already on its way is left to run rather than restarted
        if (this.spinnerTimer != null)
            return;
        let that = this;
        this.spinnerTimer = window.setTimeout(function() {
            that.spinnerTimer = null;
            that.spinnerShownAt = Date.now();
            that.showSpinner = true;
        }, 300);
    },
    removeSpinner: function() {
        this.busy = false;
        window.clearTimeout(this.spinnerTimer);
        this.spinnerTimer = null;
        if (! this.showSpinner)
            return;
        let shown = Date.now() - this.spinnerShownAt;
        if (shown >= 400) {
            this.showSpinner = false;
            return;
        }
        // held in the same field as the other direction, so leaving the view cancels it
        // and a load starting inside the minimum keeps the spinner it needs
        let that = this;
        this.spinnerTimer = window.setTimeout(function() {
            that.spinnerTimer = null;
            that.showSpinner = false;
        }, 400 - shown);
    },
    getPropertiesFile: function(calendar) {
        let that = this;
        let filePath = peergos.client.PathUtils.directoryToPath([this.CONFIG_FILENAME]);
        let future = peergos.shared.util.Futures.incomplete();
        // listed while the file is read: see includeUnlistedCalendars
        let listing = calendar.dirInternal(null, null);
        calendar.readInternal(filePath).thenApply(data => {
            that.loadCalendarProperties(calendar, JSON.parse(new TextDecoder().decode(data)), future, listing);
            return null;
        }).exceptionally(function(throwable) {
            if (throwable.detailMessage.startsWith("File not found")) {
                // a new account: the default calendar, and the file is written with the first change
                let props = new Object();
                props.calendars = [];
                props.calendars.push({name: 'My Calendar', directory: 'default', color: '#00a9ff'});
                that.loadCalendarProperties(calendar, props, future, listing);
            } else {
                // Any other failure - the server out of reach, a block missing - is the read's,
                // not the list's. Answered with an empty list it would be taken for the list:
                // the view shows no calendars, and the next calendar added writes the file with
                // only itself, dropping My Calendar and every shared one for good.
                future.completeExceptionally(throwable);
            }
            return null;
        });
        return future;
    },
    // A calendar directory can exist without an App.config entry. The CalDAV bridge creates
    // them that way on purpose: this file is read once when the app opens and written back
    // whole on every edit, so a second writer would have its entry dropped by the next edit
    // in an open tab. Adopting the directories found on disk is what makes a calendar made
    // over CalDAV visible here, without either side having to write the other's file.
    // Discovery first, then writability, then the caller gets its properties.
    loadCalendarProperties: function(calendar, props, future, listing) {
        let that = this;
        let discovered = peergos.shared.util.Futures.incomplete();
        this.includeUnlistedCalendars(calendar, props, discovered, listing);
        discovered.thenApply(function(loaded) {
            that.resolveCalendarWritability(loaded, future);
            return null;
        });
    },

    // A calendar of our own is always writable. One shared with us is writable
    // only if the share said so, which the stored properties cannot know - the
    // filesystem is the only authority, so ask it once at load.
    resolveCalendarWritability: function(props, future) {
        let that = this;
        let shared = [];
        props.calendars.forEach(function(c) {
            if (c.owner != null && c.owner != that.context.username) {
                shared.push(c);
            } else {
                c.writable = true;
            }
        });
        if (shared.length == 0) {
            future.complete(props);
            return;
        }
        let outstanding = shared.length;
        let settle = function() {
            if (--outstanding == 0) {
                future.complete(props);
            }
        };
        shared.forEach(function(c) {
            // One count per calendar, whichever way the probe ends.
            let settleOnce = that.onceOnly(settle);
            let probe = that.calendarDirectory(c);
            let key = c.owner + "/" + c.directory;
            that.writabilityProbes[key] = probe;
            probe.thenApply(function(dirOpt) {
                // one that found nothing, or failed, is no answer to keep: the load asks again
                if (! dirOpt.isPresent())
                    delete that.writabilityProbes[key];
                c.writable = dirOpt.isPresent() && dirOpt.get().isWritable();
                settleOnce();
            }).exceptionally(function(t) {
                // Unreachable now - a revoked share, say. Read-only is the safe
                // reading, and the calendar simply shows nothing.
                delete that.writabilityProbes[key];
                c.writable = false;
                settleOnce();
            });
        });
    },

    includeUnlistedCalendars: function(calendar, props, future, listing) {
        let that = this;
        if (props.calendars == null)
            props.calendars = [];
        listing.thenApply(function(filenames) {
            // Ours alone: this lists our own app directory, and somebody else's calendar
            // in a directory of the same name says nothing about it.
            let listed = props.calendars
                .filter(c => c.owner == null || c.owner == that.context.username)
                .map(c => c.directory);
            let unlisted = filenames.toArray([]).filter(name =>
                name != that.CONFIG_FILENAME && listed.indexOf(name) < 0);
            if (unlisted.length == 0) {
                future.complete(props);
                return null;
            }
            let outstanding = unlisted.length;
            unlisted.forEach(directory => {
                that.readCalendarInfo(calendar, directory, function(info) {
                    if (info != null && info.name != null)
                        props.calendars.push({name: info.name, directory: directory,
                            color: info.color == null ? '#00a9ff' : info.color, shareable: true});
                    if (--outstanding == 0)
                        future.complete(props);
                });
            });
            return null;
        }).exceptionally(function(throwable) {
            future.complete(props);
            return null;
        });
    },
    // Always calls back, with null for anything that is not a readable calendar.inf, so one
    // stray file in the data directory cannot leave the app waiting forever.
    readCalendarInfo: function(calendar, directory, consumer) {
        let filePath = peergos.client.PathUtils.directoryToPath([directory, this.NEW_CALENDAR_FILENAME]);
        calendar.readInternal(filePath).thenApply(data => {
            try {
                consumer(JSON.parse(new TextDecoder().decode(data)));
            } catch (e) {
                consumer(null);
            }
            return null;
        }).exceptionally(function(throwable) {
            consumer(null);
            return null;
        });
    },
    updatePropertiesFile: function(calendar, json) {
        let filePath = peergos.client.PathUtils.directoryToPath([this.CONFIG_FILENAME]);
        let encoder = new TextEncoder();
        let stored = Object.assign({}, json, {calendars: json.calendars.concat(json.absent || []), absent: undefined});
        let uint8Array = encoder.encode(JSON.stringify(stored));
        let bytes = convertToByteArray(uint8Array);
        return calendar.writeInternal(filePath, bytes);
    },
    readCalendarFile: function(calendar, owner, directory) {
        let that = this;
        let filePath = peergos.client.PathUtils.directoryToPath([directory, this.NEW_CALENDAR_FILENAME]);
        return calendar.readInternal(filePath, owner).thenApply(data => {
            return JSON.parse(new TextDecoder().decode(data));
        }).exceptionally(function(throwable) {//File not found
            // `owner`, not `this.owner`: this callback is a plain function,
            // so `this` was not the component and the fallback threw a
            // TypeError instead of returning. Shape matches what callers
            // read off it (json.name / json.color), not a properties file.
            return {name: owner + "-shared", color: '#00a9ff'};
        });
    },
    createCalendarFile: function(calendar, directory, json) {
        let filePath = peergos.client.PathUtils.directoryToPath([directory, this.NEW_CALENDAR_FILENAME]);
        let encoder = new TextEncoder();
        let uint8Array = encoder.encode(JSON.stringify(json));
        let bytes = convertToByteArray(uint8Array);
        return calendar.writeInternal(filePath, bytes);
    },
    // Calendars shared with us that this load didn't find: see updateCalendarList
    absentCalendars: function() {
        return this.calendarProperties.absent || [];
    },
    // An absent one keeps its name, as it can be back with the next load
    calendarExists: function(calendarName) {
        return this.calendarProperties.calendars.concat(this.absentCalendars()).some(c => c.name == calendarName);
    },
    // Whose calendar it is counts as much as where it is kept: every account starts with
    // one in `default`, so the directory alone does not identify it.
    getCalendarForDirectory: function(calendarDirectory, owner) {
        for (var i=0; i < this.calendarProperties.calendars.length; i++) {
            let calendar = this.calendarProperties.calendars[i];
            let its = calendar.owner == null ? this.context.username : calendar.owner;
            if (calendar.directory == calendarDirectory && its == owner) {
                return calendar;
            }
        }
        return null;
    },
    // A name that is not on the list resolves to nothing rather than to the default
    // calendar: falling back would have let a delete or a share land on a directory
    // the request never named.
    // Counts a step exactly once, whichever way it ends: an error handler can
    // fire after its success path already ran, and counting a step twice
    // finishes the batch while some of it is still outstanding.
    onceOnly: function(step) {
        let done = false;
        return function(arg) {
            if (done) {
                return;
            }
            done = true;
            step(arg);
        };
    },

    findCalendar: function(calendarName) {
        for (var i=0; i < this.calendarProperties.calendars.length; i++) {
            let calendar = this.calendarProperties.calendars[i];
            if (calendar.name == calendarName) {
                return calendar;
            }
        }
        return null;
    },

    findCalendarDirectory: function(calendarName) {
        let calendar = this.findCalendar(calendarName);
        return calendar == null ? null : calendar.directory;
    },

    // Whose app directory the calendar's files live in. Null for one of our
    // own, which is what the App API already reads as "the calling user".
    findCalendarOwner: function(calendarName) {
        let calendar = this.findCalendar(calendarName);
        return calendar == null ? null : calendar.owner;
    },
    updateCalendarEvent: function(calendar, item) {
        let dirPath = this.itemDirPath(item);
        let filename = item.Id + this.CALENDAR_FILE_EXTENSION;
        let encoder = new TextEncoder();
        let uint8Array = encoder.encode(item.item);
        let bytes = convertToByteArray(uint8Array);
        return this.writeCalendarFile(this.findCalendarOwner(item.calendarName), dirPath, filename, bytes);
    },

    // App.writeInternal takes a username, but resolves every write under the
    // *calling* user's root all the same (see App.writeFileContents), so a
    // calendar shared with us could never be written through it. This is the
    // same operation addressed at the owner's root - the idiom AppSandbox's
    // writeFile already uses, with the owner in place of ourselves.
    writeCalendarFile: function(owner, dirPath, filename, bytes) {
        let that = this;
        let future = peergos.shared.util.Futures.incomplete();
        let root = owner == null ? this.context.username : owner;
        let subPath = peergos.client.PathUtils.directoryToPath(
            (this.APPS_DIR_NAME + "/" + this.CALENDAR_DIR_NAME + "/" + this.DATA_DIR_NAME + "/" + dirPath).split('/'));
        let failed = function(throwable) {
            future.completeExceptionally(throwable);
            return null;
        };
        this.context.getByPath(root).thenApply(function(rootOpt) {
            if (! rootOpt.isPresent()) {
                return failed(new Error("No such user: " + root));
            }
            let userRoot = rootOpt.get();
            that.getMirrorBatId(userRoot)
                .thenCompose(mirrorBatId => userRoot.getOrMkdirs(subPath, that.context.network, false, mirrorBatId, that.context.crypto))
                .thenApply(function(dir) {
                    dir.uploadOrReplaceFile(filename, new peergos.shared.user.fs.AsyncReader.build(bytes),
                        0, bytes.length, that.context.network, that.context.crypto, function(x) {})
                        .thenApply(function(fw) { future.complete(true); return null; })
                        .exceptionally(failed);
                    return null;
                }).exceptionally(failed);
            return null;
        }).exceptionally(failed);
        return future;
    },
    // A writable link is a capability on one file and nothing else: the entry goes back
    // to the file it arrived in, in place. There is no directory here to move it to, which
    // is why the frame refuses an edit that would change the month it belongs to.
    saveLinkedEntry: function(data) {
        let that = this;
        if (! this.isSecretLink || this.isCalendarReadOnly || this.linkedFile == null
            || ! this.isString(data.item)) {
            return;
        }
        this.displaySpinner();
        this.overwriteWithText(this.linkedFile, data.item)
            .thenApply(function(updated) {
                // The write hands back the file as it now is, and the next one has to start
                // from that rather than from the version the link was opened with.
                that.linkedFile = updated;
                that.removeSpinner();
                return null;
            }).exceptionally(function(throwable) {
                that.removeSpinner();
                that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE.EVENT'));
                return null;
            });
    },
    saveEvent: function(calendar, item) {
	    const that = this;
	    that.displaySpinner();
	    if (!this.isValidEventRequest(item.calendarName, item.year, item.month, item.Id, item.isRecurring, item.isTask)) {
	        return;
	    }
	    // One write, wherever the item is addressed: a task goes to the
	    // calendar's tasks/ folder, an event to its month, and a move arrives
	    // as two messages - this, then a delete of the old placement.
	    let failed = item.isTask ? 'CALENDAR.ERROR.SAVE.TASK' : 'CALENDAR.ERROR.SAVE.EVENT';
	    let from = item.movedFrom == null ? item : Object.assign({}, item, item.movedFrom);
	    let texts = this.entryTexts;
	    this.queueForEntry(item.Id, function(done) {
	        // The entry stays as it is stored, and where it is stored, and the app reads it again.
	        let leave = function() {
	            that.takenBack[item.Id] = true;
	            done();
	            that.postMessage({type: 'refresh'});
	        };
	        that.writeEntry(calendar, item, from, texts).then(function(written) {
	            // for an occurrence taken out of it, which goes by this - see writeEntry
	            texts[item.Id] = written;
	            if (! written) {
	                leave();
	                return;
	            }
	            done();
	            if (item.movedFrom != null) {
	                that.carryShareAcross(item);
	            }
	        }, function(throwable) {
	            if (from !== item) {
	                leave();
	            } else {
	                done();
	            }
	            that.showMessage(true, that.translate(failed));
	        });
	    });
    },
    // Writes an entry over the version of it the app was given, and no other. One changed or
    // deleted since - on another device, by a CalDAV client, in another window - is asked about
    // first, as the Address Book asks. A yes is to saving over the change it was asked about: one
    // made while the question was open is asked about in turn. Resolves to whether it was written.
    writeEntry: async function(calendar, item, from, texts) {
        // an occurrence taken out of a series goes after the series' own save, and stays in it when that was not made
        if (item.partOf != null) {
            await new Promise(resolve => this.afterPendingWrite(item.partOf, resolve));
            if (texts[item.partOf] === false) {
                return false;
            }
        }
        let path = this.entryPath(item);
        let fromPath = this.entryPath(from);
        let refused = 0;
        while (texts[fromPath] != null) {
            let file = await this.storedEntry(from, item.calendarName !== from.calendarName);
            let stored = file == null ? null : await this.promised(this.readFileText(file));
            if (stored !== texts[fromPath]) {
                if (! await this.confirmOverwrite(item.name, stored == null)) {
                    return false;
                }
                texts[fromPath] = stored;
                continue;
            }
            let hash = file.getFileProperties().treeHash;
            if (path !== fromPath || ! hash.isPresent()) {
                break;
            }
            // What was just read can be a few seconds old, so it is written only over that version
            // (If-Match, RFC 9110 13.1.1), and looked at again when it is another by now.
            if (await this.promised(peergos.shared.user.App.writeIfMatch(this.context,
                    peergos.client.PathUtils.directoryToPath(path.split('/')),
                    convertToByteArray(new TextEncoder().encode(item.item)), '"' + hash.get().toString() + '"'))) {
                texts[path] = item.item;
                return true;
            }
            // The page goes by the version it has read for some seconds yet, so a try at once
            // is refused again, and another device can be writing to the account all the time.
            if (++refused == 10) {
                throw new Error("Refused too often");
            }
            await new Promise(resolve => setTimeout(resolve, 1000));
        }
        await this.promised(this.updateCalendarEvent(calendar, item));
        texts[path] = item.item;
        return true;
    },
    // An entry's file as it is stored now, or null when it is gone. A calendar that can't be
    // reached is an error: nothing says that its entry was deleted. One leaving it for another
    // calendar is asked about all the same, as a yes saves it there.
    storedEntry: async function(item, isLeaving) {
        let directory = await this.promised(this.calendarDirectory(this.findCalendar(item.calendarName)));
        if (! directory.isPresent() && ! isLeaving) {
            throw new Error("No such calendar");
        }
        let file = await this.promised(this.context.getByPath(this.entryPath(item)));
        return file.isPresent() ? file.get() : null;
    },
    promised: function(future) {
        return new Promise(function(resolve, reject) {
            future.thenApply(resolve).exceptionally(reject);
        });
    },
    // Whether to save over a change made elsewhere. A question already on screen is answered first,
    // and closing this one is a no.
    confirmOverwrite: async function(name, isDeleted) {
        while (this.showConfirm) {
            await this.questionClosed();
        }
        // the view was left, so nothing can be asked: the save fails, and says so
        if (this.messageListener == null) {
            throw new Error("The calendar was closed");
        }
        let key = isDeleted ? 'ADDRESSBOOK.CONFLICT.DELETED' : 'ADDRESSBOOK.CONFLICT';
        let yes = false;
        this.confirm_message = this.translate(key).replace('$NAME', function() { return String(name); });
        this.confirm_body = this.translate(key + '.BODY');
        this.confirm_consumer_cancel_func = function() {};
        this.confirm_consumer_func = function() { yes = true; };
        this.showConfirm = true;
        await this.questionClosed();
        return yes;
    },
    questionClosed: function() {
        let that = this;
        return new Promise(function(resolve) {
            let stop = that.$watch('showConfirm', function() { stop(); resolve(); });
        });
    },
    // The Android app mirrors these calendars into the phone's own, which is where reminders go
    // off, but only every half an hour by itself: an event starting sooner than that would ring
    // late or not at all. So it is told whenever what they hold changes.
    mirrorToDevice: function() {
        if (typeof window.Android !== "undefined" && typeof window.Android.calendarChanged === "function") {
            window.Android.calendarChanged();
        }
    },
    // One lane per entry: `work` runs once everything already asked for that entry has
    // finished, and the place in the lane is taken here, as the message arrives, rather
    // than when the work starts. The order the frame asked for things in is the order the
    // store sees, whatever the writes underneath take.
    queueForEntry: function(id, work) {
        let that = this;
        let ahead = this.pendingWrites[id];
        let mine = peergos.shared.util.Futures.incomplete();
        this.pendingWrites[id] = mine;
        let finished = false;
        let done = function() {
            if (finished) {
                return;
            }
            finished = true;
            // Only if nothing else has queued behind this one, or the entry would look free
            // while the work that took its place is still running.
            if (that.pendingWrites[id] === mine) {
                delete that.pendingWrites[id];
                delete that.takenBack[id];
            }
            that.removeSpinner();
            mine.complete(true);
            that.mirrorToDevice();
        };
        // A synchronous failure still has to free the entry, or everything behind it waits
        // for ever. Saying what went wrong is the caller's job; this reopens the lane.
        let run = function() {
            // sent before the app knew that the save ahead of it was not made, as the delete of a move: it goes with it
            if (that.takenBack[id]) {
                done();
                return;
            }
            try {
                work(done);
            } catch (e) {
                done();
            }
        };
        if (ahead == null) {
            run();
        } else {
            ahead.thenApply(function() { run(); return true; });
        }
    },
    // Runs `action` once any write this host has in flight for the entry has landed - at
    // once when there is none. A file is only ever read, replaced or removed after the
    // write that made it, whichever order the frame's messages arrive in.
    afterPendingWrite: function(id, action) {
        let that = this;
        let pending = this.pendingWrites[id];
        if (pending == null) {
            action();
            return;
        }
        // Looked up again once released: a save queued behind the same write starts its
        // own the moment it is released, and this has to fall in behind that one too. The
        // gate always completes - a failed write settles it like a landed one - so there is
        // no failure branch to take here.
        pending.thenApply(function() { that.afterPendingWrite(id, action); });
    },
    getMirrorBatId(file) {
        let future = peergos.shared.util.Futures.incomplete();
        if (file.getOwnerName() != this.context.username) {
            future.complete(java.util.Optional.empty());
        } else {
            this.$store.dispatch('updateMirrorBatId').then(id => future.complete(id), t => future.completeExceptionally(t));
        }
        return future;
    },
    bulkUpload: function(uploadParams) {
       let that = this;
       let uploadFuture = peergos.shared.util.Futures.incomplete();
       if (uploadParams.uploadPaths.length == 0) {
           uploadFuture.complete(true);
       } else {
           let folderUPList = [];
           for(var i = 0 ; i <  uploadParams.uploadPaths.length; i++) {
               let relativePath = uploadParams.uploadPaths[i];
               let pathList = peergos.client.JsUtil.asList(relativePath.split('/').filter(n => n.length > 0));
               let filePropsList = peergos.client.JsUtil.asList(uploadParams.fileUploadProperties[i]);
               let folderUP = new peergos.shared.user.fs.FileWrapper.FolderUploadProperties(pathList, filePropsList);
               folderUPList.push(folderUP);
           }
           var commitWatcher = callbacks.supplier(function() {
               if (uploadParams.progress.done >= uploadParams.progress.max) {
                   setTimeout(() => that.$toast.dismiss(uploadParams.progress.name), 1000);
               }
               return true;
           });

           let folderStream = peergos.client.JsUtil.asList(folderUPList).stream();
           // uploadSubtree asks two questions as it goes - resume this partial
           // upload? replace this existing file? Drive puts both to the user;
           // an import cannot. Resume yes: the partial upload is this import's
           // own. Replace no: the app drops the duplicates it can see, but it
           // only sees the months the grid has loaded, so an entry it takes for
           // new can already be in the store - and answering yes there replaced
           // a stored event with an imported copy of itself, silently, for
           // events outside those months. Skipping is what the import already
           // tells the user happens to a duplicate, and the store is the only
           // place that knows. Both arguments are required: leave one out and
           // commitWatcher lands in its slot and the upload fails on an
           // undefined callback.
           let resume = function() { return peergos.shared.util.Futures.of(true); };
           let keepWhatIsThere = function() {
               if (uploadParams.onKept) {
                   uploadParams.onKept();
               }
               return peergos.shared.util.Futures.of(false);
           };
           this.context.getByPath(uploadParams.directoryPath).thenApply(uploadDir => {
               // Resolved and empty is not the same as failed, and it is what happens when
               // this session has no calendar of its own to import into - opening an entry
               // through a link is the ordinary way to get here. Left unchecked the line
               // below throws inside this callback, which settles nothing, and the spinner
               // stays up for good.
               let dir = uploadDir != null && uploadDir.isPresent() ? uploadDir.get() : null;
               if (dir == null) {
                   that.showMessage(true, that.translate('CALENDAR.ERROR.UPLOAD'));
                   uploadFuture.complete(false);
                   return null;
               }
               let transfer = uploadParams.transfer;
               that.getMirrorBatId(dir).thenCompose(mirrorBatId => dir.uploadSubtree(folderStream, mirrorBatId, that.context.network,
                   that.context.crypto, that.context.getTransactionService(),
                   resume, keepWhatIsThere, commitWatcher,
                   transfer != null ? transfer.isCancelled : transfers.never)).thenApply(res => {
                       transfers.finish(transfer);
                       uploadFuture.complete(true);
               }).exceptionally(function (throwable) {
                    transfers.finish(transfer);
                    if (! transfers.isCancelled(transfer))
                        that.showMessage(true, that.translate('CALENDAR.ERROR.UPLOAD'));
                    uploadFuture.complete(false);
               });
           // Without this the future never settles when the upload directory
           // cannot be resolved, and the spinner stays up for good.
           }).exceptionally(function (throwable) {
               that.showMessage(true, that.translate('CALENDAR.ERROR.UPLOAD'));
               uploadFuture.complete(false);
               return null;
           });
       }
       return uploadFuture;
    },
    prepareImportCalendarEvent: function(item, uploadParams) {
        let that = this;

        // itemDirPath, not eventDirPath: an imported task belongs in the
        // calendar's tasks/ directory and arrives in the same batch. The id
        // is checked here as the single-save path checks it: it is about to
        // become a filename, and this batch is the one path an imported
        // file's own UIDs take.
        let dirPath = this.itemDirPath(item);
        if (dirPath == null || ! this.isSafeEventId(item.Id)) {
            this.showMessage(true, this.translate('CALENDAR.ERROR.IMPORT.EVENT'));
            return;
        }
        // relative to the folder the upload starts from - see saveAllEvents
        if (uploadParams.within != null) {
            dirPath = dirPath.substring(uploadParams.within.length + 1);
        }
        let filename = item.Id + this.CALENDAR_FILE_EXTENSION;
        let encoder = new TextEncoder();
        let uint8Array = encoder.encode(item.item);
        let bytes = convertToByteArray(uint8Array);
        let fileSize = uint8Array.byteLength;

        // The uploader reports progress more than once per byte - it encrypts
        // and then uploads - so the bar counts a file the first time its own
        // size is reached and never again. Counting every report instead runs
        // the bar past its maximum and dismisses it before the upload ends.
        let updater = { done: 0, max: fileSize, counted: false };
        let updateProgressBar = function(len) {
            updater.done += len.value_0;
            if (updater.counted || updater.done < updater.max) {
                return;
            }
            updater.counted = true;
            uploadParams.progress.done++;
            that.$toast.update(uploadParams.progress.name,
               {content: {
                    component: ProgressBar,
                    props: {
                        title: uploadParams.progress.title,
                        done: uploadParams.progress.done,
                        max: uploadParams.progress.max
                    }
               }});
        };

        let foundDirectoryIndex = -1;
        let uploadDirectoryPath = dirPath;
        for(var i = 0 ; i < uploadParams.uploadPaths.length; i++) {
            if (uploadDirectoryPath == uploadParams.uploadPaths[i]) {
                foundDirectoryIndex = i;
                break;
            }
        }
        if (foundDirectoryIndex == -1) {
            uploadParams.uploadPaths.push(uploadDirectoryPath);
            uploadParams.fileUploadProperties.push([]);
            foundDirectoryIndex = uploadParams.uploadPaths.length -1;
        }
        let reader = new peergos.shared.user.fs.AsyncReader.ArrayBacked(bytes);
        let fup = new peergos.shared.user.fs.FileWrapper.FileUploadProperties(filename, callbacks.supplier(() => reader),
            (fileSize - (fileSize % Math.pow(2, 32))) / Math.pow(2, 32), fileSize, java.util.Optional.empty(), java.util.Optional.empty(), false,
            true, updateProgressBar);
        let fileUploadList = uploadParams.fileUploadProperties[foundDirectoryIndex];
        fileUploadList.push(fup);
    },
    // Every event and task from one import, written as a single batched
    // upload rather than a write per item: a file with hundreds of events
    // would otherwise be hundreds of round trips. The recursion this
    // replaced existed only to ask about each event in turn - the app owns
    // that conversation now and reports one summary at the end.
    saveAllEvents: function(calendar, data) {
        const that = this;
        this.removeSpinner();
        let items = (data && data.items) || [];
        // An import asks about its next file, and says what happened to this one, only once
        // this answer comes: written, cancelled from the progress bar, or failed - and how many
        // files were already stored and left as they were.
        let answer = function(outcome, kept) {
            if (data && typeof data.requestId === 'number') {
                that.postMessage({type: 'savedAll', requestId: data.requestId, outcome: outcome, kept: kept || 0});
            }
        };
        if (items.length == 0) {
            answer('done', 0);
            return;
        }
        // One import fills one calendar, written under whoever owns it: a calendar shared
        // with us lives under their name, not ours.
        let calendarName = items[0].calendarName;
        if (items.some(function(each) { return each.calendarName !== calendarName; })) {
            this.showMessage(true, this.translate('CALENDAR.ERROR.IMPORT.EVENT'));
            answer('failed', 0);
            return;
        }
        let owner = this.findCalendarOwner(calendarName) || this.context.username;
        // Uploaded from the calendar's own folder when it is shared with us: that is the folder
        // the share made writable, and the one above it is its owner's. Ours are uploaded from
        // the folder above, which is ours too, and which makes the calendar's folder if it is missing.
        let within = owner === this.context.username ? null : this.findCalendarDirectory(calendarName);
        // Each import's progress bar under a name of its own: a finished import's bar is closed a
        // second later by its name, which under a shared one would close the next import's too.
        let name = 'bulkImport-' + (++this.bulkImportCount);
        let title = this.translate("CALENDAR.IMPORT.MSG").replace("$ITEMS", items.length);
        let progress = {title: title, done: 0, max: items.length, name: name};
        let kept = 0;
        let texts = this.entryTexts;
        let uploads = {
            onKept: function() { kept++; },
            directoryPath: owner + "/.apps/" + this.CALENDAR_DIR_NAME + "/" + this.DATA_DIR_NAME + "/"
                + (within == null ? "" : within + "/"),
            within: within,
            uploadPaths: [],
            fileUploadProperties: [],
            progress: progress,
            name: name,
            title: title
        };
        // A single file finishes before a progress bar could be read, and
        // one that flashes and vanishes reads as a glitch.
        if (items.length > 1) {
            // A finished import's bar stays up for a second (below), and the next import can
            // begin within it: that bar goes now, so the one Cancel on screen is one that works.
            if (this.bulkImportBar != null) {
                this.$toast.dismiss(this.bulkImportBar);
            }
            this.bulkImportBar = name;
            uploads.transfer = transfers.start(name, 'upload');
            this.$toast({component: ProgressBar, props: progress}, {icon: false, timeout: false, id: name, closeButton: false});
        }
        items.forEach(function(item) { that.prepareImportCalendarEvent(item, uploads); });
        // Kept while it runs, so emptying a calendar can wait for it rather than delete a
        // folder this is still writing into, and a refresh rather than miss what it writes.
        let upload = this.bulkUpload(uploads);
        this.bulkImports.push(upload);
        let settled = function() {
            that.bulkImports = that.bulkImports.filter(function(each) { return each !== upload; });
        };
        upload.thenApply(function(done) { settled(); return null; })
            .exceptionally(function(throwable) { settled(); return null; });
        upload.thenApply(function(done) {
            that.removeSpinner();
            that.mirrorToDevice();
            // Closed here as well as by the count that fills it: a file left as it was never
            // reports progress, so the count can fall short, and the bar would stay up with a
            // Cancel that no longer belonged to anything.
            setTimeout(function() { that.$toast.dismiss(name); }, 1000);
            if (done && ! transfers.isCancelled(uploads.transfer)) {
                // one edited while this ran is stored as that by now
                items.forEach(function(item) { let path = that.entryPath(item); texts[path] = texts[path] || item.item; });
                // An import that waits for the answer says what happened itself, file by file.
                // A toast of its own as well would only repeat it - and toasts past the third
                // wait for room, so a few of them in a row held back the next import's
                // progress bar, and its Cancel, until they timed out.
                if (typeof data.requestId !== 'number') {
                    that.showMessage(false, that.translate('CALENDAR.IMPORT.COMPLETE'));
                }
                answer('done', kept);
                return;
            }
            // The bar dismisses itself on the last file; an upload that
            // failed never reaches it and would otherwise stay on screen.
            that.$toast.dismiss(name);
            let outcome = transfers.isCancelled(uploads.transfer) ? 'cancelled' : 'failed';
            that.readStoreAfterImport(calendar, function() { answer(outcome, kept); });
        }).exceptionally(function(throwable) {
            that.$toast.dismiss(name);
            that.removeSpinner();
            that.showMessage(true, that.translate('CALENDAR.ERROR.IMPORT.EVENT'));
            that.readStoreAfterImport(calendar, function() { answer('failed', kept); });
            return null;
        });
    },
    // The app shows every entry of an import as soon as it sends them, so a save that did not
    // finish - cancelled or failed - leaves it showing some that were never stored: the store is
    // read again, as a refresh reads it. `then` runs once the app has been reset for that read,
    // or once it cannot be: the answer to the import waits for it, since the reset clears the
    // grid, and would clear the entries of a next file imported before it arrived.
    readStoreAfterImport: function(calendar, then) {
        let that = this;
        let now = new Date();
        this.displaySpinner();
        this.getPropertiesFile(calendar).thenApply(function(props) {
            that.calendarProperties = props;
            that.load(calendar, now.getFullYear(), now.getMonth() + 1, then);
        }).exceptionally(function(t) {
            that.removeSpinner();
            then();
            return null;
        });
    },
    confirmImportCalendar: function(calendarName, importFunction, cancelFunction) {
        this.confirm_message= this.translate('CALENDAR.IMPORT.CALENDAR') + ' ' + calendarName + ' ?';
        this.confirm_body='';
        this.confirm_consumer_cancel_func = cancelFunction;
        this.confirm_consumer_func = importFunction;
        this.showConfirm = true;
    },

    // Every bucket - a month's [year, month], the recurring folder, the tasks folder - is
    // one directory under each calendar's, read the same way; only `parts` differs. A
    // calendar whose listing or read fails (a share revoked while we are open) settles as
    // empty, because a future that never completes strands the load behind a spinner
    // nothing clears. `listed`, when given, is called once every calendar's directory has
    // been listed and only the reading is left.
    readFromEachCalendar: function(parts, listed) {
        let that = this;
        let accumulator = [];
        let future = peergos.shared.util.Futures.incomplete();
        let expected = this.calendarProperties.calendars.length;
        if (expected == 0) {
            future.complete(accumulator);
            if (listed) {
                listed();
            }
            return future;
        }
        // this load's: one that replaces it meanwhile reads its own
        let texts = this.entryTexts;
        let unlisted = expected;
        let listedOnce = function() {
            if (--unlisted == 0 && listed) {
                listed();
            }
        };
        let settle = function(events) {
            accumulator.push(events);
            if (accumulator.length == expected) {
                future.complete(accumulator.reduce((a, b) => a.concat(b), []));
            }
        };
        this.calendarProperties.calendars.forEach(currentCalendar => {
            // One count per calendar, whichever way it ends.
            let settleOnce = that.onceOnly(settle);
            let path = that.fullDirPath(currentCalendar.name, [currentCalendar.directory].concat(parts).join('/')) + '/';
            that.readEntriesIn(currentCalendar.name, that.descend(that.calendarDirectory(currentCalendar), parts), listedOnce)
                .thenApply(res => {
                    // the first copy read, which is the one the app keeps
                    res.forEach(e => { if (! (path + e.file in texts)) texts[path + e.file] = e.data; });
                    settleOnce(res);
                })
                .exceptionally(function(t) { settleOnce([]); });
        });
        return future;
    },

    // The directory a calendar keeps its entries in, as the store holds it now.
    calendarDirectory: function(cal) {
        let root = cal.owner == null ? this.context.username : cal.owner;
        return this.context.getByPath(root + "/" + this.APPS_DIR_NAME + "/" + this.CALENDAR_DIR_NAME
            + "/" + this.DATA_DIR_NAME + "/" + cal.directory);
    },
    // The directory `parts` levels under one already resolved. Absent at any level is absent.
    descend: function(directory, parts) {
        let that = this;
        return parts.reduce(function(future, name) {
            return future.thenCompose(function(opt) {
                if (opt == null || ! opt.isPresent() || ! opt.get().isDirectory()) {
                    return peergos.shared.util.Futures.of(java.util.Optional.empty());
                }
                return opt.get().getChild(name, that.context.crypto.hasher, that.context.network);
            });
        }, directory);
    },
    // The names of a directory's own directories: the years of a calendar, the months of a year.
    directoryNames: function(directory) {
        let that = this;
        return directory.thenCompose(function(opt) {
            if (opt == null || ! opt.isPresent()) {
                return peergos.shared.util.Futures.of([]);
            }
            return opt.get().getChildren(that.context.crypto.hasher, that.context.network).thenApply(function(children) {
                return children.toArray().filter(function(f) { return f.isDirectory(); }).map(function(f) { return String(f.getName()); });
            });
        });
    },

    // Every entry in one directory, read in one pass from its listing: the entries are
    // listed in one batch, and each file's bytes taken from the listing it came in - an
    // entry's file is small enough to be stored with its metadata, so nothing more is
    // fetched for it. Reading each file by its path instead resolved the whole path again
    // for every one of them, decrypting this directory's listing each time, which put a few
    // hundred entries at seconds of the main thread. A directory that is not there is
    // empty; one that cannot be listed is an error. `onListed`, when given, is called once
    // the listing is over, however it ended.
    readEntriesIn: function(calendarName, directory, onListed) {
        let that = this;
        let future = peergos.shared.util.Futures.incomplete();
        let listed = this.onceOnly(onListed || function() {});
        let failed = function(t) {
            listed();
            future.completeExceptionally(t);
            return null;
        };
        directory.thenApply(function(dirOpt) {
            if (dirOpt == null || ! dirOpt.isPresent()) {
                listed();
                future.complete([]);
                return null;
            }
            dirOpt.get().getChildren(that.context.crypto.hasher, that.context.network).thenApply(function(children) {
                listed();
                that.readEntryFiles(calendarName, children.toArray().filter(function(f) { return ! f.isDirectory(); }), future);
                return null;
            }).exceptionally(failed);
            return null;
        }).exceptionally(failed);
        return future;
    },
    readEntryFiles: function(calendarName, files, future) {
        let that = this;
        let accumulator = [];
        if (files.length == 0) {
            future.complete(accumulator);
            return;
        }
        // Counted as each read settles, not as each one succeeds: another
        // device can delete a file between this listing and this read, and
        // waiting for a read that will never arrive strands the whole month
        // - on the load path that means a spinner nothing ever clears.
        let settled = 0;
        let settle = function() {
            settled++;
            if (settled == files.length) {
                future.complete(accumulator);
            }
        };
        files.forEach(function(file) {
            // One count per file, whichever way it ends: a throw after the
            // read succeeded reaches the handler below as well, and counting
            // that file twice would complete the month an entry short.
            let settleOnce = that.onceOnly(settle);
            that.readFileText(file).thenApply(function(text) {
                accumulator.push({calendarName: calendarName, file: file.getName(), data: text});
                settleOnce();
                return null;
            }).exceptionally(function(t) {
                settleOnce();
                return null;
            });
        });
    },

    getCalendarEventsForMonth: function(year, month) {
        return this.readFromEachCalendar([String(year), String(month)]);
    },

    // --- entries someone else owns ----------------------------------------------------
    // Kept as a snapshot of the owner's file with a pointer back to it, written into the
    // entry as X- properties the rest of the iCalendar world ignores. The snapshot is what
    // draws - offline, revoked or not - and the pointer is what brings it up to date.
    sharedPointerOf: function(icsText) {
        if (! this.isString(icsText)) {
            return null;
        }
        // Unfolded first: a long path arrives split across lines with a leading space.
        let text = icsText.replace(/\r?\n[ \t]/g, '');
        let read = function(name) {
            let found = text.match(new RegExp('^X-PEERGOS-SRC-' + name + ':(.*)$', 'm'));
            return found == null ? null : found[1].trim();
        };
        let owner = read('OWNER'), dir = read('DIR'), uid = read('UID'), path = read('PATH') || '';
        // Every segment that reaches a path is checked the way the save and delete paths
        // check theirs: a pointer is content, and content is never trusted with a path.
        if (owner == null || dir == null || uid == null || ! this.isSafeEventId(uid)
            || ! this.isSafeEventId(dir) || ! this.isSafeEventId(owner)
            || ! this.isSafePointerPath(path)) {
            return null;
        }
        return {owner: owner, dir: dir, uid: uid, path: path,
            modified: read('MODIFIED') || '', detached: read('DETACHED') === 'true'};
    },
    // <owner>/.apps/calendar/data/<dir>/<2026/9 | recurring>/<uid>.ics, which is where the
    // owner's own app keeps it.
    sharedPointerFromPath: function(fullPath, stamp) {
        let parts = this.isString(fullPath) ? fullPath.split('/').filter(p => p.length > 0) : [];
        if (parts.length < 6 || parts[1] !== this.APPS_DIR_NAME
            || parts[2] !== this.CALENDAR_DIR_NAME || parts[3] !== this.DATA_DIR_NAME) {
            return null;
        }
        let name = parts[parts.length - 1];
        if (name.length <= this.CALENDAR_FILE_EXTENSION.length
            || ! name.endsWith(this.CALENDAR_FILE_EXTENSION)) {
            return null;
        }
        let pointer = {owner: parts[0], dir: parts[4],
            uid: name.substring(0, name.length - this.CALENDAR_FILE_EXTENSION.length),
            path: parts.slice(5, parts.length - 1).join('/'), modified: stamp || '', detached: false};
        return this.isSafeEventId(pointer.uid) && this.isSafeEventId(pointer.dir)
            && this.isSafeEventId(pointer.owner) && this.isSafePointerPath(pointer.path)
            ? pointer : null;
    },
    // The middle of a source path: the months an entry can sit under, or `recurring`.
    isSafePointerPath: function(path) {
        if (! this.isString(path)) {
            return false;
        }
        if (path.length === 0) {
            return true;
        }
        return path.split('/').every(segment => this.isSafeEventId(segment));
    },
    sharedSourcePath: function(pointer) {
        let parts = [pointer.owner, this.APPS_DIR_NAME, this.CALENDAR_DIR_NAME,
            this.DATA_DIR_NAME, pointer.dir];
        if (pointer.path.length > 0) {
            parts = parts.concat(pointer.path.split('/').filter(p => p.length > 0));
        }
        return parts.join('/') + '/' + pointer.uid + this.CALENDAR_FILE_EXTENSION;
    },
    // Named for the owner as well as the entry: two people can share entries carrying the
    // same UID, and one of them would otherwise land on top of the other.
    sharedSnapshotName: function(pointer) {
        return pointer.owner + '-' + pointer.uid + this.CALENDAR_FILE_EXTENSION;
    },
    // Whatever the platform's date type prints, as long as it changes when the file does.
    sharedStamp: function(props) {
        return props == null || props.modified == null ? '' : String(props.modified);
    },
    // A snapshot's pointer is ours, not the owner's: it never goes back into their file.
    stripSharedPointer: function(icsText) {
        return this.isString(icsText) ? icsText.replace(/^X-PEERGOS-SRC-[A-Z]+:.*\r?\n/gm, '') : '';
    },
    buildSharedSnapshot: function(pointer, icsText) {
        let lines = ['X-PEERGOS-SRC-OWNER:' + pointer.owner,
            'X-PEERGOS-SRC-DIR:' + pointer.dir,
            'X-PEERGOS-SRC-UID:' + pointer.uid,
            'X-PEERGOS-SRC-PATH:' + pointer.path,
            'X-PEERGOS-SRC-MODIFIED:' + pointer.modified];
        if (pointer.detached) {
            lines.push('X-PEERGOS-SRC-DETACHED:true');
        }
        // Any pointer the source already carried is dropped first, so snapshotting a
        // snapshot - or the same entry twice - cannot stack them up.
        let body = this.stripSharedPointer(icsText);
        return body.replace(/(BEGIN:VEVENT\r?\n)/, '$1' + lines.join('\r\n') + '\r\n');
    },
    // The calendar of the user's own that a snapshot belongs in: their first writable one,
    // the same choice the app makes for anything else that has to land somewhere.
    ownCalendarName: function() {
        let all = this.calendarProperties == null ? [] : this.calendarProperties.calendars;
        for (var i = 0; i < all.length; i++) {
            let entry = all[i];
            if ((entry.owner == null || entry.owner == this.context.username) && entry.writable !== false) {
                return entry.name;
            }
        }
        return null;
    },
    writeSharedSnapshot: function(calendarName, pointer, icsText) {
        let dirPath = this.sharedDirPath(calendarName);
        if (dirPath == null) {
            return peergos.shared.util.Futures.of(false);
        }
        let bytes = convertToByteArray(new TextEncoder().encode(this.buildSharedSnapshot(pointer, icsText)));
        return this.writeCalendarFile(null, dirPath, this.sharedSnapshotName(pointer), bytes);
    },
    // One write of a file's whole contents, for the two places that reach a file directly
    // rather than through the calendar's own tree: a writable link, and an entry shared
    // with us.
    overwriteWithText: function(file, text) {
        let bytes = convertToByteArray(new TextEncoder().encode(text));
        let sizeHi = (bytes.length - (bytes.length % Math.pow(2, 32))) / Math.pow(2, 32);
        return file.overwriteFileJS(peergos.shared.user.fs.AsyncReader.build(bytes), sizeHi,
            bytes.length, this.context.network, this.context.crypto, len => {});
    },
    // Takes the snapshot from what is in the owner's file now, and tells the frame. Used
    // wherever the two have been found to differ, whichever of them moved.
    refreshSnapshotFrom: function(calendarName, pointer, file, writable) {
        let that = this;
        let stamp = this.sharedStamp(file.getFileProperties());
        return this.readFileText(file).thenApply(function(text) {
            let updated = Object.assign({}, pointer, {modified: stamp, detached: false});
            that.writeSharedSnapshot(calendarName, updated, text).thenApply(function(written) {
                that.postSharedState(calendarName, updated, writable, false,
                    that.buildSharedSnapshot(updated, text));
                return null;
            });
            return true;
        });
    },
    readFileText: function(file) {
        let that = this;
        let future = peergos.shared.util.Futures.incomplete();
        let props = file.getFileProperties();
        file.getInputStream(this.context.network, this.context.crypto, props.sizeHigh(), props.sizeLow(), function(read) {})
            .thenCompose(function(reader) {
                let size = that.getFileSize(props);
                let data = convertToByteArray(new Int8Array(size));
                return reader.readIntoArray(data, 0, data.length).thenApply(function(read) {
                    future.complete(new TextDecoder().decode(data));
                    return null;
                });
            }).exceptionally(function(throwable) {
                future.completeExceptionally(throwable);
                return null;
            });
        return future;
    },
    // The entry the user just opened belongs to someone else: it is kept beside a pointer
    // to their file rather than copied into a month of the user's own, where it would stop
    // matching what they have the moment they changed it.
    snapshotSharedEntry: function(calendar) {
        let that = this;
        let pointer = this.sharedPointerFromPath(this.openedFilePath, this.openedFileStamp);
        let calendarName = this.ownCalendarName();
        // Refused rather than attempted: a file outside the owner's calendar tree, a session
        // with no calendar of its own to keep it in, or a file holding no event - a shared
        // task is drawn from the task list, not from here. The caller then imports it the
        // way it always did, so nothing that used to open stops opening.
        if (pointer == null || calendarName == null || pointer.owner == this.context.username
            || ! /BEGIN:VEVENT/.test(String(this.importFile))) {
            return peergos.shared.util.Futures.of(false);
        }
        return this.writeSharedSnapshot(calendarName, pointer, this.importFile)
            .exceptionally(function(throwable) {
                that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE.EVENT'));
                return false;
            });
    },
    // Follows every snapshot's pointer and brings it up to date, after the first paint
    // rather than on the way to it. Three outcomes: unchanged, changed - rewrite and
    // redraw - and unreachable, which keeps the snapshot and says so.
    reconcileShared: function(calendar, token, entries) {
        let that = this;
        (entries || []).forEach(function(entry) {
            let pointer = that.sharedPointerOf(entry.data);
            if (pointer == null) {
                return;
            }
            // Marking an entry detached writes to the store, so every way of getting there
            // asks the same question the success path asks: is this still the current load?
            let giveUp = function() {
                if (token === that.loadToken) {
                    that.detachShared(entry, pointer);
                }
                return null;
            };
            that.context.getByPath(that.sharedSourcePath(pointer)).thenApply(function(fileOpt) {
                if (token !== that.loadToken) {
                    return null;
                }
                if (fileOpt == null || ! fileOpt.isPresent()) {
                    // Offline, revoked and deleted look the same through a capability on one
                    // file, so the snapshot stays and is marked rather than taken away on
                    // what may be nothing worse than a bad connection.
                    return giveUp();
                }
                let file = fileOpt.get();
                let stamp = that.sharedStamp(file.getFileProperties());
                let writable = file.isWritable();
                if (stamp === pointer.modified && ! pointer.detached) {
                    that.postSharedState(entry.calendarName, pointer, writable, false, null);
                    return null;
                }
                that.refreshSnapshotFrom(entry.calendarName, pointer, file, writable)
                    .exceptionally(giveUp);
                return null;
            }).exceptionally(giveUp);
        });
    },
    detachShared: function(entry, pointer) {
        if (pointer.detached) {
            this.postSharedState(entry.calendarName, pointer, false, true, null);
            return;
        }
        let updated = Object.assign({}, pointer, {detached: true});
        this.writeSharedSnapshot(entry.calendarName, updated, entry.data);
        this.postSharedState(entry.calendarName, updated, false, true, null);
    },
    // RFC 5545's revision count, bumped on every write-through so other clients can see
    // that a revision happened. It is not what decides a conflict here: an app that never
    // writes one - the owner's own, until now - would leave it standing still while the
    // file changed underneath.
    icsSequenceOf: function(icsText) {
        let found = this.isString(icsText)
            ? icsText.replace(/\r?\n[ \t]/g, '').match(/^SEQUENCE:(\d+)\s*$/m) : null;
        return found == null ? 0 : parseInt(found[1], 10);
    },
    withIcsSequence: function(icsText, sequence) {
        let line = 'SEQUENCE:' + sequence;
        return /^SEQUENCE:\d+\s*$/m.test(icsText)
            ? icsText.replace(/^SEQUENCE:\d+\s*$/m, line)
            : icsText.replace(/(BEGIN:VEVENT\r?\n)/, '$1' + line + '\r\n');
    },
    // A shared entry is saved where it lives: the owner's file. Only then is the snapshot
    // rewritten, and from what actually landed there rather than from what was sent - the
    // two saying different things is the failure this whole arrangement exists to avoid.
    sharedLane: function(data) {
        return 'shared:' + data.owner + ':' + data.uid;
    },
    saveSharedEntry: function(calendar, data, finished) {
        let that = this;
        let done = function(ok) {
            if (! ok) {
                that.showMessage(true, that.translate('CALENDAR.ERROR.SAVE.EVENT'));
            }
            finished();
        };
        if (! this.isString(data.item) || this.findCalendarDirectory(data.calendarName) == null) {
            done(false);
            return;
        }
        this.displaySpinner();
        this.readSharedSnapshot(calendar, data).thenApply(function(found) {
            if (found == null) {
                done(false);
                return null;
            }
            let pointer = found.pointer;
            that.context.getByPath(that.sharedSourcePath(pointer)).thenApply(function(fileOpt) {
                if (fileOpt == null || ! fileOpt.isPresent() || ! fileOpt.get().isWritable()) {
                    // Revoked, moved or simply out of reach: the snapshot says so instead of
                    // the save looking as though it landed.
                    that.detachShared({calendarName: data.calendarName, data: found.text}, pointer);
                    done(false);
                    return null;
                }
                let file = fileOpt.get();
                // Last-writer-wins underneath, so a save that would land on top of a change
                // nobody here has seen is refused and the snapshot brought up to date. A
                // moment remains between this look and the write: without a compare-and-set
                // in the filesystem there is no closing it.
                let stamp = that.sharedStamp(file.getFileProperties());
                if (stamp !== pointer.modified) {
                    that.refreshSnapshotFrom(data.calendarName, pointer, file, true)
                        .thenApply(function(refreshed) {
                            that.showMessage(true, that.translate('CALENDAR.SHARED.CHANGED'));
                            finished();
                            return null;
                        }).exceptionally(function(throwable) { done(false); return null; });
                    return null;
                }
                let outgoing = that.withIcsSequence(that.stripSharedPointer(data.item),
                    that.icsSequenceOf(found.text) + 1);
                that.overwriteWithText(file, outgoing)
                    .thenApply(function(updatedFile) {
                        let written = that.sharedStamp(updatedFile.getFileProperties());
                        let updated = Object.assign({}, pointer, {modified: written, detached: false});
                        let text = outgoing;
                        that.writeSharedSnapshot(data.calendarName, updated, text).thenApply(function(ok) {
                            that.postSharedState(data.calendarName, updated, true, false,
                                that.buildSharedSnapshot(updated, text));
                            done(true);
                            return null;
                        }).exceptionally(function(throwable) { done(false); return null; });
                        return null;
                    }).exceptionally(function(throwable) { done(false); return null; });
                return null;
            }).exceptionally(function(throwable) { done(false); return null; });
            return null;
        }).exceptionally(function(throwable) { done(false); return null; });
    },
    // An entry that moved takes its share with it. Where it sits encodes its date, so a
    // reschedule across a month or a year is a different file, and whoever it was shared
    // with would be left pointing at one that is about to be deleted. The new file is
    // granted before the old one goes, never after.
    carryShareAcross: function(item) {
        let that = this;
        let from = item.movedFrom;
        let owner = this.findCalendarOwner(item.calendarName);
        // Only ours to grant.
        if (from == null || (owner != null && owner !== this.context.username)) {
            return;
        }
        let oldDir = this.eventDirPath(item.calendarName, from.year, from.month, from.isRecurring);
        let newDir = this.eventDirPath(item.calendarName, item.year, item.month, item.isRecurring);
        if (oldDir == null || newDir == null || oldDir === newDir) {
            return;
        }
        let base = this.context.username + "/" + this.APPS_DIR_NAME + "/" + this.CALENDAR_DIR_NAME
            + "/" + this.DATA_DIR_NAME + "/";
        let filename = item.Id + this.CALENDAR_FILE_EXTENSION;
        let newPath = peergos.client.PathUtils.toPath((base + newDir).split('/'), filename);
        this.context.getDirectorySharingState(
            peergos.client.PathUtils.directoryToPath((base + oldDir).split('/'))).thenApply(function(state) {
                let shared = state.get(filename);
                if (shared == null) {
                    return null;
                }
                let readers = shared.readAccess, writers = shared.writeAccess;
                let anyone = function(set) { return set != null && set.toArray([]).length > 0; };
                // Each grant on its own: failing to carry one over is no reason to drop
                // the other.
                let grantWriters = function() {
                    if (anyone(writers)) {
                        that.context.shareWriteAccessWith(newPath, writers)
                            .exceptionally(function(throwable) { return null; });
                    }
                };
                if (anyone(readers)) {
                    that.context.shareReadAccessWith(newPath, readers)
                        .thenApply(function(done) { grantWriters(); return null; })
                        .exceptionally(function(throwable) { grantWriters(); return null; });
                } else {
                    grantWriters();
                }
                return null;
            }).exceptionally(function(throwable) { return null; });
    },
    // Where an entry has moved, the owner's re-share of its new path arrives as a feed
    // entry. Read from a cursor of the calendar's own: the unread badge belongs to the
    // newsfeed, and a scan here must never mark the user's social feed as read.
    repointMovedShares: function(calendar, token, entries) {
        let that = this;
        let future = peergos.shared.util.Futures.incomplete();
        let held = [];
        (entries || []).forEach(function(entry) {
            let pointer = that.sharedPointerOf(entry.data);
            if (pointer != null) {
                held.push({entry: entry, pointer: pointer});
            }
        });
        if (held.length === 0 || this.calendarProperties == null) {
            future.complete(entries);
            return future;
        }
        this.context.getSocialFeed().thenApply(function(feed) {
            let size = feed.getFeedSize();
            let seen = that.calendarProperties.feedIndex;
            let from = (typeof seen === 'number' && seen >= 0 && seen <= size) ? seen : 0;
            if (from >= size) {
                future.complete(entries);
                return null;
            }
            feed.getShared(from, size, that.context.crypto, that.context.network).thenApply(function(items) {
                // The load this belongs to may be over by now, and the list it was given
                // with it - a reload reads the snapshots again from scratch.
                if (token !== that.loadToken) {
                    future.complete(entries);
                    return null;
                }
                items.toArray([]).forEach(function(item) {
                    let moved = that.sharedPointerFromPath(String(item.path), '');
                    if (moved == null) {
                        return;
                    }
                    held.forEach(function(each) {
                        let pointer = each.pointer;
                        // Owner, calendar and entry all have to match, and only where it
                        // sits may differ. A UID is whatever an .ics says it is, so matching
                        // on that alone would let one person's share repoint another's
                        // snapshot at a file of their own.
                        if (moved.owner !== pointer.owner || moved.dir !== pointer.dir
                            || moved.uid !== pointer.uid || moved.path === pointer.path) {
                            return;
                        }
                        let updated = Object.assign({}, pointer, {path: moved.path, detached: false});
                        each.entry.data = that.buildSharedSnapshot(updated, each.entry.data);
                        each.pointer = updated;
                        that.writeSharedSnapshot(each.entry.calendarName, updated, each.entry.data);
                    });
                });
                that.rememberFeedIndex(calendar, size);
                future.complete(entries);
                return null;
            }).exceptionally(function(throwable) {
                future.complete(entries);
                return null;
            });
            return null;
        }).exceptionally(function(throwable) {
            future.complete(entries);
            return null;
        });
        return future;
    },
    rememberFeedIndex: function(calendar, index) {
        if (this.calendarProperties == null || this.calendarProperties.feedIndex === index) {
            return;
        }
        this.calendarProperties.feedIndex = index;
        this.updatePropertiesFile(calendar, this.calendarProperties);
    },
    // Only ever our own snapshot. The entry belongs to whoever shared it.
    // Finished once the file is gone, not when asked: the entry's lane, and the copy of the
    // calendar on the phone, would otherwise go on from a store that still holds it.
    deleteSharedEntry: function(calendar, data, finished) {
        let dirPath = this.sharedDirPath(data.calendarName);
        let pointer = {owner: data.owner, uid: data.uid};
        if (dirPath == null || ! this.isSafeEventId(data.uid) || ! this.isSafeEventId(data.owner)) {
            finished();
            return;
        }
        let filePath = peergos.client.PathUtils.toPath(dirPath.split('/'), this.sharedSnapshotName(pointer));
        calendar.deleteInternal(filePath, this.context.username)
            .thenApply(function(res) { finished(); return null; })
            .exceptionally(function(throwable) { finished(); return null; });
    },
    readSharedSnapshot: function(calendar, data) {
        let that = this;
        let future = peergos.shared.util.Futures.incomplete();
        let dirPath = this.sharedDirPath(data.calendarName);
        if (dirPath == null || ! this.isSafeEventId(data.uid) || ! this.isSafeEventId(data.owner)) {
            future.complete(null);
            return future;
        }
        let filePath = peergos.client.PathUtils.toPath(dirPath.split('/'),
            this.sharedSnapshotName({owner: data.owner, uid: data.uid}));
        calendar.readInternal(filePath, this.context.username).thenApply(function(bytes) {
            let text = new TextDecoder().decode(bytes);
            let pointer = that.sharedPointerOf(text);
            future.complete(pointer == null ? null : {pointer: pointer, text: text});
            return null;
        }).exceptionally(function(throwable) {
            future.complete(null);
            return null;
        });
        return future;
    },
    postSharedState: function(calendarName, pointer, writable, detached, data) {
        this.postMessage({type: 'sharedReconciled', calendarName: calendarName,
            owner: pointer.owner, uid: pointer.uid, writable: writable === true,
            detached: detached === true, data: data});
    },

    updateCalendarList: function(calendar) {
        let that = this;
        let modified = [false];
        let calendarsToDelete = [];
        let processed = [];
        let future = peergos.shared.util.Futures.incomplete();
        if (that.calendarProperties.calendars.length == 0) {
            future.complete(false);
        }
        let settle = function(currentCalendar, present, writable) {
            if (!present && currentCalendar.owner != null) { //unshared or deleted
                calendarsToDelete.push(currentCalendar);
                if (currentCalendar.owner == that.context.username)
                    modified[0] = true;
            }
            currentCalendar.writable = writable;
            processed.push(currentCalendar.name);
            if (processed.length == that.calendarProperties.calendars.length) {
                // The entry itself rather than its directory: ours and a shared one can sit
                // in directories of the same name, and the first match is not always this.
                calendarsToDelete.forEach(entry => {
                    let index = that.calendarProperties.calendars.indexOf(entry);
                    if (index === -1)
                        return;
                    that.calendarProperties.calendars.splice(index, 1);
                    // One shared with us may only be out of reach, which looks the same: it leaves the
                    // list until the file is read again, and stays in the file.
                    if (entry.owner != that.context.username)
                        that.calendarProperties.absent = that.absentCalendars().concat(entry);
                });
                future.complete(modified[0]);
            }
        };
        that.calendarProperties.calendars.forEach(currentCalendar => {
            let shared = currentCalendar.owner != null && currentCalendar.owner != that.context.username;
            if (shared) {
                // Someone else's calendar: whether it can be written to is the grant's to say,
                // and the grant can change after the import, so it is read on every load.
                let path = currentCalendar.owner + "/.apps/" + that.CALENDAR_DIR_NAME + "/" + that.DATA_DIR_NAME
                    + "/" + currentCalendar.directory;
                // the one made when the list was read, if this load is the one that read it
                let probe = that.writabilityProbes[currentCalendar.owner + "/" + currentCalendar.directory]
                    || that.context.getByPath(path);
                probe.thenApply(dirOpt => {
                    settle(currentCalendar, dirOpt.isPresent(), dirOpt.isPresent() && dirOpt.get().isWritable());
                }).exceptionally(t => {
                    settle(currentCalendar, true, false);
                    return null;
                });
                return;
            }
            // ours is kept whatever its listing says, so it is not listed
            if (currentCalendar.owner == null) {
                settle(currentCalendar, true, true);
                return;
            }
            let directoryPath = peergos.client.PathUtils.directoryToPath(currentCalendar.directory.split('/'));
            calendar.dirInternal(directoryPath, currentCalendar.owner).thenApply(filenames => {
                settle(currentCalendar, !filenames.isEmpty(), true);
            }).exceptionally(t => {
                // One of our own, and a listing that failed is no reason to drop it. Without
                // this the count below never comes in, the future never completes, and the
                // load waiting on it never happens - leaving the app on an empty grid with no
                // calendar to save into, no spinner, and nothing on screen saying why.
                settle(currentCalendar, true, true);
                return null;
            });
        });
        return future;
    },
    // --- Reminders ---------------------------------------------------------
    // The app sends the whole upcoming list whenever its entries change, and
    // this replaces what was scheduled before - so a deleted or moved entry
    // cannot leave an alarm behind. Nothing is sent anywhere: Android rings
    // them from the phone's own calendar, and everywhere else the page keeps
    // timers for the ones due while it is open.
    scheduleReminders: function(items) {
        // Android needs nothing here: the sync adapter writes a Reminders row
        // beside the event in the phone's own calendar, and the Android app
        // rings that whether this page is open or not. Everywhere else the
        // page raises them for as long as it is open.
        if (typeof window.Android !== "undefined" && window.Android) {
            return;
        }
        // Called through, not passed as a bare reference: the guard reads
        // `this` for its own helpers, and a detached method would lose it.
        this.scheduleReminderTimers(Array.isArray(items) ? items.filter(item => this.isValidReminder(item)) : []);
    },
    isValidReminder: function(item) {
        return item != null && this.isString(item.id) && typeof item.at === 'number'
            && isFinite(item.at) && this.isString(item.title) && this.isString(item.calendar);
    },
    // Desktop and browser: a timer per reminder, which lasts as long as the page
    // does - the view can come and go under it. setTimeout takes a 32-bit delay,
    // so anything beyond ~24 days could not be armed even if we wanted to; the
    // app's own horizon is shorter than that.
    scheduleReminderTimers: function(items) {
        let that = this;
        // The list this call is arming. Asking for permission is asynchronous,
        // and a newer list can land while that dialog is up - without this,
        // granting it would arm reminders that have already been replaced.
        let generation = ++reminderGeneration;
        let store = this.$store;
        let owner = this.context == null ? null : this.context.username;
        reminderTimers.forEach(timer => clearTimeout(timer));
        reminderTimers = [];
        if (typeof Notification === "undefined") {
            return;
        }
        let arm = function() {
            if (generation !== reminderGeneration) {
                return;
            }
            items.forEach(item => {
                let delay = item.at - Date.now();
                if (delay < 0 || delay > 86400000 * 24) {
                    return;
                }
                reminderTimers.push(setTimeout(() => {
                    // Signed out, or signed in as someone else, since this was
                    // armed: their calendar is not this alarm's to announce.
                    let now = store.state.context;
                    if (now == null || now.username !== owner) {
                        return;
                    }
                    new Notification(item.title, {body: that.reminderBody(item), tag: item.id});
                }, delay));
            });
        };
        if (Notification.permission === "granted") {
            arm();
        } else if (Notification.permission !== "denied" && items.length > 0) {
            Notification.requestPermission().then(result => { if (result === "granted") arm(); });
        }
    },
    reminderBody: function(item) {
        let when = new Date(item.at);
        let at = when.getHours() + ':' + (when.getMinutes() < 10 ? '0' : '') + when.getMinutes();
        return item.calendar ? item.calendar + ' · ' + at : at;
    },

    // The month on screen and the two the grid can scroll into without asking
    // for them. The visible one comes first: the reads run together, but it
    // is the one worth starting first.
    monthsAroundMonth: function(year, month) {
        return [{year: year, month: month},
                month == 12 ? {year: year + 1, month: 1} : {year: year, month: month + 1},
                month == 1 ? {year: year - 1, month: 12} : {year: year, month: month - 1}];
    },
    // --- Sharing driven by the calendar app's own modal ---
    // Read/write access and secret links. The sharing state is keyed by a
    // resolved file's own properties name, so the file has to be looked up
    // first rather than addressed by a path string.
    shareItemPath: function(req) {
        // Only our own can be shared: someone else's calendar lives under their name, and
        // nothing of theirs is ours to grant.
        let owner = this.findCalendarOwner(req.calendarName);
        if (owner != null && owner != this.context.username) {
            return null;
        }
        let base = this.context.username + "/.apps/" + this.CALENDAR_DIR_NAME + "/" + this.DATA_DIR_NAME;
        if (req.target == 'calendar') {
            let directory = this.findCalendarDirectory(req.calendarName);
            return directory == null ? null : {dir: base, name: directory};
        }
        // Same guard as the save/delete paths, and it matters most here:
        // createCalendarItemLink concatenates this into a plain string path
        // for createSecretLink, which normalises nothing.
        let sub = this.eventDirPath(req.calendarName, req.year, req.month, req.isRecurring);
        if (sub == null || !this.isSafeEventId(req.id)) {
            return null;
        }
        return {dir: base + "/" + sub, name: req.id + this.CALENDAR_FILE_EXTENSION};
    },
    // The frame can ask for the share dialog and nothing more: no recipient, no
    // access level, no link. What is granted, and to whom, is chosen here in
    // Peergos' own UI, by the person looking at it.
    openShareDialog: function(req) {
        let that = this;
        // The frame asks to share an entry the moment it is created, while the write that
        // makes the file is still in flight: that write is this host's own, so it is waited
        // for outright rather than polled for on a timer.
        this.afterPendingWrite(req.id, function() { that.resolveToShare(req, 5); });
    },
    // What the brief retry still covers: a write this host did not start - another client's,
    // or a batch import's - that is not there yet when the frame asks.
    resolveToShare: function(req, attemptsLeft) {
        let that = this;
        let missing = function() {
            if (attemptsLeft > 1) {
                that.shareRetry = setTimeout(function() { that.resolveToShare(req, attemptsLeft - 1); }, 600);
                return;
            }
            that.showMessage(true, that.translate('CALENDAR.ERROR.LOAD.FILE'));
        };
        let loc = this.shareItemPath(req);
        if (loc == null) {
            // Nothing about an unresolvable path improves by waiting.
            this.showMessage(true, this.translate('CALENDAR.ERROR.LOAD.FILE'));
            return;
        }
        let directoryPath = peergos.client.PathUtils.directoryToPath(loc.dir.split('/'));
        this.context.getByPath(loc.dir).thenApply(function(dirOpt) {
            let dir = dirOpt.isPresent() ? dirOpt.get() : null;
            if (dir == null) {
                missing();
                return;
            }
            dir.getChild(loc.name, that.context.crypto.hasher, that.context.network).thenApply(function(childOpt) {
                let file = childOpt.isPresent() ? childOpt.get() : null;
                if (file == null) {
                    missing();
                    return;
                }
                let name = file.getFileProperties().name;
                that.context.getDirectorySharingState(directoryPath).thenApply(function(state) {
                    let shared = state.get(name);
                    // String() per entry: toArray hands back Java strings carrying
                    // GWT internals, which Vue renders as [object Object].
                    let asNames = function(set) {
                        return set == null ? [] : set.toArray([]).map(function(u) { return String(u); });
                    };
                    that.sharedWithData = {
                        read_shared_with_users: shared == null ? [] : asNames(shared.readAccess),
                        edit_shared_with_users: shared == null ? [] : asNames(shared.writeAccess)
                    };
                    that.filesToShare = [file];
                    that.pathToShare = loc.dir.split('/');
                    that.shareDisplayName = req.displayName == null || String(req.displayName).length === 0
                        ? name : String(req.displayName).slice(0, 120);
                    that.showShare = true;
                });
            }).exceptionally(function(t) { missing(); });
        }).exceptionally(function(t) { missing(); });
    },
    closeShare: function() {
        this.showShare = false;
        this.filesToShare = [];
    },
    // The dialog hands back a file it has just rewritten; keeping the stale
    // handle would make a second share act on a version that no longer exists.
    updateSharedFile: function() {
        let that = this;
        let file = this.filesToShare[0];
        if (file == null)
            return;
        file.getLatest(this.context.network).thenApply(function(updated) {
            that.filesToShare = [updated];
        });
    },

    // Takes an entry back out of the in-memory list after its write failed.
    dropCalendarEntry: function(entry) {
        let at = this.calendarProperties.calendars.indexOf(entry);
        if (at > -1)
            this.calendarProperties.calendars.splice(at, 1);
    },
    nameExistsMessage: function(name) {
        return this.translate('CALENDAR.NAME.EXISTS').replace('$NAME', name);
    },
    // The app hands the .ics text over rather than downloading it itself: a
    // blob: URL never reaches the Android app's DownloadListener, and the
    // native bridge that takes the text instead only exists in this frame.
    downloadIcsFile: function(filename, text) {
        // The name comes from the frame, and it is about to be a filename.
        let safe = String(filename == null ? '' : filename).replace(/[\\\/\u0000-\u001f]/g, '_').slice(0, 120);
        if (safe === '' || safe === '.' || safe === '..') {
            safe = this.translate('CALENDAR.TITLE');
        }
        if (!safe.toLowerCase().endsWith(this.CALENDAR_FILE_EXTENSION)) {
            safe = safe + this.CALENDAR_FILE_EXTENSION;
        }
        if (typeof window.Android !== "undefined" && window.Android
                && typeof window.Android.saveToDownloads === "function") {
            // The native side reports its own completion, so no toast here.
            window.Android.saveToDownloads(safe, "text/calendar", text);
            return;
        }
        let url = window.URL.createObjectURL(new Blob([text], {type: "text/calendar;charset=utf-8"}));
        let link = document.createElement("a");
        link.href = url;
        link.download = safe;
        document.body.appendChild(link);
        link.click();
        document.body.removeChild(link);
        window.URL.revokeObjectURL(url);
        this.showMessage(false, this.translate('CALENDAR.EVENT.DOWNLOADED').replace("$NAME", safe));
    },
    // Opens the stored .ics in the Peergos Email app as a real attachment.
    // Only offered when the account has that app - the frame is told so in
    // `ping` and falls back to a mailto: summary when it doesn't.
    emailEvent: function(req) {
        let sub = this.eventDirPath(req.calendarName, req.year, req.month, req.isRecurring);
        if (sub == null || !this.isSafeEventId(req.id)) {
            this.showMessage(true, this.translate('CALENDAR.ERROR.LOAD.FILE'));
            return;
        }
        // Whose app directory it is kept in, not ours: an entry in a calendar somebody
        // shared lives under their name, and the file is only there.
        let owner = this.findCalendarOwner(req.calendarName) || this.context.username;
        let path = owner + "/.apps/" + this.CALENDAR_DIR_NAME + '/' + this.DATA_DIR_NAME + "/" + sub;
        this.openFileOrDir("Email", path, {filename: req.id + this.CALENDAR_FILE_EXTENSION});
    },
    showMessage: function(isError, message) {
        if (isError) {
            this.$toast.error(message, {timeout:false});
        } else {
            this.$toast(message)
        }
    }
    }
}
</script>

<style>
.calendar-view {
	display: grid;
	grid-template-rows: auto 1fr;
	height: calc(100vh - var(--pg-banner-height, 0px));
	overflow: hidden;
}
.calendar-view main{
	overflow: hidden;
	min-height: 0;
	display: flex;
	flex-direction: column;
}

</style>
