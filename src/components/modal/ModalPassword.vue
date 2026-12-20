<template>
	<AppModal :title="translate('PASSWORD.CHANGE')">
		<template #body>
			<Spinner v-if="showSpinner"></Spinner>
			<MultiFactorAuth
				v-if="showMultiFactorAuth"
				v-on:hide-confirm="showMultiFactorAuth = false"
				:mfaMethods="mfaMethods"
				:challenge="challenge"
				:consumer_cancel_func="consumer_cancel_func"
				:consumer_func="consumer_func">
			</MultiFactorAuth>
			<FormPassword v-model="existing" :placeholder="translate('PASSWORD.EXISTING')"/>
			<button type="button" class="pg-btn pg-btn--primary generate-password" @click="generatePassword()">{{ translate("PASSWORD.GENERATE") }}</button>
			<FormPassword v-model="password" :placeholder="translate('PASSWORD.NEW')" :passwordIsVisible="showPasswords" autocomplete="new-password" firstOfTwo />
			<FormPassword v-model="password2" :placeholder="translate('PASSWORD.REENTER')" :passwordIsVisible="showPasswords" autocomplete="new-password"/>
		</template>
		<template #footer>
			<button type="button" class="pg-btn pg-btn--primary" @click="updatePassword()">{{ translate("PASSWORD.CHANGE") }}</button>
		</template>
	</AppModal>
</template>

<script>
const AppModal = require("AppModal.vue");
const UriDecoder = require('../../mixins/uridecoder/index.js');
const Bip39 = require('../../mixins/password/bip-0039-english.json');
const FormPassword = require("../form/FormPassword.vue");
const MultiFactorAuth = require("../auth/MultiFactorAuth.vue");
const Spinner = require("../spinner/Spinner.vue");
const i18n = require("../../i18n/index.js");

module.exports = {
    components: {
        AppModal,
	    FormPassword,
	    MultiFactorAuth,
        Spinner,
    },
    
    data() {
        return {
            showSpinner: false,
            existing: "",
            password: "",
            password2: "",
            showPasswords: false,
            showMultiFactorAuth: false,
        };
    },
    
    computed: {
	...Vuex.mapState([
	    'context'
	]),
    },
    mixins:[UriDecoder, i18n],
    methods: {
	generatePassword() {
	    let bytes = nacl.randomBytes(16);
	    let wordIndices = [];
	    for (var i=0; i < 7; i++)
		wordIndices[i] = bytes[2*i]*8 + (bytes[2*i + 1] & 7);
	    let password = wordIndices.map(j => Bip39[j]).join("-");
	    this.password = password;
            this.showPasswords = true;
        },
        
	updatePassword() {
        if(this.existing.length == 0 || this.password.length == 0 || this.password2.length == 0) {
            this.$toast.error(this.translate("PASSWORD.FIELDS"),{timeout:false})
        } else {
            if (this.password == this.password2) {
                let that = this;
                this.showSpinner = true;
                let handleMfa = function(mfaReq) {
                        let future = peergos.shared.util.Futures.incomplete();
                        let mfaMethods = mfaReq.methods.toArray([]);
                        that.challenge = mfaReq.challenge;
                        that.mfaMethods = mfaMethods;
                        that.consumer_func = (credentialId, resp) => {
                            that.showMultiFactorAuth = false;
                            that.showSpinner = true;
                            future.complete(resp);
                        };
                        that.consumer_cancel_func = (credentialId) => {
                            that.showMultiFactorAuth = false;
                            that.showSpinner = true;
                            let resp = peergos.client.JsUtil.generateAuthResponse(credentialId, '');
                            future.complete(resp);
                        }
                        that.showSpinner = false;
                        that.showMultiFactorAuth = true;
                        return future;
                };
                this.context.changePassword(this.existing, this.password, mfaReq => handleMfa(mfaReq)).thenApply(function(newContext){
                    that.$store.commit("SET_CONTEXT", newContext);
                    // a kept sign-in takes the new password's keys, or it can't open again
                    getRootKeyEntryFromCacheProm().thenApply(kept => {
                        if (kept != null && kept.username == newContext.username)
                            setRootKeyIntoCacheProm(newContext.username, newContext.rootKey.toByteArray(), newContext.network);
                    });
                    that.$store.commit("SET_MODAL", false);
                    that.$toast.info(that.translate("PASSWORD.CHANGED"))
                    that.showSpinner = false;
                }).exceptionally(function(throwable) {
                    if (throwable.getMessage().startsWith('Invalid+TOTP+code')) {
                        that.$toast.error(that.translate("PASSWORD.MFA"), {timeout:false})
                    } else {
                        that.$toast.error(that.uriDecode(throwable.getMessage()), {timeout:false})
                    }
                    that.showSpinner = false;
                    console.log(throwable.getMessage())
                });
            } else {
                this.$toast.error(this.translate("PASSWORD.MATCH"),{timeout:false})
            }
        }
    },
    },
};
</script>
