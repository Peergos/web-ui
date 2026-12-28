<template>
	<SecureAccount v-if="securing != null" :context="securing.context" :password="securing.password" v-on:secured="secured"/>
	<RecoverAccount v-else-if="recovery" v-on:recovered="recovered"/>
	<div class="app-login pg-auth" v-else-if="stage === 'form'">
		<FormUsername v-model="username" :placeholder="translate('LOGIN.USERNAME')" autocomplete="username" @keyup.enter="login()"/>
		<MultiFactorAuth
			v-if="showMultiFactorAuth"
			v-on:hide-confirm="showMultiFactorAuth = false"
			:mfaMethods="mfaMethods"
			:challenge="challenge"
			:consumer_cancel_func="consumer_cancel_func"
			:consumer_func="consumer_func">
		</MultiFactorAuth>
		<FormPassword v-model="password" :placeholder="translate('LOGIN.PASSWORD')" @keyup.enter="login()"/>

		<label class="pg-check">
			<input type="checkbox" name="stayLoggedIn" v-model="stayLoggedIn"/>
			<span>{{ translate('LOGIN.STAY') }}</span>
		</label>

		<p class="pg-auth__hint" v-if="network == null && !networkLoading && isLocalhost">
			{{ translate(networkRetrying ? 'LOGIN.SERVER.RETRYING' : 'LOGIN.SERVER.CONFIGURE_FIRST') }}
		</p>
		<button type="button" class="pg-btn pg-btn--primary" :disabled="isLoggingIn || network == null" @click="login()">
			{{ translate(isLoggingIn ? 'LOGIN.SIGNING_IN' : 'LOGIN.BUTTON') }}
		</button>
		<a class="pg-btn pg-btn--quiet" href="/recovery" v-if="recoveryOpen">{{ translate('RECOVER.LINK') }}</a>
	</div>
</template>

<script>
const FormPassword = require("./form/FormPassword.vue");
const FormUsername = require("./form/FormUsername.vue");
const MultiFactorAuth = require("./auth/MultiFactorAuth.vue");
const RecoverAccount = require("./auth/RecoverAccount.vue");
const SecureAccount = require("./auth/SecureAccount.vue");
const routerMixins = require("../mixins/router/index.js");
const UriDecoder = require('../mixins/uridecoder/index.js');
const offlineMixin = require("../mixins/offline/index.js");
const loopback = require("../mixins/loopback/index.js");
const loginReads = require("../mixins/login-reads/index.js");
const i18n = require("../i18n/index.js");

