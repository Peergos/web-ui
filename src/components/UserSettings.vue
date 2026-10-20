<template>
	<nav class="user-settings">
    	<Spinner v-if="showSettingsSpinner"></Spinner>
        <AppPrompt
            v-if="showPrompt"
            @hide-prompt="closePrompt()"
            :message='prompt_message'
            :placeholder="prompt_placeholder"
            :max_input_size="prompt_max_input_size"
            :value="prompt_value"
            :consumer_func="prompt_consumer_func"
            :action="prompt_action"
        />
		<AppDropdown
			v-if="isLoggedIn"
		>
			<template #trigger>
				<div class="drive-user">
					<span class="mobile-hidden">{{ context.username }}</span>
					<img
						class="cover"
						v-if="profileImage"
						:src="profileImage"
						alt="profile"
					/>
					<AppIcon class="cover" v-else icon="user--48" />
				</div>
			</template>
			<ul class="" aria-labelledby="logoutButton">
				<li
					v-if="isAdmin"
					v-on:keyup.enter="showAdminPanel()"
					@click="showAdminPanel()"
				>
					{{ translate("SETTINGS.ADMIN") }}
				</li>
				<li
                                        v-on:keyup.enter="showRequestStorage()"
					@click="showRequestStorage()"
				>
					{{ translate("SETTINGS.ACCOUNT") }}
				</li>
				<li class="divider"></li>
				<li v-on:keyup.enter="showProfile()" @click="showProfile()">
					{{ translate("SETTINGS.PROFILE") }}
				</li>
				<li v-on:keyup.enter="showFeedback()" @click="showFeedback()">
					{{ translate("SETTINGS.FEEDBACK") }}
				</li>
				<li v-on:keyup.enter="showTour()" @click="showTour()">
					{{ translate("SETTINGS.TOUR") }}
				</li>
				<li v-on:keyup.enter="launchHelp()" @click="launchHelp()">
					{{ translate("SETTINGS.HELP") }}
				</li>
				<li
					v-on:keyup.enter="showAuthenticationScreen()"
					@click="showAuthenticationScreen()"
				>
					{{ translate("SETTINGS.AUTH") }}
				</li>
				<li
					v-on:keyup.enter="showChangePassword()"
					@click="showChangePassword()"
				>
					{{ translate("SETTINGS.PASS") }}
				</li>
				<li
					v-on:keyup.enter="showRecovery()"
					@click="showRecovery()"
				>
					{{ translate("SETTINGS.RECOVERY") }}
				</li>
                <li
                    v-on:keyup.enter="cleanupFailedUploads()"
                    @click="cleanupFailedUploads()"
                >
                    {{ translate("SETTINGS.CLEANUP") }}
                </li>
                <li
                    v-on:keyup.enter="setLanguage()"
                    @click="setLanguage()"
                >
                    {{ translate("SETTINGS.LANGUAGE") }}
                </li>
                <li
                    v-if="isLocalhost"
                    v-on:keyup.enter="modifyServerUrl()"
                    @click="modifyServerUrl()"
                >
                    {{ translate("SETTINGS.SERVER") }}
                </li>
                <li
                    v-on:keyup.enter="modifyCacheSize()"
                    @click="modifyCacheSize()"
                >
                    {{ translate("SETTINGS.CACHE") }}
                </li>
				<li v-on:keyup.enter="showVersion()" @click="showVersion()">
					{{ translate("SETTINGS.VERSION") }}
				</li>
				<li
					v-on:keyup.enter="showMigrate()"
					@click="showMigrate()"
				>
					{{ translate("SETTINGS.MIGRATE") }}
				</li>
				<li
					v-on:keyup.enter="showViewAccount()"
					@click="showViewAccount()"
				>
					{{ translate("SETTINGS.DELETE") }}
				</li>
				<li
					v-if="isAndroid"
					v-on:keyup.enter="downloadLogs()"
					@click="downloadLogs()"
				>
					{{ translate("SETTINGS.LOGS") }}
				</li>
				<li class="divider"></li>
				<li v-on:keyup.enter="logout()" @click="logout()">{{ translate("SETTINGS.LOGOUT") }}</li>
			</ul>
		</AppDropdown>

                <Admin
                    v-if="showAdmin"
                    v-on:hide-admin="showAdmin=false"
                    v-on:recalc-admin="recalculateAdminData()"
                    :data="admindata"
                    :context="context">
                </Admin>
		<!-- mobile menu trigger -->
		<AppButton
			v-if="isLoggedIn"
			class="mobile-menu--trigger desktop-hidden"
			size="small"
			round
			icon="dot-menu"
			@click="toggleSidebar()"
			aria-label="Open menu"
		/>
	</nav>
</template>

<script>
const Admin = require("./admin/Admin.vue")
const localServer = require("../mixins/localserver/index.js");
const AppButton = require("AppButton.vue");
const AppDropdown = require("./AppDropdown.vue");
const AppIcon = require("AppIcon.vue");
const AppPrompt = require("./prompt/AppPrompt.vue");
const Spinner = require("./spinner/Spinner.vue");
const loopback = require("../mixins/loopback/index.js");
const i18n = require("../i18n/index.js");

