// TODO: split store in modules (UI, Settings, Storage, Drive,...)

const helpers = require("../mixins/storage/index.js");
let mirrorBatIdLookup = null;
// Reading the social state also takes in replies to follow requests, writing to the account's
// own files, and a read that finishes after a newer one would put older state back in the
// store. So only one runs at a time, and calls made meanwhile share one more read after it.
let socialReading = false;
let socialWaiting = null;
module.exports = Vuex.createStore({
	state: {
		windowWidth: window.innerWidth,
		// whether the primary input can hover, which is not the same question as the width
		coarsePointer: window.matchMedia != null && window.matchMedia("(hover: none)").matches,
		currentView: null,
		isDark: false,
		isSidebarOpen: false,
		showModal: false,
		currentModal: 'AppModal',

		quotaBytes: 0,
		usageBytes: 0,
		// what the files in the trash add up to, as far as they have been counted
		trashBytes: 0,
		isSecretLink: false,

		crypto: null,
		network: null,
		networkLoading: true,
		// the last attempt to reach the server failed, and another is scheduled
		networkRetrying: false,
		// the server cannot be reached: the browser says there is no connection, or a call
		// failed to reach it. What is cached on this device still shows; nothing is written.
		offline: false,
        context: null,
        mirrorBatId: null,
		download: null,
		open: null,
		initPath: null,

		paymentProperties: null,

		isLoggedIn: false,
		isAdmin: false,

		driveMenuTarget: null,
		path: [],
		currentFilename: "",
        currentFeedback: "",
		// urlProps: null

		socialData: {
			annotations: {},
			friends: [],
			followers: [],
			following: [],
			pending: [],
			pendingOutgoing: [],
			blocked: [],
			unfollowed: [],
			groupsNameToUid: {},
			groupsUidToName: {},
			groupUids: []
		},
        sandboxedApps: {
            appFileExtensionRegistrationMap: new Map(),
            appMimeTypeRegistrationMap: new Map(),
            appFileTypeRegistrationMap: new Map(),
            appFileExtensionWildcardRegistrationList: [],
            appMimeTypeWildcardRegistrationList: [],
            appFileTypeWildcardRegistrationList: [],
            appsInstalled: [],
            appsLoaded: false
        },
        shortcuts: {
            shortcutsMap: new Map()
        },
        // the sidebar as this account arranged it (mixins/sidebar); loaded once its file is read
        sidebar: {order: [], hidden: [], loaded: false}
	},

	getters: {
		currentTheme: (state) => {
			return state.isDark ? "dark-mode" : "";
		},
		isMobile:(state) => {
			return state.windowWidth < 1024;
		},
		// A phone, or anything else with no pointer to reveal a hover-only affordance. Width
		// alone strands a tablet: wider than the breakpoint, so it is handed the pointer's
		// affordances, with no pointer to use them. Matches the stylesheet's touch rules.
		isTouchLayout:(state) => {
			return state.windowWidth < 1024 || state.coarsePointer;
		},
		quota: (state) => {
			if (state.quotaBytes == 0)
				return "N/A";

			return helpers.convertBytesToHumanReadable(state.quotaBytes.toString());
		},
		usage: (state) => {
			if (state.usageBytes == 0)
				return "N/A";

			return helpers.convertBytesToHumanReadable(state.usageBytes.toString());
		},
		isSecretLink: (state) => {
			return state.context != null && state.context.username == null
		},
		getPath: (state) => {
			return '/' + state.path.join('/') + (state.path.length > 0 ? "/" : "");
		},
		currentFilename: (state) => {
			return state.currentFilename;
		},
		isPaid: (state) => {
			return state.paymentProperties != null && state.paymentProperties.isPaid()
		},
		getCurrentFeedback: (state) => {
			return state.currentFeedback;
		},
	},

	// Sync
	mutations: {
		// UI
		SET_WINDOW_WIDTH(state, payload) {
			state.windowWidth = payload;
		},
		SET_COARSE_POINTER(state, payload) {
			state.coarsePointer = payload;
		},
		SET_VIEW(state, payload) {
			state.view = payload;
		},
		SET_THEME(state, payload) {
			state.isDark = payload;
		},
		TOGGLE_THEME(state) {
			state.isDark = !state.isDark;
		},
		SET_SIDEBAR(state, payload) {
			state.isSidebarOpen = payload;
		},
		TOGGLE_SIDEBAR(state) {
			state.isSidebarOpen = !state.isSidebarOpen;
		},
		SET_MODAL(state, payload) {
			state.showModal = payload;
		},
		CURRENT_MODAL(state, payload) {
			state.currentModal = payload;
			state.showModal = true;
		},
		CURRENT_VIEW(state, payload) {
			state.currentView = payload;
		},

		// Settings
		SET_CRYPTO(state, payload) {
		    state.crypto = payload;
		},
		SET_NETWORK(state, payload) {
		    state.network = payload;
		},
		SET_NETWORK_LOADING(state, payload) {
		    state.networkLoading = payload;
		},
		SET_OFFLINE(state, payload) {
		    state.offline = payload;
		},
		SET_NETWORK_RETRYING(state, payload) {
		    state.networkRetrying = payload;
		},
		SET_CONTEXT(state, payload) {
		    state.context = payload;
		},
		SET_DOWNLOAD(state, payload) {
			state.download = payload;
		},
		SET_OPEN(state, payload) {
			state.open = payload;
		},
		SET_IS_SECRET_LINK(state, payload) {
			state.isSecretLink = payload;
		},
		SET_INIT_PATH(state, payload) {
			state.initPath = payload;
		},
		SET_PAYMENT_PROPERTIES(state, payload) {
			state.paymentProperties = payload;
		},

		// Storage
		SET_QUOTA(state, payload) {
			state.quotaBytes = payload;
		},
		SET_USAGE(state, payload) {
			state.usageBytes = payload;
		},

		// User
		USER_LOGIN(state, payload) {
			state.isLoggedIn = payload;
		},
		USER_ADMIN(state, payload) {
			state.isAdmin = payload;
		},
        SET_TRASH_BYTES(state, payload) {
			state.trashBytes = payload;
		},
        SET_MIRROR_BAT_ID(state, payload) {
			state.mirrorBatId = payload;
		},
		//Drive
		// SET_DRIVE_MENU_POSITION(state, payload) {
		// 	state.driveMenuPosition = payload;
		// },
		SET_DRIVE_MENU_TARGET(state, payload) {
			state.driveMenuTarget = payload;
		},
		SET_PATH(state, payload) {
			state.path = payload;
		},
		SET_CURRENT_FILENAME(state, payload) {
			state.currentFilename = payload;
		},
		// SET_URL_PROPS(state, payload) {
		// 	state.urlProps = payload;
		// },
		SET_CURRENT_FEEDBACK(state, payload) {
			state.currentFeedback = payload;
		},
		// Social
		SET_ANOTATIONS(state, payload) {
			state.socialData.annotations = payload;
		},
		SET_FRIENDS(state, payload) {
			state.socialData.friends = payload;
		},
		SET_FOLLOWERS(state, payload) {
			state.socialData.followers = payload;
		},
		SET_FOLLOWING(state, payload) {
			state.socialData.following = payload;
		},
        SET_FOLLOWING_ROOTS(state, payload) {
            state.socialData.followingRoots = payload;
        },
		SET_GROUP_TO_NAME(state, payload) {
			state.socialData.groupsUidToName = payload;
		},
		SET_GROUP_TO_UID(state, payload) {
			state.socialData.groupsNameToUid = payload;
		},
		SET_GROUP_UIDS(state, payload) {
			state.socialData.groupUids = payload;
		},
		SET_PENDING_INCOMING(state, payload) {
			state.socialData.pending = payload;
		},
		SET_PENDING_OUTGOING(state, payload) {
			state.socialData.pendingOutgoing = payload;
		},
		SET_BLOCKED(state, payload) {
			state.socialData.blocked = payload;
		},
		SET_UNFOLLOWED(state, payload) {
			state.socialData.unfollowed = payload;
		},
        //sandboxed Apps
        SET_FILE_EXTENSION_REGISTRATIONS(state, payload) {
            state.sandboxedApps.appFileExtensionRegistrationMap = payload;
        },
        SET_MIMETYPE_REGISTRATIONS(state, payload) {
            state.sandboxedApps.appMimeTypeRegistrationMap = payload;
        },
        SET_FILETYPE_REGISTRATIONS(state, payload) {
            state.sandboxedApps.appFileTypeRegistrationMap = payload;
        },
        SET_FILE_EXTENSION_WILDCARD_REGISTRATIONS(state, payload) {
            state.sandboxedApps.appFileExtensionWildcardRegistrationList = payload;
        },
        SET_MIMETYPE_WILDCARD_REGISTRATIONS(state, payload) {
            state.sandboxedApps.appMimeTypeWildcardRegistrationList = payload;
        },
        SET_FILETYPE_WILDCARD_REGISTRATIONS(state, payload) {
            state.sandboxedApps.appFileTypeWildcardRegistrationList = payload;
        },
        SET_SANDBOXED_APPS(state, payload) {
            state.sandboxedApps.appsLoaded = true;
            state.sandboxedApps.appsInstalled = payload;
        },
        SET_SHORTCUTS(state, payload) {
            state.shortcuts.shortcutsMap = payload;
        },
        SET_SIDEBAR_LAYOUT(state, payload) {
            state.sidebar = Object.assign({}, payload, {loaded: true});
        }
	},

	// Async
	actions: {
		updateQuota({ commit, state }, callback) {
			if (state.isSecretLink)
				return;
			let quota = state.context.getQuota();
			// as with usage: only the request's failure calls back with nothing
			quota.exceptionally(err => {
				if (callback != null) {
					callback(null);
				}
				return null;
			});
			return quota.thenApply(q => {
			    commit('SET_QUOTA', q)
				if (callback != null) {
					callback(q)
				}
            });
		},

		updateUsage({ commit, state }, callback) {
			if (state.isSecretLink) {
				// there is no account to ask for, and the callers still go on from here
				if (callback != null)
					callback(null);
				return;
			}

			let usage = state.context.getSpaceUsage(false);
			// The callers go on from here - a refresh, a spinner taken down - whatever the answer. Only
			// the request's failure calls back with nothing: one in a callback is not a second answer.
			usage.exceptionally(err => {
				if (callback != null) {
					callback(null);
				}
				return null;
			});
			return usage.thenApply(u => {
				commit('SET_USAGE', u);
                if (callback != null) {
                    callback(u)
                }
			});
		},

		updateMirrorBatId({ commit, state }) {
			if (state.isSecretLink)
				return Promise.resolve(java.util.Optional.empty());
			if (state.mirrorBatId != null)
				return Promise.resolve(state.mirrorBatId);
			// shared by every caller until it lands: an account without a mirror bat gets one made here
			if (mirrorBatIdLookup == null) {
				mirrorBatIdLookup = new Promise((resolve, reject) => {
					state.context.ensureMirrorId().thenApply(id => {
						commit('SET_MIRROR_BAT_ID', id);
						resolve(id);
					}).exceptionally(t => {
						mirrorBatIdLookup = null;
						reject(t);
						return null;
					});
				});
			}
			return mirrorBatIdLookup;
		},

		updatePayment({ commit, state }, callback) {
			state.context
				.getPaymentProperties(false)
				.thenApply(function (paymentProps) {
					commit("SET_PAYMENT_PROPERTIES", paymentProps);
					if (paymentProps.isPaid()) {
					    commit("SET_PAYMENT_PROPERTIES", paymentProps);
                                            if (callback != null)
                                                callback()
					}
				});
		},

		// asked outright, since an admin with nothing pending gets the same empty list as anyone
		// else. A server without the call falls back to that list, which finds an admin only
		// while someone is waiting for space
		updateAdmin({ commit, state }) {
			state.context.isAdmin().thenApply(isAdmin => {
				commit("USER_ADMIN", isAdmin);
			}).exceptionally(() => {
				state.context.getPendingSpaceRequests().thenApply(reqs => {
					if (reqs.toArray([]).length > 0)
						commit("USER_ADMIN", true);
				});
			});
		},

		updateSocial({ commit, state, dispatch }, callback) {
			if (socialReading) {
				if (socialWaiting == null)
					socialWaiting = [];
				socialWaiting.push(callback);
				return;
			}
			socialReading = true;
			let read;
			try {
				read = state.context.getSocialState();
			} catch (e) {
				socialReading = false;
				throw e;
			}
			return read.thenApply(function (socialState) {

				let annotations = {}
				socialState.friendAnnotations.keySet().toArray([]).map(name => annotations[name]=socialState.friendAnnotations.get(name))
				commit('SET_ANOTATIONS', annotations)


				let followerNames = socialState.followerRoots.keySet().toArray([])
				let followeeNames = socialState.followingRoots.toArray([]).map(function (f) { return f.getFileProperties().name })
				let friendNames = followerNames.filter(x => followeeNames.includes(x))
				followerNames = followerNames.filter(x => !friendNames.includes(x))
				followeeNames = followeeNames.filter(x => !friendNames.includes(x))

				commit('SET_FRIENDS', friendNames)
				commit('SET_FOLLOWERS', followerNames)
				commit('SET_FOLLOWING', followeeNames)
				commit('SET_FOLLOWING_ROOTS', socialState.followingRoots)

				let groupsUidToName = {}
				socialState.uidToGroupName.keySet().toArray([]).map(uid => groupsUidToName[uid] = socialState.uidToGroupName.get(uid))
				commit('SET_GROUP_TO_NAME', groupsUidToName)

				let groupsNameToUid = {}
				socialState.groupNameToUid.keySet().toArray([]).map(name => groupsNameToUid[name]=socialState.groupNameToUid.get(name));
				commit('SET_GROUP_TO_UID', groupsNameToUid)
				commit('SET_GROUP_UIDS', socialState.getGroupUids().toArray([]))

				let pendingOutgoingUsernames = [];
				socialState.pendingOutgoing.toArray([]).map(u => pendingOutgoingUsernames.push(u));
				commit('SET_PENDING_OUTGOING', pendingOutgoingUsernames)

				commit('SET_PENDING_INCOMING', socialState.pendingIncoming.toArray([]))

				let blockedUsernames = [];
				socialState.blocked.toArray([]).filter(u => u.length > 0).map(i => blockedUsernames.push(i));
				commit('SET_BLOCKED', blockedUsernames)

				// someone blocked is also unfollowed, but is only listed as blocked
				let unfollowedUsernames = socialState.unfollowed.toArray([]).filter(u => u.length > 0 && ! blockedUsernames.includes(u));
				commit('SET_UNFOLLOWED', unfollowedUsernames)

				if (callback != null) {
					callback()
				}


			}).exceptionally(function(throwable) {
				console.log(`Error retrieving social state ${throwable.getMessage()}`);
				// let the caller finish, e.g. stop its spinner, rather than wait for ever
				if (callback != null) {
					try {
						callback(throwable)
					} catch (e) {
						console.log(e)
					}
				}
			}).thenApply(function (result) {
				socialReading = false;
				let waiting = socialWaiting;
				socialWaiting = null;
				if (waiting != null)
					dispatch('updateSocial', err => waiting.forEach(c => { if (c != null) c(err) }));
				return result;
			});
		}
	}
});
