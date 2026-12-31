<template>
	<div class="layout">
		<!-- the connection, while it is gone and for a moment after it is back -->
		<div v-if="bannerText != null" ref="banner" class="pg-offline" :class="{ 'pg-offline--back': ! offline }" role="status" aria-live="polite">
			{{ translate(bannerText) }}
			<button v-if="offline" type="button" class="pg-offline__retry" :disabled="retrying || offlineProbeInFlight" @click="tryAgain">{{ translate("OFFLINE.RETRY") }}</button>
		</div>

		<!-- modals -->
		<component v-if="showModal" :is="currentModal"></component>

		<!-- navigation -->
		<AppNavigation v-if="isLoggedIn" />

		<!-- needs restyle -->
		<section v-if="isSecretLink && this.context == null">
		    <AppIcon icon="logo-full" class="sprite-test" />
                    <div v-if="secretLinkError != null" class="pg-empty secret-link-unavailable" role="alert">
                        <span class="pg-empty__mark" aria-hidden="true">
                            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 17H7A5 5 0 0 1 7 7h2"/><path d="M15 7h2a5 5 0 0 1 4 8"/><path d="M8 12h3"/><path d="m2 2 20 20"/></svg>
                        </span>
                        <h2>{{ translate("LINK.UNAVAILABLE") }}</h2>
                        <p>{{ secretLinkError }}</p>
                    </div>
                    <div class="pg-center" v-else>
			<h2>Loading file...</h2>
                    </div>
                    <LinkPassword
                        v-if="showLinkPassword"
                        v-on:hide-modal="showLinkPassword = false"
                        :title="'Enter link password'"
                        :future="future"
                        />
		</section>

		<section class="login-register" v-if="!isLoggedIn && !isSecretLink">
			<!-- the project's site, in a tab of its own, so the sign-in stays where it is -->
			<a class="login-register__home" href="https://peergos.org" target="_blank" rel="noopener noreferrer"
			   aria-label="peergos.org" title="peergos.org">
				<AppIcon icon="logo-full" class="sprite-test" />
			</a>

			<!-- the desktop app's server, and a way to change it -->
			<div class="desktop-server-bar" v-if="isDesktopProxy">
				<span class="desktop-server-bar__url">{{ desktopServerDisplayUrl }}</span>
				<button type="button" class="desktop-server-bar__gear" @click="showServerModal = true"
				        :title="translate('LOGIN.SERVER.TITLE')" :aria-label="translate('LOGIN.SERVER.TITLE')">
					<AppIcon icon="gear" />
				</button>
			</div>

			<div v-if="showServerModal" class="pg-dialog__mask" @click="showServerModal = false">
				<div class="pg-dialog desktop-server-dialog" role="dialog" aria-modal="true" :aria-label="translate('LOGIN.SERVER.TITLE')" @click.stop>
					<header class="pg-dialog__head">
						<h2 class="pg-dialog__title">{{ translate("LOGIN.SERVER.TITLE") }}</h2>
						<DialogClose @close="showServerModal = false"/>
					</header>
					<div class="pg-dialog__body desktop-server">
						<dl class="pg-facts">
							<div class="pg-facts__item">
								<dt>{{ translate("LOGIN.SERVER.ACTIVE") }}</dt>
								<dd class="desktop-server__value">{{ activeDesktopServerUrl }}</dd>
							</div>
						</dl>
						<input
							id="desktop-server-url"
							class="pg-input"
							type="url"
							autocomplete="off"
							v-model="desktopServerUrl"
							:placeholder="translate('SETTINGS.SERVER.PLACEHOLDER')"
							:aria-label="translate('SETTINGS.SERVER.PLACEHOLDER')"
						/>
						<p class="pg-note">{{ translate("LOGIN.SERVER.RESTART") }}</p>
						<p class="desktop-server__error" v-if="desktopServerConnectionError.length > 0">
							{{ desktopServerConnectionError }}
						</p>
						<p class="desktop-server__success" v-if="desktopServerSaved">
							{{ translate("SETTINGS.SERVER.UPDATED") }}
						</p>
					</div>
					<footer class="pg-dialog__foot">
						<div class="pg-dialog__actions">
							<span class="pg-dialog__spacer"></span>
							<button type="button" class="pg-btn pg-btn--primary"
							        :disabled="desktopServerBusy || desktopServerUrl.trim().length === 0"
							        @click="saveDesktopServer()">
								{{ translate("LOGIN.SERVER.SAVE") }}
							</button>
						</div>
					</footer>
				</div>
			</div>

			<!-- a kept sign-in opens: no form, as password managers would take it as one to fill in -->
			<div v-if="signInStage === 'opening'" class="login-register__opening" role="status">
				<div class="pg-bar"><span></span></div>
				<p>{{ translate("LOGIN.SIGNING_IN") }}</p>
			</div>
			<AppTabs ref="tabs" v-show="signInStage === 'form'">
				<p class="pg-callout demo-warning" v-if="isDemo">
					<span><strong>WARNING:</strong> This is a demo server and all data
					will be cleared periodically. If you want to create a
					<i>permanent</i> account, please go
					<a href="https://peergos.net?signup=true">here</a>.</span>
				</p>
                                <AppTab :title="translate('APP.LOGIN')">
					<Login @initApp="init()" @stage="stage => signInStage = stage" />
				</AppTab>
                                <AppTab :title="translate('MIRROR.TITLE')">
                                        <Mirror />
                                </Apptab>
				<AppTab :title="translate('APP.SIGNUP')">
					<Signup :token="token" />
				</AppTab>
			</AppTabs>
		</section>

    	<ServerMessages v-if="context != null"/>

		<!-- Main view container -->
		<section class="content" :class="{ 'sidebar-margin': isSidebarOpen }" v-if="isLoggedIn || isSecretLink">
			<!-- App views (pages) ex-filesystem-->
			<transition name="fade" mode="out-in">
				<component
					ref="appView"
					v-if="isLoggedIn || isSecretLink"
					:is="currentView"
				/>
			</transition>
		</section>



		<Toaster/>
	</div>
