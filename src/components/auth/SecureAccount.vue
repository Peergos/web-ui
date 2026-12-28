<template>
	<div class="app-login pg-auth secure-account">
		<h2>{{ translate("SECURE.TITLE") }}</h2>
		<Spinner v-if="working"></Spinner>
		<template v-if="contacts != null && ! working">
			<p>{{ translate("SECURE.CONTACTS") }}</p>
			<p v-if="contacts.length == 0">{{ translate("SECURE.NO.CONTACTS") }}</p>
			<label class="pg-check" v-for="name in contacts" :key="name">
				<input type="checkbox" :value="name" v-model="kept"/>
				<span>{{ name }}</span>
			</label>
			<p>{{ translate("SECURE.LINKS") }}</p>
			<button type="button" class="pg-btn pg-btn--primary" @click="finish()">{{ translate("SECURE.FINISH") }}</button>
		</template>
		<button type="button" class="pg-btn pg-btn--primary" v-if="failed && ! working" @click="start()">{{ translate("SECURE.RETRY") }}</button>
	</div>
</template>
<script>
const Spinner = require("../spinner/Spinner.vue");
const UriDecoder = require('../../mixins/uridecoder/index.js');
const i18n = require("../../i18n/index.js");

// The rest of a recovery after a stolen password, from a recovery or from a sign in after one that stopped.
module.exports = {
    components: {
        Spinner,
    },
    props: {
        context: Object,
        password: String,
    },
    data: function() {
        return {
            current: null,
            contacts: null,
            kept: [],
            working: false,
            failed: false,
        }
    },
    mixins:[i18n, UriDecoder],
    mounted: function() {
        this.start();
    },
    methods: {
        progress: function() {
            let that = this;
            return { accept: (x) => (that.$toast.info(x, { id: 'secure', timeout:false })) };
        },
        error: function(throwable) {
            this.working = false;
            this.failed = true;
            this.$toast.error(this.translate("SECURE.ERROR") + ": " + this.uriDecode(throwable.getMessage()), {timeout:false, id: 'secure'});
        },
        start: function() {
            let that = this;
            this.working = true;
            this.failed = false;
            (this.current || this.context).continueSecuringAccount(this.password, this.progress()).thenCompose(function(ctx) {
                that.current = ctx;
                return ctx.recoveryContacts();
            }).thenApply(function(names) {
                that.contacts = names.toArray([]);
                that.kept = that.contacts.slice();
                that.working = false;
                that.$toast.dismiss('secure');
            }).exceptionally(t => that.error(t));
        },
        finish: function() {
            let that = this;
            this.working = true;
            let remove = this.contacts.filter(n => ! that.kept.includes(n));
            this.current.finishSecuringAccount(this.password, peergos.client.JsUtil.asList(remove), this.progress()).thenApply(function(ctx) {
                that.working = false;
                that.$toast.dismiss('secure');
                that.$toast(that.translate("SECURE.DONE"));
                that.$emit("secured", ctx);
            }).exceptionally(t => that.error(t));
        },
    }
}
</script>
