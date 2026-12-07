<template>
<transition name="modal">
<div class="pg-dialog__mask" @click="close">
    <div class="pg-dialog pg-dialog--prompt" role="dialog" aria-modal="true" :aria-label="name" @click.stop>
        <header class="pg-dialog__head">
            <h3 class="pg-dialog__title">{{ name }}</h3>
            <DialogClose @close="close"/>
        </header>
        <div class="pg-dialog__body">
            <dl class="pg-facts">
                <div class="pg-facts__item">
                    <dt>Size</dt>
                    <dd>{{ size }}</dd>
                </div>
                <div class="pg-facts__item" v-if="mimeType">
                    <dt>MIME type</dt>
                    <dd>{{ mimeType }}</dd>
                </div>
                <div class="pg-facts__item">
                    <dt>Type</dt>
                    <dd>{{ type }}</dd>
                </div>
                <div class="pg-facts__item">
                    <dt>Created</dt>
                    <dd>{{ created }}</dd>
                </div>
                <div class="pg-facts__item">
                    <dt>Modified</dt>
                    <dd>{{ modified }}</dd>
                </div>
                <div class="pg-facts__item" v-if="! file.isDirectory()">
                    <dt>SHA-256</dt>
                    <dd v-if="digest != null" class="file-details__hash">
                        <span class="file-details__digest">{{ digest }}</span>
                        <button type="button" class="pg-btn" @click="copyDigest">
                            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="9" y="9" width="12" height="12" rx="2"/><path d="M5 15V5a2 2 0 0 1 2-2h10"/></svg>
                            {{ translate("DRIVE.DETAILS.HASH.COPY") }}
                        </button>
                    </dd>
                    <dd v-else-if="hashing != null" class="file-details__hash">
                        <div class="pg-activityrow">
                            <p class="pg-activity">{{ translate("DRIVE.DETAILS.HASH.CALCULATING") }}</p>
                            <span class="pg-pct">{{ hashPercent }}%</span>
                        </div>
                        <div class="pg-bar pg-bar--determinate" role="progressbar" :aria-valuenow="hashPercent"
                            aria-valuemin="0" aria-valuemax="100" :aria-label="translate('DRIVE.DETAILS.HASH.CALCULATING')">
                            <span :style="{ width: hashPercent + '%' }"></span>
                        </div>
                        <button type="button" class="pg-btn pg-btn--quiet" @click="cancelHash">{{ translate("PROMPT.CANCEL") }}</button>
                    </dd>
                    <dd v-else class="file-details__hash">
                        <p v-if="hashError != null" class="pg-errorbox">
                            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M12 7v6"/><path d="M12 16.5v.01"/></svg>
                            <span>{{ hashError }}</span>
                        </p>
                        <button type="button" class="pg-btn" @click="calculateHash">{{ translate("DRIVE.DETAILS.HASH.CALCULATE") }}</button>
                    </dd>
                </div>
            </dl>
        </div>
    </div>
</div>
</transition>
</template>

<script>
const DialogClose = require("./dialog/DialogClose.vue");
const helpers = require("../mixins/storage/index.js");
const i18n = require("../i18n/index.js");

// a file's size as a number; sizeLow is a signed 32-bit int
function sizeOf(props) {
    let low = props.sizeLow();
    if (low < 0) low = low + Math.pow(2, 32);
    return low + props.sizeHigh() * Math.pow(2, 32);
}