</template>

<script>
const callbacks = require("../mixins/callbacks/index.js");
const AppIcon = require("AppIcon.vue");
const Toaster = require("./toast/Toaster.vue");
const localServer = require("../mixins/localserver/index.js");
const UriDecoder = require("../mixins/uridecoder/index.js");
const offlineMixin = require("../mixins/offline/index.js");
const DialogClose = require("./dialog/DialogClose.vue");
const AppNavigation = require("./navigation/AppNavigation.vue");
const ModalAuthSettings = require("./modal/ModalAuthSettings.vue");
const ModalTour = require("./modal/ModalTour.vue");
const ModalHelp = require("./modal/ModalHelp.vue");
const ModalSpace = require("./modal/ModalSpace.vue");
const ModalPro = require("./modal/ModalPro.vue");
const ModalCancel = require("./modal/ModalCancel.vue");
const ModalPassword = require("./modal/ModalPassword.vue");
const ModalAccount = require("./modal/ModalAccount.vue");
const ModalProfile = require("./modal/ModalProfile.vue");
const ModalLanguage = require("./modal/ModalLanguage.vue");
const ModalVersion = require("./modal/ModalVersion.vue");
const ModalFeedback = require("./modal/ModalFeedback.vue");
const ModalMigrate = require("./modal/ModalMigrate.vue");
const LinkPassword = require("./LinkPassword.vue");

const NETWORK_RETRY_MIN_MILLIS = 2000;
const NETWORK_RETRY_MAX_MILLIS = 60000;
// how often the server is asked whether it is there, how often once it isn't, how soon after one question
// that failed, and how long it has to answer
const PROBE_MILLIS = 30000;
const OFFLINE_PROBE_MILLIS = 15000;
const PROBE_AGAIN_MILLIS = 2000;
const PROBE_TIMEOUT_MILLIS = 10000;

/* Safari only grew addEventListener on a media query in version 14, and the app still runs
   where it has not, so both spellings live here rather than at each call site. */
function onQueryChange(query, handler) {
    if (query.addEventListener)
        query.addEventListener("change", handler);
    else
        query.addListener(handler);
}

function offQueryChange(query, handler) {
    if (query.removeEventListener)
        query.removeEventListener("change", handler);
    else
        query.removeListener(handler);
}

const AppTab = require("./tabs/AppTab.vue");
const AppTabs = require("./tabs/AppTabs.vue");

const Login = require("./Login.vue");
const Signup = require("./Signup.vue");
const Mirror = require("./Mirror.vue");

const Drive = require("../views/Drive.vue");
const NewsFeed = require("../views/NewsFeed.vue");
const Social = require("../views/Social.vue");
const AddressBook = require("../views/AddressBook.vue");
const Calendar = require("../views/Calendar.vue");
const Launcher = require("../views/Launcher.vue");
const SharedWith = require("../views/SharedWith.vue");
const Sync = require("../views/Sync.vue");
const Mount = require("../views/Mount.vue");
const Trash = require("../views/Trash.vue");

const ServerMessages = require("./ServerMessages.vue");

const routerMixins = require("../mixins/router/index.js");
const ToastAction = require("./toast/ToastAction.vue");
const launcherMixin = require("../mixins/launcher/index.js");
const sandboxAppMixins = require("../mixins/sandbox/index.js");
const sidebarMixin = require("../mixins/sidebar/index.js");
const loopback = require("../mixins/loopback/index.js");
const i18n = require("../i18n/index.js");

