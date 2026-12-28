<template>
	<li class="menu-item" :class="{ 'active': isCurrentView }" @mouseenter="placeTooltip">
		<AppButton @click="setView(view, $event)" :disabled="disabled" :aria-haspopup="own ? 'menu' : null" :aria-expanded="own ? open : null">
			<!-- an installed app shows its own picture, or the grid's stand-in when it has none -->
			<img v-if="image" class="menu__icon menu__image" :src="image" alt="" draggable="false"/>
			<svg v-else-if="app" class="menu__icon menu__image" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/></svg>
			<AppIcon v-else class="menu__icon" :icon="icon"></AppIcon>
			<span class="menu__name">{{ label }} </span>
		</AppButton>
		<span class="menu__tooltip" ref="tooltip">{{ label }}</span>
	</li>
</template>

<script>
const AppButton = require("../AppButton.vue");
const AppIcon = require("../AppIcon.vue");
const router = require("../../mixins/router/index.js");
module.exports = {
	components: {
	    AppButton,
    	AppIcon,
	},
	props: {
		icon: {
			type: String,
			default: "",
		},
		label: {
			type: String,
			default: "",
		},
		view: {
			type: String,
			default: "",
		},
		disabled: {
			type: Boolean,
			default: false,
		},
		// an installed app's name, and its picture as a data: address
		app: {
			type: String,
			default: "",
		},
		image: {
			type: String,
			default: "",
		},
		// whether the menu of a button of the sidebar's own is showing
		open: {
			type: Boolean,
			default: false,
		},
	},
    	mixins:[router],
	computed: {
		...Vuex.mapState([
			'context'
		]),...Vuex.mapGetters([
                    'getPath'
		]),
		isCurrentView() {
			return  this.view !== "" && this.view === this.$store.state.currentView;
		},
		// neither a view nor an app: a button of the sidebar's own, which opens its menu
		own() {
			return this.view === "" && this.app === "";
		},

	},
	methods: {
		setView(view, event) {
			if (this.own) {
				this.$emit("press", event);
				return;
			}
			if (this.$store.state.windowWidth <= 1024) {
				// closed, not flipped: picking a view is never a reason to open the panel,
				// and a selection that did not come from a tap on it opened it before
				this.$store.commit("SET_SIDEBAR", false);
			}
			// an app opens as its tile in the launcher opens it, by the link a home screen shortcut uses
			if (this.app !== "")
				this.openFileOrDir("Launcher", this.context.username, {filename: "", launch: this.app});
			else
				this.openFileOrDir(view, this.context.username, {filename:""});
		},
		placeTooltip() {
			const row = this.$el.getBoundingClientRect();
			this.$refs.tooltip.style.top = (row.top + row.height / 2) + "px";
		},
	},
};
</script>

<style>
.menu-item {
	position: relative;
	height: 64px;
	/* the shortest a row gets in a short window: see the rail's list */
	min-height: 44px;
	padding: 0;
	list-style: none;
	line-height: 64px;
	margin: 0;
	color: var(--color-2);
	display: flex;
	align-items: center;
}

.menu-item.active {
	color: var(--color);
}


.menu-item button {
	width: 100%;
	height: 100%;
	white-space: nowrap;
	padding: 0 16px;
	line-height: 32px;
	text-align: left;
}

.menu-item button svg {
	width: 32px;
	height: 32px;
}

/* an app's picture, the size of a glyph, with the corners its tile has */
.menu-item button .menu__image {
	width: 32px;
	height: 32px;
	padding: 2px;
	border-radius: var(--radius-control);
	object-fit: cover;
	vertical-align: middle;
}


.app-navigation .menu__name {
	opacity: 0;
	pointer-events: none;
	transition: all 0.3s ease;
}

.app-navigation.expanded .menu__name {
	transition: 0s;
	opacity: 1;
	pointer-events: auto;
	margin-left: 4px;
}

/* a name too long for the open sidebar, as an app's can be, ends in an ellipsis: a phone's panel
   would scroll sideways for it */
.app-navigation.expanded .menu-item button {
	overflow: hidden;
	text-overflow: ellipsis;
}

/* fixed, so the list's scrolling doesn't cut it off: placeTooltip puts it level with the row.
   Beside the rail from the start, not over the list until first placed, which Chromium
   then fails to repaint */
.app-navigation .menu__tooltip {
	position: fixed;
	left: 72px;
	transform: translateY(-50%);
	display: block;
	border-radius: 4px;
	padding: 8px 8px;
	font-size:16px;
	line-height: 14px;
	background: var(--bg-2);
	pointer-events: none;
	transition: 0s;
	opacity: 0;
	color: var(--color-hover);
	/* an app's name can be any length */
	max-width: 320px;
	white-space: nowrap;
	overflow: hidden;
	text-overflow: ellipsis;
}

.app-navigation.expanded .menu__tooltip {
	display: none;
}

.menu-item:hover {
	color: var(--color-hover);
}

.app-navigation .menu-item:hover .menu__tooltip {
	/* not top: a label moved to its row would glide there from the last one */
	transition: opacity 0.5s ease, transform 0.5s ease;
	opacity: 1;
	transform: translate(16px, -50%);
}

@media (max-width: 1024px) {
	.app-navigation .menu__name {
		transition: none;
	}
}
</style>
