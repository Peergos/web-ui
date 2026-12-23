<template>
	<div class="release-toast">
		<p class="release-toast__text">{{ text }}</p>
		<div class="release-toast__actions">
			<button type="button" class="pg-btn pg-btn--primary release-toast__open" @click="open">{{ translate("RELEASE.NEWER.OPEN") }}</button>
		</div>
	</div>
</template>

<script>
const i18n = require("../i18n/index.js");
module.exports = {
	mixins: [i18n],
	props: {
		toastId: {
			type: [String, Number],
			default: null
		},
		text: {
			type: String,
			default: ''
		}
	},
	emits: ["open", "close-toast"],
	methods: {
		open() {
			this.$emit("open");
			this.$emit("close-toast");
		}
	}
}
</script>

<style>
.release-toast__text {
	margin: 0;
}

.release-toast__actions {
	display: flex;
	justify-content: flex-end;
	margin-top: 8px;
}

.release-toast .release-toast__open {
	min-height: 32px;
	padding: 6px 12px;
	font-size: 13px;
}
</style>