module.exports = {
	components: {
		Toaster,
	    AppIcon,
		DialogClose,
		AppNavigation,
		ModalAuthSettings,
		ModalTour,
		ModalHelp,
		// TODO: lazy load dynamic components
		// ModalTour: () => import("~/components/modal/ModalTour"),
		ModalSpace,
	        ModalPro,
                ModalCancel,
		ModalPassword,
		ModalAccount,
		ModalMigrate,
		ModalProfile,
		ModalLanguage,
		ModalVersion,
                ModalFeedback,
		ServerMessages,
	        Drive,
                LinkPassword,
		NewsFeed,
		Social,
		AddressBook,
		Calendar,
		Launcher,
		SharedWith,
                Sync,
                Mount,
                Trash,
		AppTab,
		AppTabs,
		Login,
		Signup,
                Mirror
	},

	data() {
		return {
		    token: "",
                    // what the sign-in page shows: the card with its 'form', or a kept sign-in 'opening'
                    signInStage: null,
                    showLinkPassword: false,
                    // the reason a secret link could not be opened, shown in place of the loading page
                    secretLinkError: null,
                    future:null,
                    desktopServerUrl: "",
                    activeDesktopServerUrl: "",
                    savedDesktopServerUrl: "",
                    desktopServerBusy: false,
                    desktopServerSaved: false,
                    desktopServerConnectionError: "",
                    showServerModal: false,
                    isDesktopProxy: false,
                    networkRetryTimer: null,
                    networkRetryDelay: NETWORK_RETRY_MIN_MILLIS,
                    networkAttemptInFlight: false,
                    noNetwork: navigator.onLine === false,
                    probeFailed: false,
                    backOnline: false,
                    backOnlineTimer: null,
                    offlineProbeTimer: null,
                    offlineProbeInFlight: false,
                    retrying: false
		};
	},

	computed: {
	    ...Vuex.mapState([
		"isLoggedIn",
		"offline",
		"isDark",
		"isSidebarOpen",
		"showModal",
		"currentModal",
		"currentView",
		"crypto",
		"network",
		"context"
	    ]),
	    ...Vuex.mapGetters(["isSecretLink", "getPath"]),
	    bannerText() {
		if (this.offline)
		    return this.noNetwork ? "OFFLINE.BANNER" : "OFFLINE.SERVER";
		return this.backOnline ? "OFFLINE.BACK" : null;
	    },
	    isDemo() {
		return (
		    window.location.hostname == "peergos-demo.net" &&
			this.isSecretLink === false
		);
	    },
	    isLocalhost() {
		return loopback.isLoopbackHost(window.location.hostname);
	    },
	    // only the desktop and Android apps' own page asks by itself: a server elsewhere would learn when it is open
	    asksServer() {
		return this.offline || this.isLocalhost;
	    },
            isSecretLink() {
                return this.getSecretLinkProps().secretLink == true;
            },
            desktopServerChanged() {
                return this.desktopServerUrl.trim() !== this.savedDesktopServerUrl;
            },
            desktopServerDisplayUrl() {
                return (this.activeDesktopServerUrl || 'https://peergos.net').replace(/^https?:\/\//, '');
            },
	},

	mixins: [routerMixins, sandboxAppMixins, launcherMixin, sidebarMixin, i18n, localServer, UriDecoder, offlineMixin],

	watch: {
	    // the browser's own bar takes the page's colour, in either theme
	    isDark() {
		const meta = document.querySelector('meta[name="theme-color"]');
		if (meta != null)
		    meta.setAttribute("content", getComputedStyle(document.documentElement).getPropertyValue("--bg").trim());
	    },
	    // the tab, the history and a screen reader name the view, not only the app (WCAG 2.4.2)
	    currentView(view) {
		const label = {Launcher: "LAUNCHER", Drive: "DRIVE", SharedWith: "SHAREDWITH", Sync: "SYNC", Mount: "MOUNT",
			       NewsFeed: "NEWSFEED", Social: "SOCIAL", Calendar: "CAL", AddressBook: "ADDRESSBOOK",
			       Email: "EMAIL", Trash: "TRASH"}[view];
		document.title = label == null ? "Peergos" : this.translate("APPNAV." + label) + " - Peergos";
	    },
	    offline(isOffline) {
		this.probeIn(isOffline ? OFFLINE_PROBE_MILLIS : PROBE_MILLIS);
		// what signing in without the server couldn't read
		if (! isOffline && this.isLoggedIn && this.context != null)
		    this.updateAccount();
	    },
	    bannerText: {
		handler() {
		    this.makeRoomForBanner();
		    if (this.$refs.banner != null && this.bannerObserver != null)
			this.bannerObserver.observe(this.$refs.banner);
		},
		flush: "post",
	    },
	    network(newNetwork) {
		this.isFirefox =
		    navigator.userAgent.toLowerCase().indexOf("firefox") > -1;
		this.isSafari =
		/constructor/i.test(window.HTMLElement) ||
		    (function (p) {
			return p.toString() === "[object SafariRemoteNotification]";
		    })(!window["safari"] || safari.pushNotification);
		var that = this;
		const href = window.location.href;
		var fragment = window.location.hash.substring(1);
		var props = this.getSecretLinkProps();
		if (href.includes("?signup=true")) {
		    this.$refs.tabs.selectTab(2);

		    if (href.includes("token=")) {
			var urlParams = new URLSearchParams(window.location.search);
			this.token = urlParams.get("token");
		    }
		} else if (props.secretLink) {
		    // this is a secret link
		    console.log("Navigating to secret link...");
		    this.gotoSecretLink(props);
		} // else this.login();
		this.checkIfDomainNeedsUnblocking();
	    },
	},

    created() {
	this.$store.commit("SET_CRYPTO", peergos.shared.Crypto.initJS());
	peergos.shared.user.fs.archive.Inflate.initJS();
	this.updateNetwork();

	window.addEventListener("online", this.onOnline);
	window.addEventListener("offline", this.onOffline);
	document.addEventListener("visibilitychange", this.onVisibilityChange);
	window.addEventListener("hashchange", this.onUrlChange, false);
	this.bannerObserver = typeof ResizeObserver === "function" ? new ResizeObserver(this.makeRoomForBanner) : null;
	if (this.noNetwork || this.isLocalhost)
	    this.probeOnline();
	window.addEventListener("resize", this.onWindowResize, { passive: true });
    },

    beforeUnmount() {
	clearTimeout(this.networkRetryTimer);
	clearTimeout(this.backOnlineTimer);
	clearTimeout(this.offlineProbeTimer);
	window.removeEventListener("online", this.onOnline);
	window.removeEventListener("offline", this.onOffline);
	document.removeEventListener("visibilitychange", this.onVisibilityChange);
	window.removeEventListener("hashchange", this.onUrlChange);
	window.removeEventListener("resize", this.onWindowResize);
	if (this.coarsePointerQuery)
	    offQueryChange(this.coarsePointerQuery, this.onCoarsePointerChange);
	if (this.darkModeQuery)
	    offQueryChange(this.darkModeQuery, this.onDarkModeChange);
    },

    mounted() {
	let localTheme = localStorage.getItem("theme");
        const darkModeMql = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)');
        let prefersDark = darkModeMql && darkModeMql.matches;
        if (localTheme == null && prefersDark)
           localTheme = "dark-mode";
	document.documentElement.setAttribute("data-theme", localTheme);
	// the page says which language it is in, so screen readers voice it and capitals follow its rules
	document.documentElement.setAttribute("lang", this.languageCode());
	this.$store.commit("SET_THEME", localTheme == "dark-mode");
        // a tablet that gets a mouse, or loses one, changes the answer mid-session
        this.coarsePointerQuery = window.matchMedia && window.matchMedia("(hover: none)");
        if (this.coarsePointerQuery)
            onQueryChange(this.coarsePointerQuery, this.onCoarsePointerChange);
        // the Android app keeps the page when the system switches between light and dark
        this.darkModeQuery = darkModeMql;
        if (darkModeMql)
            onQueryChange(darkModeMql, this.onDarkModeChange);
        this.loadDesktopServerSettings();
    },

	methods: {
        onCoarsePointerChange(e) {
            this.$store.commit("SET_COARSE_POINTER", e.matches);
        },

        /* with no theme chosen in the app, the page follows the system's as it changes */
        onDarkModeChange(e) {
            if (localStorage.getItem("theme") != null)
                return;
            document.documentElement.setAttribute("data-theme", e.matches ? "dark-mode" : null);
            this.$store.commit("SET_THEME", e.matches);
        },

        /* the sidebar is a panel below this width and a rail above it, and the views that
           ask are not all mounted at once, so the shell keeps the answer */
        onWindowResize() {
            if (window.innerWidth !== this.$store.state.windowWidth)
                this.$store.commit("SET_WINDOW_WIDTH", window.innerWidth);
        },
        /* what fills the window starts under the banner, which is two lines on a narrow screen */
        makeRoomForBanner() {
            const banner = this.$refs.banner;
            document.documentElement.style.setProperty("--pg-banner-height", (banner == null ? 0 : banner.offsetHeight) + "px");
        },
        ...Vuex.mapActions([
	    'updateQuota',
	    'updateUsage',
	    'updatePayment',
	    'updateAdmin',
	    'updateMirrorBatId'
	]),
        formatNetworkError(throwable) {
            let message = "";
            try {
                message = throwable != null && throwable.getMessage != null ? throwable.getMessage() : "" + throwable;
            } catch (e) {
                message = "" + throwable;
            }
            if (message == null)
                message = "";
            try {
                // the server's message is url encoded, a + for each space
                message = this.uriDecode(message);
            } catch (e) {}
            if (this.isCertificateError(message))
                return this.translate("LOGIN.SERVER.CERTIFICATE");
            return this.translate("LOGIN.SERVER.NETWORK") + (message.length > 0 ? " " + message : "");
        },
        isCertificateError(message) {
            return message.indexOf("PKIX path building failed") >= 0 ||
                message.indexOf("certificate_unknown") >= 0 ||
                message.indexOf("unable to find valid certification path") >= 0;
        },
        loadDesktopServerSettings() {
            if (! this.isLocalhost || this.isLoggedIn || this.isSecretLink) {
                return;
            }
            let that = this;
            this.localPost("/peergos/v0/config/server-url/get").then(function(result) {
                that.isDesktopProxy = true;
                let savedUrl = result.configured && result.configured.length > 0 ? result.configured : "";
                that.activeDesktopServerUrl = result.current;
                that.savedDesktopServerUrl = savedUrl;
                that.desktopServerUrl = savedUrl;
            }).catch(function(err) {
                // Config endpoint not available - this is a real Peergos server, not a desktop proxy
            });
        },
        saveDesktopServer() {
            if (! this.isLocalhost || this.desktopServerBusy) {
                return;
            }
            let that = this;
            this.desktopServerBusy = true;
            this.desktopServerSaved = false;
            let newServerUrl = this.desktopServerUrl.trim();
            this.localPost("/peergos/v0/config/server-url/set?url=" + encodeURIComponent(newServerUrl)).then(function(result) {
                that.desktopServerBusy = false;
                that.savedDesktopServerUrl = result.serverUrl != null ? result.serverUrl : "";
                that.desktopServerUrl = that.savedDesktopServerUrl;
                that.desktopServerSaved = true;
            }).catch(function(err) {
                that.desktopServerBusy = false;
                let error = err.message != null ? err.message : err;
                that.$toast.error(that.translate("LOGIN.SERVER.ERROR") + " " + error, {timeout:false});
            });
        },

	init() {
	    const that = this;
	    if (this.context != null && this.context.username == null) {
		// App.vue from a secret link
	    } else {
            this.updateMirrorBatId();
            // Nothing on the first screen needs these, and each is a round trip to the server,
            // so they wait for the drive's first listing (or a moment, if the first view is
            // something else): fired beside it, they took the server's handlers while the
            // listing's reads queued. None of them needs the launcher, so a launcher that fails
            // to come up at sign-in leaves the account its usage, plan, admin rights and apps.
            this.afterFirstListing(() => {
                // unless the user has signed out in the meantime
                if (this.context == null)
                    return;
                this.updateAccount();
            });
            this.initSandboxedApps();
            peergos.shared.user.App.init(this.context, "launcher").thenApply(launcher => {
                that.loadShortcutsFile(launcher).thenApply(shortcutsMap => {
                    that.$store.commit("SET_SHORTCUTS", shortcutsMap);
                });
                that.loadSidebar(launcher);
            }).exceptionally(t => {
                console.log("Couldn't start the launcher: " + t);
                return null;
            });
            this.checkForNewerRelease();
	    }
	},
        updateAccount() {
            this.updateUsage();
            this.updateQuota();
            this.updatePayment();
            this.updateAdmin();
        },
        // After the next render, which is when the view of the first screen exists. The drive
        // keeps a list of what to call when its listing is next refreshed; the other views do not.
        afterFirstListing(then) {
            let done = false;
            const once = () => {
                if (done)
                    return;
                done = true;
                then();
            };
            this.$nextTick(() => {
                let view = this.$refs.appView;
                if (view != null && Array.isArray(view.onUpdateCompletion)) {
                    view.onUpdateCompletion.push(once);
                    // the drive only runs its queue when a listing changes its files, so an empty
                    // folder, or one that fails to list, would never run it
                    setTimeout(once, 5000);
                } else
                    setTimeout(once, 1500);
            });
        },
        checkForNewerRelease() {
            const isAndroid = navigator.userAgent.toLowerCase().indexOf("android") > -1;
            if (this.isLocalhost && isAndroid)
                return;
            const that = this;
            this.context.newerRelease().thenApply(version => {
                if (version == null)
                    return;
                if (that.isLocalhost) {
                    // the flatpak updates itself
                    that.localPost("/peergos/v0/sync/use-host-dir-chooser")
                        .catch(() => false)
                        .then(isFlatpak => {
                            if (isFlatpak === true)
                                return;
                            that.$toast.info({
                                component: ToastAction,
                                props: {
                                    text: that.translate("RELEASE.NEWER.DOWNLOAD").replace("$VERSION", version.toString()),
                                    label: that.translate("RELEASE.NEWER.OPEN")
                                },
                                listeners: {action: () => that.openFileOrDir("Drive", "/peergos/releases/v" + version.toString(), {filename: ""})}
                            }, {timeout: false, closeOnClick: false});
                        });
                } else {
                    that.$toast.info(that.translate("RELEASE.NEWER.ADMIN").replace("$VERSION", version.toString()), {timeout: false});
                }
            });
        },
        getSecretLinkProps() {
            var fragment = window.location.hash.substring(1);
	    var props = {};
	    if (fragment.length == 0) {
	        return props;
	    }
            if (window.location.pathname.startsWith("/secret/")) {
                try {
		    props = fragmentToProps(fragment);
	        } catch (e) {}
                props.secretLink = true;
                var pw = props.linkpassword;
                if (pw == null) {
                    pw = window.location.hash.substring(1);
                    if (pw.includes("?")) {
                        const queryParams = new URLSearchParams(pw.substring(pw.indexOf("?") + 1));
                        for (const [key, value] of queryParams) {
                            if (value == "true")
                                props[key] = true;
                            else if (value == "false")
                                props[key] = false;
                            else if (key == "args")
                                props[key] = JSON.parse(value);
                            else 
                                props[key] = value;
                        }
                        pw = pw.substring(0, pw.indexOf("?"));
                    }
                }
                if (props.path != null && ! props.path.startsWith("/"))
                    props.path = "/" + props.path;
                props.linkpassword = pw;
                if (props.app == null)
                    props.app = "Drive";
                else if (props.app != "Drive")
                    props.open = true;
                return props;
            }
	    try {
		props = fragmentToProps(fragment);
	    } catch (e) {
		// a legacy secret link, with the capability in the fragment
		return { secretLink: true, legacy: true };
	    }
	    if (props.secretLink)
		return { secretLink: true, legacy: true };
            return props;
        },

	onUrlChange() {
	    const props = this.getPropsFromUrl();

	    const app = props == null ? null : props.app;
	    const path = props == null ? null : props.path;
	    const args = props == null ? null : props.args;
	    const differentPath = this.canonical(path) != this.canonical(this.getPath);

	    if (differentPath && path != null) {
		console.log('onUrlChange differentPath so we do: ', path.split("/").filter(x => x.length > 0))
		this.$store.commit(
		    "SET_PATH",
		    path.split("/").filter((x) => x.length > 0)
		);
	    }

            const that = this;
            const sidebarApps = ["Drive", "NewsFeed", "Social", "Calendar", "AddressBook", "Email", "Launcher", "SharedWith", "Sync", "Mount", "Trash"]
            const inDrive = this.currentView == "Drive";
            // Opened once the drive has listed the folder, unless it has been left; before sign-in there is no drive yet.
            const whenListed = function (then) {
                const view = that.$refs.appView, asked = window.location.hash;
                if (view != null && Array.isArray(view.onUpdateCompletion))
                    view.onUpdateCompletion.push(() => { if (window.location.hash == asked) then(); });
            };
	    if (app === "Drive") {
                if (inDrive) {
                    this.$refs.appView.closeAppsFromUrl()
                } else 
		    this.$store.commit("CURRENT_VIEW", app);
	    } else if (sidebarApps.includes(app)) {
		this.$store.commit("CURRENT_VIEW", app);
	    } else {
                // Drive sub-apps
                if (inDrive) {
                    if (differentPath || that.$refs.appView.opening) {
                        whenListed(() => that.$refs.appView.openInApp(args, app));
                    } else
                        that.$refs.appView.openInApp(args, app);
                } else {
		    this.$store.commit("CURRENT_VIEW", "Drive");
                    whenListed(() => that.$refs.appView.openInApp(args, app));
                }
	    }
	},

	/* The page is loaded once and can outlive many network outages: the desktop app starts it
	   hidden in the tray, possibly before the network is up. So a failure to reach the server
	   is retried with backoff, and straight away when the browser says it is back online. */
	updateNetwork() {
	    let that = this;
	    clearTimeout(this.networkRetryTimer);
	    if (this.networkAttemptInFlight)
		return;
	    this.networkAttemptInFlight = true;
	    peergos.shared.NetworkAccess.buildJS(
		!that.isLocalhost,
		0, true
	    ).thenApply(function (network) {
		that.networkAttemptInFlight = false;
		that.networkRetryDelay = NETWORK_RETRY_MIN_MILLIS;
		that.$toast.dismiss("network");
		that.desktopServerConnectionError = "";
		that.$store.commit("SET_NETWORK_RETRYING", false);
		that.$store.commit("SET_NETWORK_LOADING", false);
		that.$store.commit("SET_NETWORK", network);
	    }).exceptionally(function (throwable) {
		    that.networkAttemptInFlight = false;
		    let message = "" + (throwable != null && throwable.getMessage != null ? throwable.getMessage() : throwable);
		    let errorMessage = that.formatNetworkError(throwable);
		    that.desktopServerConnectionError = errorMessage;
		    that.$store.commit("SET_NETWORK_LOADING", false);
		    if (! that.$store.state.networkRetrying)
			that.$toast.error(errorMessage, {timeout:false, id: "network"});
		    // an untrusted certificate stays untrusted until the user changes something
		    if (that.isCertificateError(message)) {
			that.$store.commit("SET_NETWORK_RETRYING", false);
			return;
		    }
		    that.$store.commit("SET_NETWORK_RETRYING", true);
		    let delay = that.networkRetryDelay || NETWORK_RETRY_MIN_MILLIS;
		    that.networkRetryDelay = Math.min(delay * 2, NETWORK_RETRY_MAX_MILLIS);
		    that.networkRetryTimer = setTimeout(() => that.updateNetwork(), delay);
		});
	},

	onOnline() {
	    this.noNetwork = false;
	    if (this.network == null)
		this.updateNetwork();
	    this.probeOnline();
	},

	onOffline() {
	    this.noNetwork = true;
	    this.probeOnline();
	},

	onVisibilityChange() {
	    if (document.hidden || ! this.asksServer)
		return;
	    this.probeFailed = false;
	    this.probeOnline();
	},

	probeIn(delay) {
	    clearTimeout(this.offlineProbeTimer);
	    this.offlineProbeTimer = setTimeout(() => {
		// a hidden page asks once it is shown
		if (! document.hidden && this.asksServer)
		    this.probeOnline();
	    }, delay);
	},

	// a spinner has been up for a while: whether the server is there is asked now, not when it is next due
	askWhileWaiting() {
	    if (! this.offline && ! document.hidden && this.asksServer)
		this.probeOnline();
	},

	// for a moment at least the button shows that it was pressed: a refused connection fails at once
	tryAgain() {
	    this.retrying = true;
	    setTimeout(() => { this.retrying = false; }, 1000);
	    this.probeOnline();
	},

	/* The server asked for its id, with origin=true so a local server passes the question
	   on instead of answering from what it remembers: it says whether the server can be
	   reached. Asked when the browser's own connection comes or goes, and, if asksServer, on
	   coming back to the page and every so often while it is shown, because the browser only
	   knows about that connection, not about a server that is down, or one on this machine.
	   One failure alone may be a slow moment, or a phone just woken up, unless a spinner is still
	   up once the question has gone unanswered. */
	probeOnline() {
	    if (this.offlineProbeInFlight)
		return;
	    this.offlineProbeInFlight = true;
	    const that = this;
	    // one byte of body: localPost times the answer from when the body has left
	    this.localPost("/api/v0/id?origin=true", new Int8Array(1), "arraybuffer", PROBE_TIMEOUT_MILLIS).then(function () {
		that.offlineProbeInFlight = false;
		that.probeFailed = false;
		that.probeIn(PROBE_MILLIS);
		if (! that.offline)
		    return;
		that.$store.commit("SET_OFFLINE", false);
		that.backOnline = true;
		clearTimeout(that.backOnlineTimer);
		that.backOnlineTimer = setTimeout(() => { that.backOnline = false; }, 4000);
	    }).catch(function (e) {
		that.offlineProbeInFlight = false;
		const stillWaiting = e.message == "Network timeout" && document.querySelector(".pg-spinner") != null;
		if (that.offline || that.noNetwork || that.probeFailed || stillWaiting) {
		    that.$store.commit("SET_OFFLINE", true);
		    that.probeIn(OFFLINE_PROBE_MILLIS);
		} else
		    that.probeIn(PROBE_AGAIN_MILLIS);
		that.probeFailed = true;
	    });
	},

	checkIfDomainNeedsUnblocking() {
            return; // B2 has started returning a cors error for notablock so ignore this for now
	    if (this.network == null) return;
	    var that = this;
	    this.network.otherDomain().thenApply(function (domainOpt) {
		if (domainOpt.isPresent()) {
		    var req = new XMLHttpRequest();
		    var url = domainOpt.get() + "notablock";
		    req.open("GET", url);
		    req.responseType = "arraybuffer";
		    req.onload = function () {
			console.log("S3 test returned: " + req.status);
		    };

		    req.onerror = function (e) {
			that.$toast.error(
			    "Please unblock the following domain for Peergos to function faster: " +
				domainOpt.get()
			);
		    };

		    req.send();
		}
	    });
	},
        getLinkPassword() {
            var future = peergos.shared.util.Futures.incomplete();
            this.future = future;
            this.showLinkPassword = true;
            return future;
        },

	/** What to tell someone opening a link the server refused, in words they can act on: the
	 *  server's reasons are the prefixes of peergos.shared.user.fs.SecretLink, url encoded. */
	secretLinkRefusal(throwable) {
	    let message = String(throwable && throwable.getMessage ? throwable.getMessage() : throwable);
	    try { message = decodeURIComponent(message.replace(/\+/g, " ")); } catch (e) {}
	    if (message.includes("Maximum link retrievals"))
	        return this.translate("LINK.UNAVAILABLE.USED_UP");
	    if (message.includes("Secret link expired"))
	        return this.translate("LINK.UNAVAILABLE.EXPIRED");
	    if (message.includes("No secret link"))
	        return this.translate("LINK.UNAVAILABLE.MISSING");
	    return this.translate("LINK.UNAVAILABLE.OTHER");
	},
	// still need to check this
	gotoSecretLink(props) {
	    var that = this;
            this.$store.commit("SET_IS_SECRET_LINK", true);
            if (props.legacy) {
                this.secretLinkError = this.translate("LINK.UNAVAILABLE.LEGACY");
                return;
            }
            
	    peergos.shared.user.UserContext.fromSecretLinkV2(
		 window.location.pathname + "#" + props.linkpassword,
                 callbacks.supplier(() => this.getLinkPassword()),
		 that.network,
		 that.crypto
	    )
		.thenApply(function (context) {
		    that.$store.commit("SET_CONTEXT", context);
		    that.$store.commit("SET_DOWNLOAD", props.download);
		    that.$store.commit("SET_OPEN", props.open);
                    var initPath = props.path;
                    if (props.args != null && props.args.filename != null)
                        initPath += (props.path.endsWith("/") ? "" : "/" ) + props.args.filename;
		    that.$store.commit("SET_INIT_PATH", initPath);
                    that.$store.commit("CURRENT_VIEW", "Drive");
                    window.location.hash = propsToFragment(props)
		})
		.exceptionally(function (throwable) {
		    that.secretLinkError = that.secretLinkRefusal(throwable);
                    throwable.printStackTrace();
		});
	},
    },
};
</script>

