<template>
    <!-- another user's app is run only once asked: it isn't installed, so this is the only time its permissions are shown -->
    <div v-if="pendingProps != null" class="pg-dialog__mask" @click="close">
        <div class="pg-dialog pg-dialog--prompt" role="dialog" aria-modal="true" :aria-label="translate('DRIVE.RUN')" @click.stop>
            <header class="pg-dialog__head">
                <h3 class="pg-dialog__title">{{ translate("DRIVE.RUN") }}</h3>
                <DialogClose @close="close"/>
            </header>
            <div class="pg-dialog__body app-run">
                <p class="app-run__note">{{ translate("DRIVE.RUN.OTHERS") }}</p>
                <dl class="pg-facts">
                    <div class="pg-facts__item">
                        <dt>Name</dt>
                        <dd>{{ pendingProps.displayName }} <span class="app-run__version">{{ pendingProps.version }}</span></dd>
                    </div>
                    <div class="pg-facts__item">
                        <dt>{{ translate("DRIVE.RUN.OWNER") }}</dt>
                        <dd>{{ appOwner }}</dd>
                    </div>
                    <div class="pg-facts__item">
                        <dt>Description</dt>
                        <dd>{{ pendingProps.description }}</dd>
                    </div>
                    <div class="pg-facts__item" v-if="pendingProps.author.length > 0">
                        <dt>Author</dt>
                        <dd>{{ pendingProps.author }}</dd>
                    </div>
                    <div class="pg-facts__item">
                        <dt>Permissions</dt>
                        <dd v-if="pendingProps.permissions.length == 0">None Required</dd>
                        <dd v-else>
                            <ul class="app-run__permissions">
                                <li v-for="permission in pendingProps.permissions">{{ convertPermissionToHumanReadable(permission) }}</li>
                            </ul>
                        </dd>
                    </div>
                </dl>
            </div>
            <footer class="pg-dialog__foot">
                <div class="pg-dialog__actions">
                    <span class="pg-dialog__spacer"></span>
                    <button type="button" class="pg-btn" @click="close">Cancel</button>
                    <button type="button" class="pg-btn pg-btn--primary" @click="confirmRun()">{{ translate("DRIVE.RUN") }}</button>
                </div>
            </footer>
        </div>
    </div>
    <div v-else-if="!showAppSandbox" class="pg-viewer__mask">
        <!-- while its manifest is read: the frame the app opens in, with a way out should the read
             not finish. The app's own frame then takes its place rather than opening inside a mask
             of this one's, so a click beside an app reaches only the app's mask, which leaves it open -->
        <section class="pg-viewer" role="dialog" aria-modal="true" :aria-label="translate('DRIVE.RUN')">
            <header class="pg-viewer__bar">
                <span class="pg-viewer__icon" aria-hidden="true">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/></svg>
                </span>
                <h2 class="pg-viewer__title">{{ translate("DRIVE.RUN") }}</h2>
                <DialogClose @close="close"/>
            </header>
            <div class="pg-viewer__body">
                <Spinner :absolutePosition="true" :since="openedAt"></Spinner>
            </div>
        </section>
    </div>
    <AppSandbox
        v-else
        v-on:hide-app-sandbox="closeAppSandbox"
        :sandboxAppName="sandboxAppName"
        :currentProps="currentProps"
        :openedAt="openedAt">
    </AppSandbox>
</template>

<script>
const sandboxMixin = require("../../mixins/sandbox/index.js");
const i18n = require("../../i18n/index.js");
const AppSandbox = require("./AppSandbox.vue");
const DialogClose = require("../dialog/DialogClose.vue");
const Spinner = require("../spinner/Spinner.vue");

module.exports = {
    components: {
		AppSandbox,
		DialogClose,
		Spinner
    },
    data: function() {
        return {
            showAppSandbox: false,
            sandboxAppName: '',
            currentProps: null,
            // the manifest of another user's app, until it is agreed to
            pendingProps: null,
            appOwner: '',
            closed: false,
            // the manifest's read and the app's start are one wait, timed from when it was asked for
            openedAt: Date.now()
        }
    },
    props: ['appPropsFile'],
    mixins:[sandboxMixin, i18n],
    computed: {
        ...Vuex.mapState([
            'context',
        ])
    },
    created: function() {
        this.loadAppProperties();
    },
    beforeUnmount: function() {
        this.closed = true;
    },
    methods: {
        close: function () {
            this.$emit("hide-app-run");
        },
        loadAppProperties: function() {
            let that = this;
            that.verifyJSONFile(this.appPropsFile).thenApply((res) => {
                // closed while the manifest was read: its answer is for a run no one is waiting on
                if (that.closed)
                    return;
                if (res.errors.length > 0) {
                    that.showError("Unable to run App: " + res.errors.join(', '));
                    that.close();
                } else {
                    let messagePermission = res.props.permissions.filter(p => (p === "EXCHANGE_MESSAGES_WITH_FRIENDS" || p === "USE_MAILBOX")).length > 0;
                    let templateApp = res.props.template.length > 0;
                    if (!res.props.launchable || messagePermission || templateApp) {
                        that.showError("App must be installed first!");
                        that.close();
                    } else if (that.appPropsFile.getOwnerName() != that.context.username) {
                        that.appOwner = that.appPropsFile.getOwnerName();
                        that.pendingProps = res.props;
                    } else {
                        that.runApp(res.props);
                    }
                }
            });
        },
        showError: function(message) {
            this.$toast.error(message, {timeout:false});
        },
        confirmRun: function() {
            let props = this.pendingProps;
            this.pendingProps = null;
            this.runApp(props);
        },
        runApp: function(props) {
            this.showAppSandbox = true;
            this.sandboxAppName = props.name;
            this.currentProps = props;
        },
        closeAppSandbox() {
            this.showAppSandbox = false;
            this.$emit("hide-app-run");
        },
    }
}
</script>

<style>
.app-run {
	display: flex;
	flex-direction: column;
	gap: 14px;
}

.app-run__note {
	margin: 0;
}

.app-run__version {
	color: var(--pg-muted);
	font-size: var(--text-small);
}

.app-run__permissions {
	margin: 0;
	padding-left: 18px;
}
</style>
