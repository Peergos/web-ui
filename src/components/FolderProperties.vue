<template>
<transition name="modal">
<div class="pg-dialog__mask" @click="close">
    <div class="pg-dialog pg-dialog--prompt" role="dialog" aria-modal="true" :aria-label="'Folder: ' + folder_properties.folderName" @click.stop>
        <header class="pg-dialog__head">
            <h3 class="pg-dialog__title">{{ 'Folder: ' + folder_properties.folderName }}</h3>
            <DialogClose @close="close"/>
        </header>
        <div class="pg-dialog__body">
            <dl class="pg-facts">
                <div class="pg-facts__item">
                    <dt>File(s)</dt>
                    <dd>{{ folder_properties.fileCount }}</dd>
                </div>
                <div class="pg-facts__item">
                    <dt>Folder(s)</dt>
                    <dd>{{ folder_properties.folderCount }}</dd>
                </div>
                <div class="pg-facts__item">
                    <dt>Total Size</dt>
                    <dd>{{ actualSize }}</dd>
                </div>
            </dl>
            <p v-if="folder_properties.failure != null" class="pg-errorbox">
                {{ "Couldn't read every folder, so these are only the counts so far: " + folder_properties.failure }}
            </p>
            <p v-else-if="! folder_properties.counted" class="pg-note">Counting…</p>
        </div>
    </div>
</div>
</transition>
</template>

<script>
const DialogClose = require("./dialog/DialogClose.vue");
const helpers = require("../mixins/storage/index.js");
module.exports = {
    components: {
        DialogClose,
    },
    // filled in by whoever opened the dialog while it counts
    props: ['folder_properties'],
    computed: {
        actualSize: function() {
            return helpers.convertBytesToHumanReadable(this.folder_properties.actualSize);
        }
    },
    // closed before the count is done: nobody is left to show it to
    beforeUnmount: function() {
        this.folder_properties.closed = true;
    },
    methods: {
        close: function () {
            this.$emit("hide-folder-properties-view");
        }
    }
}
</script>