module.exports = {
	components: {
		FormPassword,
		FormUsername,
		MultiFactorAuth,
		RecoverAccount,
		SecureAccount,
	},
	emits: ['initApp', 'stage'],
	props: {
		recovery: Boolean,
	},
	data() {
		return {
			username: '',
            password: '',
            stayLoggedIn: false,
            isLoggingIn: false,
            // whether a kept sign-in opens by itself, null until that is known
            autoLoggingIn: null,
            showMultiFactorAuth: false,
            recoveryOpen: false,
            securing: null,
		};
	},
	computed: {
		...Vuex.mapState([
			'crypto',
			'network',
			'networkLoading',
			'networkRetrying',
			'context'
		]),
		...Vuex.mapGetters([
			'isSecretLink',
		]),
		isLocalhost() {
			return loopback.isLoopbackHost(window.location.hostname);
		},
		// 'form', which is also where it says that the server can't be reached, or 'opening' while a kept
		// sign-in opens by itself; null until that is known
		stage() {
			if (this.autoLoggingIn === false || (this.network == null && !this.networkLoading))
				return 'form';
			return this.autoLoggingIn ? 'opening' : null;
		},
	},
	watch: {
		stage(stage) {
			this.$emit('stage', stage);
		},
		network: {
			immediate: true,
			handler(newNetwork, old) {
				if (newNetwork == null)
					return;
				if (old !== undefined)
					setTimeout(() => this.autoLogin(), 0);
				peergos.shared.user.UserContext.isRecoveryOpen(newNetwork).thenApply(open => this.recoveryOpen = open);
			},
		},
	},
	mixins:[routerMixins, UriDecoder, i18n, offlineMixin],

	mounted() {
                setTimeout(() => this.autoLogin(), 0);
		// a browser that doesn't say what it keeps still gets the form
		setTimeout(() => this.setKept(false), 1000);
	},
	// another tab is opened, as by a link to sign up, and its form shows whatever this one was to do
	beforeUnmount() {
		this.$emit('stage', 'form');
	},
	methods: {
		...Vuex.mapActions([
			'updateSocial'
		]),
		autoLogin() {
		    // bypass login on DEV
			if (this.recovery) {
				this.autoLoggingIn = false;
				return;
			}
			if (this.network == null) {
				// looked for before there is a network, so that the form isn't shown and then taken away
				getRootKeyEntryFromCacheProm().thenApply(kept => this.setKept(kept != null)).exceptionally(t => this.setKept(false));
				return;
			}
			let devLogin = false;
		    if (loopback.isLoopbackHost(window.location.hostname)) {
				var query = new URLSearchParams(window.location.search)
				let queryUsername = query.get("username")
				if (queryUsername != null) {
				    this.username = queryUsername
				    this.password = query.get("password")
				    devLogin = true;
				    this.autoLoggingIn = false;
				    this.login()
				}
		    }
		    if (!devLogin) {
                const creationStart = Date.now();
                const that = this;
                // what was kept can't be read: the form, rather than a blank page for good
                const unread = function (throwable) {
                    console.log(throwable);
                    that.isLoggingIn = false;
                    that.autoLoggingIn = false;
                };
                getRootKeyEntryFromCacheProm().thenCompose(rootKeyPair => that.forgetIfPasswordChanged(rootKeyPair)).thenApply(function (rootKeyPair) {
                    if (rootKeyPair != null) {
                        that.autoLoggingIn = true;
                        let loginRoot = peergos.shared.crypto.symmetric.SymmetricKey.fromByteArray(rootKeyPair.rootKey);
                        directGetEntryDataFromCacheProm(rootKeyPair.username).thenApply(function (entryPoints) {
                            if (entryPoints == null) {
                                // forgotten, so this isn't said again at every start
                                clearRootKeyCacheFully(() => {});
                                that.$toast.error("Couldn't stay logged in - please sign in again", {timeout:false, id: 'login'});
                                that.autoLoggingIn = false;
                            } else {
                                that.isLoggingIn = true;
                                let entryData = peergos.shared.user.UserStaticData.fromByteArray(entryPoints);
                                loginReads.start();
                                peergos.shared.user.UserContext.restoreContext(rootKeyPair.username, loginRoot, entryData,
                                    that.network, that.crypto, { accept: (x) => (that.$toast.info(x,{ id: 'login' })) }
                                ).thenApply(function (context) {
                                      // kept without its salt (from before salts were kept, or when it couldn't be read), it takes it now
                                      if (rootKeyPair.salt == null)
                                          setRootKeyIntoCacheProm(context.loginName, rootKeyPair.rootKey, context.network);
                                      that.postLogin(creationStart, context, true);
                                })
                                .exceptionally(function (throwable) {
                                    loginReads.cancel();
                                    that.isLoggingIn = false;
                                    that.autoLoggingIn = false;
                                    // signed in by hand next, it is kept again, as it was chosen to be
                                    that.stayLoggedIn = true;
                                    that.noteOffline(throwable);
                                    let message = that.uriDecode(throwable.getMessage());
                                    // the saved keys are no longer the account's, e.g. once another device has
                                    // given it a new identity, and can't work again
                                    if (message.includes('Invalid signature')) {
                                        clearRootKeyCacheFully(() => {});
                                        message = "Couldn't stay logged in - please sign in again";
                                    }
                                    that.$toast.error(message, {timeout:false, id: 'login'})
                                });
                            }
                        }).exceptionally(unread);
                    } else {
                        that.autoLoggingIn = false;
                    }
                }).exceptionally(unread);
            }
		},
		setKept(kept) {
			if (this.autoLoggingIn == null)
				this.autoLoggingIn = kept;
		},
		// A password change gives the account a new salt. A sign-in kept from before then still holds the
		// account's keys and would go on working, so it is forgotten.
		forgetIfPasswordChanged(rootKeyPair) {
		    if (rootKeyPair == null || rootKeyPair.salt == null)
		        return peergos.shared.util.Futures.of(rootKeyPair);
		    const that = this;
		    this.autoLoggingIn = true;
		    // with no answer, or a cached one on a slow link, it opens as before, and a later start ends it
		    return peergos.shared.user.UserContext.getLoginSalt(rootKeyPair.username, this.network)
		        .exceptionally(t => rootKeyPair.salt)
		        .thenApply(function (salt) {
		            if (salt == rootKeyPair.salt)
		                return rootKeyPair;
		            clearRootKeyCacheFully(() => {});
		            that.$toast.error("Your password was changed - please sign in again", {timeout:false, id: 'login'});
		            return null;
		        });
		},
		login() {
		    if (this.isLoggingIn) {
		        return;
		    }
		    if (this.network == null) {
		        this.$toast.error(this.translate("LOGIN.SERVER.NETWORK"), {timeout:false, id: 'login'});
		        return;
		    }
			const creationStart = Date.now();
			const that = this;
            this.isLoggingIn = true;
            // Said at once: deriving the keys from the password is the first thing signing in
            // does, and it is seconds of nothing on a phone before the first word from the
            // library. The frame is given time to show it before that work starts.
            this.$toast.info(this.translate('LOGIN.SIGNING_IN'), {id: 'login', timeout: false});
            setTimeout(() => this.signIn(creationStart), 50);
		},
		signIn(creationStart) {
			const that = this;
            let mfaCancelled = false;

            let handleMfa = function(mfaReq) {
                    let future = peergos.shared.util.Futures.incomplete();
                    let mfaMethods = mfaReq.methods.toArray([]);
                    that.challenge = mfaReq.challenge;
                    that.mfaMethods = mfaMethods;
                    that.consumer_func = (credentialId, resp) => {
                        that.showMultiFactorAuth = false;
                        future.complete(resp);
                    };
                    that.consumer_cancel_func = (credentialId) => {
                        that.showMultiFactorAuth = false;
                        mfaCancelled = true;
                        let resp = peergos.client.JsUtil.generateAuthResponse(credentialId, '');
                        future.complete(resp);
                    }
                    that.showMultiFactorAuth = true;
                    return future;
            };
			loginReads.start();
			peergos.shared.user.UserContext.signIn(
				that.username,
				that.password,
			        mfaReq => handleMfa(mfaReq),
                                that.stayLoggedIn,
                                false,
				that.network,
				that.crypto,
				// { accept: (x) => (that.spinnerMessage = x) }
				 { accept: (x) => (that.$toast.info(x,{ id: 'login', timeout:false })) }
				)
				.thenApply(function (context) {
                    // one kept from an earlier sign-in, maybe someone else's, would sign in at the next start
                    if (! that.stayLoggedIn)
                        clearRootKeyCacheFully(() => {});
                    if (context.securingStage() > 0) {
                        loginReads.cancel();
                        that.isLoggingIn = false;
                        that.$toast.dismiss('login');
                        that.securing = {context: context, password: that.password, start: creationStart};
                        return;
                    }
                    that.postLogin(creationStart, context);
				})
				.exceptionally(function (throwable) {
                    loginReads.cancel();
                    that.isLoggingIn = false;
                    that.noteOffline(throwable);
                    if (mfaCancelled) {
                        that.$toast.dismiss('login');
                    } else if (throwable.getMessage().startsWith('Invalid+TOTP+code')) {
                        // often mistyped, or changed while it was typed: asked for again, not the password too
                        that.$toast.error('Invalid Multi Factor Authenticator code', {id: 'mfa'})
                        that.isLoggingIn = true;
                        that.signIn(creationStart);
                    } else {
					    that.$toast.error(that.uriDecode(throwable.getMessage()), {timeout:false, id: 'login'})
					}
				});
		},
		recovered(creationStart, context, password) {
			window.history.replaceState(null, "", "/");
			if (context.securingStage() > 0) {
				this.securing = {context: context, password: password, start: creationStart};
				return;
			}
			this.postLogin(creationStart, context);
		},
		secured(context) {
			const start = this.securing.start;
			this.securing = null;
			this.postLogin(start, context);
		},
		postLogin(creationStart, context, restored) {
			const that = this;
			this.isLoggingIn = false;
            that.$toast.dismiss('login');
            if (context.identityUpgradeProblem().length > 0)
                that.$toast.info(that.translate('LOGIN.UPGRADE.SERVER'), {timeout: false});

            that.$store.commit('SET_CONTEXT', context);

            that.$store.commit('CURRENT_VIEW', that.appFromUrl());

            that.$store.commit('USER_LOGIN', true);

            const props = this.getPropsFromUrl();
            if (props != null && props.path!= null)
               that.$store.commit('SET_PATH', props.path.split("/").filter(n => n.length > 0));
            if (props != null && props.download != null)
               that.$store.commit('SET_DOWNLOAD', props.download);
            if (props != null && props.open != null)
               that.$store.commit('SET_OPEN', props.open);

            that.$emit("initApp")

            // that.$store.commit('CURRENT_MODAL', 'ModalTour');

            console.log("Signing in/up took " + (Date.now()-creationStart)+" mS from function call");
            // a restored sign-in is kept already
            if (that.stayLoggedIn && ! restored) {
                let rootKey = context.rootKey.toByteArray();
                // the offline login data is cached under the name signed in with, which may be username@peerid
                setRootKeyIntoCacheProm(context.loginName, rootKey, context.network).thenApply(function (isSupported) {
                    if (isSupported) {
                        console.log("Offline support enabled");
                    } else {
                        console.log("Offline support not available");
                    }
                });
            }
            context.ensureCurrentHost();
            // the drive finishes it once it has listed its first folder
            const view = that.appFromUrl();
            if (view !== 'Drive')
                loginReads.finish(context);
            // The drive and Social read the friends as they open. Any other view opened first counts on them too,
            // but its own start goes first.
            if (view !== 'Drive' && view !== 'Social')
                setTimeout(() => {
                    if (that.$store.state.socialData.followingRoots == null)
                        that.updateSocial();
                }, 5000);
		},
		appFromUrl(){
			const props = this.getPropsFromUrl();
			const app = props == null || props.app == null ? null : props.app;
			console.log('login app:', app)
			const driveApps = [null, 'Gallery', 'pdf', 'editor', 'hex', 'markdown', 'markup', 'timeline', 'htmlviewer']

			return driveApps.includes(app)
				? 'Drive'
				: app
		}
	}

};
</script>
<style>
.login-register input[name="username"] {
	text-transform: lowercase;
}
</style>