module.exports = {
    components: {
        DialogClose,
    },
    mixins: [i18n],
    props: ['file'],
    data() {
        return {
            // the file's SHA-256 in hex, as sha256sum gives it, once calculated
            digest: null,
            // {done, size} while it is being calculated
            hashing: null,
            hashError: null,
            // which calculation is the current one: a cancelled one, or one whose dialog has
            // closed, reads no further
            hashRun: 0,
        };
    },
    created() {
        // the page's turn between the chunks of a calculation: see calculateHash
        this.turn = new MessageChannel();
    },
    beforeUnmount() {
        this.hashRun++;
        this.turn.port1.close();
    },
    watch: {
        // another file in the same dialog, or the same one listed anew: what was shown is not its hash
        file() {
            this.hashRun++;
            this.digest = null;
            this.hashing = null;
            this.hashError = null;
        },
    },
    computed: {
        ...Vuex.mapState([
            'context',
        ]),
        name() {
            return this.file.getFileProperties().name;
        },
        size() {
            return helpers.convertBytesToHumanReadable(sizeOf(this.file.getFileProperties()));
        },
        hashPercent() {
            return this.hashing.size > 0 ? Math.floor(this.hashing.done * 100 / this.hashing.size) : 0;
        },
        mimeType() {
            return this.file.getFileProperties().mimeType;
        },
        type() {
            return this.file.getFileProperties().getType();
        },
        created() {
            return this.formatDateTime(this.file.getFileProperties().created);
        },
        modified() {
            return this.formatDateTime(this.file.getFileProperties().modified);
        },
    },
    methods: {
        close() {
            this.$emit('hide-file-details');
        },
        /** Reads the whole file, so for a big one it takes a while: about twice as long as reading it
         *  alone, as the hashing is as slow again. Its size is kept as a number, not a 32-bit int:
         *  the content hash the core offers in the browser passes it as one, and fails or hashes a
         *  part for a file of 2 GiB and up. */
        calculateHash() {
            let run = ++this.hashRun;
            let current = () => this.hashRun === run;
            let hash = new sha256stream([]);
            let done = 0;
            let size = 0;
            let buf = null;
            this.hashError = null;
            this.hashing = {done: 0, size: 0};
            let finish = () => {
                this.hashing = null;
                this.digest = Array.from(hash.complete(), b => b.toString(16).padStart(2, '0')).join('');
            };
            let fail = t => {
                if (! current())
                    return null;
                console.log(t);
                this.hashing = null;
                this.hashError = this.translate("DRIVE.DETAILS.HASH.ERROR");
                return null;
            };
            // a row the listing is still filling in says its file is empty, until it is asked for the file
            let ready = this.file.isWrapper ? this.file.getFile() : peergos.shared.util.Futures.of(this.file);
            ready.thenCompose(file => {
                if (! current())
                    return peergos.shared.util.Futures.of(null);
                size = sizeOf(file.getFileProperties());
                this.hashing.size = size;
                if (size == 0)
                    return peergos.shared.util.Futures.of(null);
                // 5 MiB at a time, as a download reads
                buf = convertToByteArray(new Uint8Array(Math.min(5 * 1024 * 1024, size)));
                // the version whose size and dates are shown: the latest may be another by now, and the
                // other streams take the chunks after the first from it
                return file.getVersionInputStream(this.context.network, this.context.crypto, 5, read => {});
            }).thenApply(reader => {
                // a calculation since cancelled stops here, and leaves the turns to the one after it
                if (! current())
                    return;
                let next = () => {
                    if (! current())
                        return;
                    if (done == size) {
                        finish();
                        return;
                    }
                    reader.readIntoArray(buf, 0, Math.min(buf.length, size - done)).thenApply(read => {
                        if (! current())
                            return;
                        let n = read.value_0;
                        if (! (n > 0)) {
                            fail("Read nothing, " + done + " bytes in");
                            return;
                        }
                        hash.update(buf, n);
                        done += n;
                        this.hashing.done = done;
                        // The page gets its turn before the next chunk, to paint and to take a click on
                        // Cancel: a read of what the reader holds already completes at once, so chained
                        // straight on, several chunks would be hashed in one go. A task, not a timer,
                        // which a tab in the background has held back.
                        this.turn.port2.postMessage(run);
                    }).exceptionally(fail);
                };
                // a turn asked for by a calculation since cancelled goes no further
                this.turn.port1.onmessage = e => {
                    if (e.data !== run)
                        return;
                    try {
                        next();
                    } catch (t) {
                        fail(t);
                    }
                };
                next();
            }).exceptionally(fail);
        },
        cancelHash() {
            this.hashRun++;
            this.hashing = null;
        },
        copyDigest() {
            let failed = () => this.$toast.error(this.translate("DRIVE.DETAILS.HASH.COPY_FAILED"));
            // the clipboard is only there in a secure context, which plain http to another machine isn't
            if (navigator.clipboard == null) {
                failed();
                return;
            }
            navigator.clipboard.writeText(this.digest).then(() => {
                this.$toast.success(this.translate("DRIVE.DETAILS.HASH.COPIED"));
            }, failed);
        },
        formatDateTime(dateTime) {
            let date = new Date(dateTime.toString() + "+00:00");
            let formatted = date.getFullYear() + '-' + (date.getMonth() + 1) + '-' + date.getDate()
                + ' ' + (date.getHours() < 10 ? '0' : '') + date.getHours()
                + ':' + (date.getMinutes() < 10 ? '0' : '') + date.getMinutes()
                + ':' + (date.getSeconds() < 10 ? '0' : '') + date.getSeconds();
            return formatted;
        },
    }
}
</script>

<style>
/* the value, then what can be done with it; the buttons keep their own width. The last row
   of the dialog, so it leaves the room below that the dialog's sides have. */
.file-details__hash {
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding-bottom: 12px;
}
.file-details__hash .pg-btn {
    align-self: flex-start;
}
/* Cancel at the end, as the progress of an upload has its actions */
.file-details__hash .pg-btn--quiet {
    align-self: flex-end;
}
/* in the font the fingerprint numbers have, for comparing it digit by digit */
.file-details__digest {
    font-family: ui-monospace, Menlo, Consolas, monospace;
    font-size: 14px;
    font-variant-numeric: tabular-nums;
}
</style>