<style>
#app {
	position: relative;
	top: 0;
	min-height: 100vh;
}

/* the shared empty state, kept off the screen edges on a phone */
.secret-link-unavailable {
	width: calc(100% - 32px);
}

.icon.sprite-test {
	display: block;
	width: 200px;
	height: 48px;
	margin: var(--app-margin) auto;
}

/* the link is the logo's own size, so only the logo leads away, and it takes the logo's place */
.login-register__home {
	display: block;
	width: fit-content;
	margin: var(--app-margin) auto;
	border-radius: var(--radius-field);
}

.login-register__home .icon.sprite-test {
	margin: 0;
}

.login-register__home:focus-visible {
	outline: 2px solid var(--pg-focus);
	outline-offset: 4px;
}

.login-register__opening {
	color: var(--pg-muted);
	text-align: center;
}

/* as wide as the logo above it */
.login-register__opening .pg-bar {
	width: 180px;
	margin: 0 auto 16px;
}

/* the desktop app's server: a chip above the card, with a way into its settings */
.desktop-server-bar {
	display: flex;
	align-items: center;
	gap: 8px;
	max-width: 440px;
	margin: 0 auto 12px;
	padding: 4px 4px 4px 14px;
	background-color: var(--bg);
	border: 1px solid var(--border-color);
	border-radius: var(--radius-pill);
	font-size: var(--text-small);
}

