<template>
	<div class="toast-action">
		<span class="toast-action__text">{{ text }}</span>
		<button type="button" class="toast-action__button" @click.stop="act">{{ label }}</button>
	</div>
</template>

<script>
// A toast's message with one action beside it, such as Undo: the action runs once and the toast goes
module.exports = {
	props: {
		// set by the toaster on whatever it renders inside a toast
		toastId: {
			type: [String, Number],
			default: null
		},
		text: String,
		label: String,
	},
	emits: ["action", "close-toast"],
	methods: {
		act() {
			this.$emit("close-toast");
			this.$emit("action");
		},
	},
};
</script>

<style>
/* on a narrow screen, with a long message, the button goes under the message rather than squeezing it */
.toast-action {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 8px 16px;
}

/* as a toast that is only text */
.toast-action__text {
	flex: 1 1 10em;
	line-height: 24px;
	font-size: 16px;
	word-break: break-word;
}

/* in the toast's own colour, so it reads on each of its backgrounds */
.toast-action__button {
	flex: none;
	min-height: 36px;
	padding: 0 12px;
	border: 1px solid currentColor;
	border-radius: var(--radius-control);
	background: transparent;
	color: inherit;
	font: inherit;
	font-weight: 600;
	cursor: pointer;
}

.toast-action__button:hover,
.toast-action__button:focus-visible {
	background: rgba(255, 255, 255, 0.15);
}
</style>