module.exports = {
    mixins: [localServer, i18n],
    components: {
        Admin,
        AppButton,
	    AppDropdown,
        AppPrompt,
        Spinner,
	    AppIcon,
    },
	data() {
		return {
		    profileImage: "",
                    showAdmin: false,
                    admindata: {pending: null, error: null},
                    showSettingsSpinner: false,
                    chatResponseHeader: null,
                    showPrompt: false,
                    prompt_message: '',
                    prompt_placeholder: '',
                    prompt_max_input_size: null,
                    prompt_value: '',
                    prompt_consumer_func: () => {},
                    prompt_action: 'Set'
		};
	},
	computed: {
		...Vuex.mapState(['isLoggedIn', 'isAdmin', 'context']),
		...Vuex.mapGetters(['isPaid']),
        isLocalhost() {
            return loopback.isLoopbackHost(window.location.hostname);
        },
        isAndroid() {
            return typeof window.Android !== "undefined"
                && typeof window.Android.downloadLogs === "function";
        }
	},
    created() {
        this.prompt_action = this.translate("PROMPT.SET");
        this.displayProfile();
    },
	methods: {
        setLanguage() {
            this.$store.commit("CURRENT_MODAL", "ModalLanguage");
        },
        modifyServerUrl() {
            if (! this.isLocalhost) {
                return;
            }
            let that = this;
            this.showSettingsSpinner = true;
            this.localPost("/peergos/v0/config/server-url/get").then(function(result) {
                that.showSettingsSpinner = false;
                let activeServerUrl = result.configured && result.configured.length > 0 ? result.configured : result.current;
                that.prompt_message = that.translate("SETTINGS.SERVER.PROMPT");
                that.prompt_value = activeServerUrl;
                that.prompt_placeholder = that.translate("SETTINGS.SERVER.PLACEHOLDER");
                that.prompt_consumer_func = function(prompt_result) {
                    that.showPrompt = false;
                    if (prompt_result == null) {
                        return;
                    }
                    let newServerUrl = prompt_result.trim();
                    if (newServerUrl == activeServerUrl) {
                        return;
                    }
                    that.showSettingsSpinner = true;
                    that.localPost("/peergos/v0/config/server-url/set?url=" + encodeURIComponent(newServerUrl)).then(function() {
                        that.showSettingsSpinner = false;
                        that.$toast(that.translate("SETTINGS.SERVER.UPDATED"));
                    }).catch(function(err) {
                        that.showSettingsSpinner = false;
                        let error = err.message != null ? err.message : err;
                        that.$toast.error(that.translate("SETTINGS.SERVER.ERROR") + " " + error, {timeout:false});
                    });
                };
                that.showPrompt = true;
            }).catch(function(err) {
                that.showSettingsSpinner = false;
                let error = err.message != null ? err.message : err;
                that.$toast.error(that.translate("SETTINGS.SERVER.ERROR") + " " + error, {timeout:false});
            });
        },
        cleanupFailedUploads() {
            this.showSettingsSpinner = true;
            let that = this;
            this.context.cleanPartialUploads().thenApply(snapshot => {
                that.showSettingsSpinner = false;
                that.context.getSpaceUsage(false).thenApply(u => {
                    that.$store.commit('SET_USAGE', u);
                });
            }).exceptionally(function(throwable) {
                let errMsg = throwable.getMessage();
                console.log(errMsg);
                that.$toast.error('Upload cleanup failed. Please try again. Error: ' + errMsg, {timeout:false});
                that.showSettingsSpinner = false;
            });
        },
        modifyCacheSize: function() {
            let that = this;
            if (!this.isLocalhost && !isCachingAvailable()) {
                that.$toast('Cache not available');
                return;
            }
            getBrowserStorageQuota().then(maxStorage => {
                let maxStorageMiB = Math.floor(maxStorage /1024 /1024);
                this.prompt_message = this.translate("SETTINGS.CACHE") + ' (MiB)';
                let roundedCurrentCacheSize = Math.floor(this.isLocalhost ? maxStorageMiB : getCurrentDesiredCacheSize());
                this.prompt_value = '' + roundedCurrentCacheSize;
                this.prompt_placeholder = " ";
                this.prompt_consumer_func = function (prompt_result) {
                    that.showPrompt = false;
                    if (prompt_result == null) {
                        return;
                    }
                    let newCacheSizeMiB = prompt_result.trim();
                    if (!that.validateCacheSize(newCacheSizeMiB)) {
                        that.$toast.error(that.translate("SETTINGS.CACHE.INVALID"), {timeout:false});
                        return;
                    }
                    let validNewCacheSize = Number(newCacheSizeMiB);
                    if (validNewCacheSize > maxStorageMiB && ! that.isLocalhost) {
                        that.$toast.error(that.translate("SETTINGS.CACHE.LARGE")
                                          .replace("$SIZE", maxStorageMiB), {timeout:false});
                    } else {
                        if (roundedCurrentCacheSize != validNewCacheSize) {
                            that.showSettingsSpinner = true;
                            modifyCacheSize(validNewCacheSize).thenApply(() => {
                                that.showSettingsSpinner = false;
                                that.$toast(that.translate("SETTINGS.CACHE.UPDATED"));
                            }).exceptionally(function(throwable) {
                                that.showSettingsSpinner = false;
                                that.$toast.error(that.translate("SETTINGS.CACHE.ERROR") + " " + throwable.getMessage(), {timeout:false});
                            });
                        }
                    }
                };
                this.showPrompt = true;
            }).catch(function(err) {
                let error = err.message != null ? err.message : err;
                that.$toast.error(that.translate("SETTINGS.CACHE.ERROR") + " " + error, {timeout:false});
            });
        },
        validateCacheSize: function(num) {
            if (num == null || num == '') {
                return false;
            }
            let numInt = parseInt(num, 10);
            if (isNaN(numInt)) {
                return false;
            }
            if (numInt < 0) {
                return false;
            }
            return true;
        },
        closePrompt() {
            this.showPrompt = false;
        },
		displayProfile() {
		    if (this.context.username == null) {
		        return;
		    }
			let that = this;
			peergos.shared.user.ProfilePaths.getProfile(
				this.context.username,
				this.context
			).thenApply((profile) => {
				if (profile.profilePhoto.isPresent()) {
					let str = "";
					let data = profile.profilePhoto.get();
					for (let i = 0; i < data.length; i++) {
						str = str + String.fromCharCode(data[i] & 0xff);
					}
					if (data.byteLength > 0) {
						that.profileImage =
							"data:image/png;base64," + window.btoa(str);
					}
				}
			});
		},
		// the panel opens at once: it also holds the invites, and a request list that fails to
		// arrive is something to say inside it rather than a menu item that does nothing
		showAdminPanel() {
		    if (this.context == null) return;
		    this.admindata = {pending: null, error: null};
		    this.showAdmin = true;
		    this.recalculateAdminData();
		},
		recalculateAdminData() {
		    const that = this;
            this.context.getAndDecodePendingSpaceRequests().thenApply(reqs => {
                that.admindata.pending = reqs.toArray([]);
                that.admindata.error = null;
            }).exceptionally(t => {
                that.admindata.error = String(t && t.getMessage ? t.getMessage() : t);
                return null;
            });
		},
	    showRequestStorage() {
                if(this.isPaid){
		    this.$store.commit('CURRENT_MODAL', 'ModalPro');
		}else{
		    this.$store.commit('CURRENT_MODAL', 'ModalSpace');
		}
	    },
		showProfile() {
			this.$store.commit("CURRENT_MODAL", "ModalProfile");
		},
		showVersion() {
			this.$store.commit("CURRENT_MODAL", "ModalVersion");
		},
		launchHelp() {
			this.$store.commit("CURRENT_MODAL", "ModalHelp");
		},
		showTour() {
			this.$store.commit("CURRENT_MODAL", "ModalTour");
		},
		showFeedback() {
			this.$store.commit("CURRENT_MODAL", "ModalFeedback");
		},
        showAuthenticationScreen() {
            this.$store.commit("CURRENT_MODAL", "ModalAuthSettings");
        },
		showChangePassword() {
			this.$store.commit("CURRENT_MODAL", "ModalPassword");
		},
		showRecovery() {
			this.$store.commit("CURRENT_MODAL", "ModalRecovery");
		},
		showMigrate() {
			this.$store.commit("CURRENT_MODAL", "ModalMigrate");
		},
		showViewAccount() {
			this.$store.commit("CURRENT_MODAL", "ModalAccount");
		},
		downloadLogs() {
		    if (typeof window.Android === "undefined"
		            || typeof window.Android.downloadLogs !== "function") {
		        return;
		    }
		    try {
		        window.Android.downloadLogs();
		    } catch (e) {
		        this.$toast.error("Unable to download logs: " + (e && e.message ? e.message : e), {timeout:false});
		    }
		},
		logout() {
		    let that = this;
		    clearRootKeyCacheFully(cleared =>  {
                if (cleared === false) {
                    // the key is still kept, so the page would sign in with it again. A reload opens the store afresh
                    that.$toast.error("Couldn't sign out. Please reload the page and try again.", {timeout:false, id: 'logout'});
                    return;
                }
                that.$store.commit("SET_CONTEXT", null);
                window.location.fragment = "";
                window.location.reload();
            });
		},
		toggleSidebar() {
			this.$store.commit("TOGGLE_SIDEBAR");
		},
	},
};
</script>

<style>
.user-settings {
	margin-left:auto;
	display: flex;
	align-items: center;
	padding: 0 32px;
}
.user-settings button{
	margin-left: 16px;
}
.drive-user {
	display: flex;
	align-items: center;
}
.user-settings .dropdown__content {
	right: 0;
	left: auto;
}
.drive-user .cover {
	display: inline-block;
	height: 42px;
	width: 42px;
	margin-left: 8px;
	background-color: var(--bg-2);
	border-radius: 50%;
	object-fit: cover;
	color: var(--color);
}
</style>