.desktop-server-bar__url {
	flex: 1 1 auto;
	min-width: 0;
	font-family: monospace;
	overflow-wrap: anywhere;
	color: var(--color);
}

.desktop-server-bar__gear {
	display: flex;
	align-items: center;
	justify-content: center;
	flex: 0 0 auto;
	width: 32px;
	height: 32px;
	padding: 0;
	border: 0;
	border-radius: 50%;
	background-color: transparent;
	color: var(--pg-muted);
	cursor: pointer;
}

.desktop-server-bar__gear:focus-visible {
	outline: 2px solid var(--pg-focus);
	outline-offset: 2px;
}

@media (hover: hover) {
	.desktop-server-bar__gear:hover {
		background-color: var(--bg-2);
		color: var(--color);
	}
}

/* a finger needs the 44px the other controls give it */
@media (pointer: coarse) {
	.desktop-server-bar__gear {
		width: 44px;
		height: 44px;
	}
}

.desktop-server-bar__gear svg {
	width: 18px;
	height: 18px;
}

.desktop-server-dialog {
	width: 440px;
}

.desktop-server {
	display: flex;
	flex-direction: column;
	gap: 12px;
}

.desktop-server__value {
	font-family: monospace;
}

.desktop-server__error {
	margin: 0;
	font-size: var(--text-small);
	color: var(--pg-on-error);
}

.desktop-server__success {
	margin: 0;
	font-size: var(--text-small);
	font-weight: var(--bold);
	color: var(--pg-on-ok);
}

.pg-offline {
	position: sticky;
	top: 0;
	z-index: 40;
	padding: 8px 16px;
	text-align: center;
	font-size: 14px;
	line-height: 1.4;
	background: var(--bg-2);
	color: var(--color);
	border-bottom: 1px solid var(--border-color);
}
.pg-offline__retry {
	padding: 4px 8px;
	border: 0;
	background: none;
	color: var(--pg-on-ok);
	font: inherit;
	text-decoration: underline;
	cursor: pointer;
}
.pg-offline__retry:disabled {
	opacity: 0.5;
	cursor: default;
}
.pg-offline--back {
	background: var(--pg-tint-ok);
	color: var(--pg-on-ok);
	border-bottom-color: var(--pg-on-ok);
}

section.login-register {
	min-height: calc(100vh - var(--pg-banner-height, 0px));
	padding: var(--app-margin) 16px;
	box-sizing: border-box;
	background-color: var(--bg-2);
}

section.login-register .demo-warning {
	margin: 20px 24px 0;
}

@media (max-width: 480px) {
	section.login-register .demo-warning {
		margin: 16px 16px 0;
	}
}

section.login-register .demo-warning a {
	color: inherit;
	text-decoration: underline;
}

section.content {
	position: relative;
	right: 0;
	top: 0;
	padding-left: 72px;
	/* width: calc(100% - 96px); */
	min-height: calc(100vh - var(--pg-banner-height, 0px));
}

section.content.sidebar-margin {
	padding-left: 240px;
	/* width: calc(100% - 240px); */
}

@media screen and (max-width: 1024px) {
	/* the menu is a panel over the view here, so the view keeps its full width:
	   without the second selector .sidebar-margin's 240px wins and the header
	   behind the panel wraps */
	section.content,
	section.content.sidebar-margin {
		padding-left: 0;
	}

}
</style>
