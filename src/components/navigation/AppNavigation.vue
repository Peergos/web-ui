<template>
	<nav class="app-navigation" :class="{ expanded: isOpen }">

		<div class="nav-dismiss" @click="toggleSidebar()" aria-hidden="true"></div>

		<AppIcon class="logo" :icon="isOpen ? 'logo-full' : 'logo-min'" @click="toggleSidebar()"/>

		<AppButton
			class="toggle-theme"
			size="small"
			:icon="isDark ? 'sun' : 'moon'"
			@click="toggleTheme()"
			aria-label="Toggle themes"
		/>

		<ul class="nav-list" @scroll.passive="placeHoveredTooltip">
            <MenuItem :label="translate('APPNAV.LAUNCHER')" icon="launcher" view="Launcher" />
			<MenuItem :label="translate('APPNAV.DRIVE')" icon="folder" view="Drive" />
            <MenuItem :label="translate('APPNAV.SHAREDWITH')" icon="shared" view="SharedWith" />
            <MenuItem :label="translate('APPNAV.SYNC')" icon="sync" view="Sync"/>
            <MenuItem :label="translate('APPNAV.MOUNT')" icon="drive" view="Mount"/>
			<MenuItem :label="translate('APPNAV.NEWSFEED')" icon="news" view="NewsFeed" />
			<MenuItem :label="translate('APPNAV.SOCIAL')" icon="social" view="Social" />
			<MenuItem :label="translate('APPNAV.CAL')" icon="calendar" view="Calendar" />
			<MenuItem :label="translate('APPNAV.ADDRESSBOOK')" icon="address-book" view="AddressBook" />
			<!-- last, above the storage line that says how much it holds -->
			<MenuItem :label="translate('APPNAV.TRASH')" icon="trash" view="Trash" />
		</ul>


		<NavigationStorage
			:is-premium="false"
		/>
	</nav>
</template>

<script>
const AppButton = require("../AppButton.vue");
const AppIcon = require("../AppIcon.vue");
const MenuItem = require('./NavigationMenuItem.vue');
const NavigationStorage = require('./NavigationStorage.vue');
const loopback = require("../../mixins/loopback/index.js");
const lockPage = require("../dialog/page-lock.js");
const i18n = require("../../i18n/index.js");

module.exports = {
	components: {
	    AppButton,
    	AppIcon,
		MenuItem,
		NavigationStorage,
	},
        mixins:[i18n],
        mounted: function() {
                // a phone's panel starts closed however the last desktop session left it:
                // restoring "open" here reopened it every time picking a view remounted this
                if (this.$store.getters.isMobile) {
                    this.$store.commit("SET_SIDEBAR", false);
                    return;
                }
                let open = localStorage.getItem("side-bar-open");
                if (open != null)
                    this.$store.commit("SET_SIDEBAR", "true" === open);
        },
	beforeUnmount() {
		lockPage(this, false);
	},
	watch: {
		// up to 1024px the panel lies over the view, and a tap on the view only closes the
		// panel: the view doesn't scroll under it either
		overView(over) {
			lockPage(this, over);
		},
	},
	computed: {
		isOpen() {
			return this.$store.state.isSidebarOpen;
		},
		overView() {
			return this.isOpen && this.$store.state.windowWidth <= 1024;
		},
		currentTheme() {
			return this.$store.getters.currentTheme;
		},
		isDark() {
			return this.$store.state.isDark;
		},
		isLocalHost() {
		    return loopback.isLoopbackHost(window.location.hostname);
		},
	},
	methods: {
		// a row scrolled under a pointer that stays still gets no mouseenter to place its label
		placeHoveredTooltip(e) {
			const row = e.target.querySelector(".menu-item:hover");
			if (row) row.dispatchEvent(new MouseEvent("mouseenter"));
		},
		toggleSidebar() {
			this.$store.commit("TOGGLE_SIDEBAR");
			// only a desktop's rail is a preference worth keeping: a phone's panel opens
			// and closes with the view, and writing it here decided how the next desktop
			// session started - the same reason mounted() does not read it on a phone
			if (! this.$store.getters.isMobile)
				localStorage.setItem("side-bar-open", this.isOpen ? "true" : "false");
		},
		toggleTheme() {
			this.$store.commit("TOGGLE_THEME");

			document.documentElement.setAttribute(
				"data-theme",
				this.currentTheme
			);
			localStorage.setItem("theme", this.currentTheme);
		},
	},
};
</script>

<style>
.app-navigation {
	position: fixed;
	top: 0;
	left: 0;
	z-index: 300;

	display: flex;
	flex-direction: column;
	height: 100%;
	width: 72px;
	padding-top:16px;
	background: var(--bg-2);
	transition: all 0.5s ease;
}
.app-navigation.expanded {
	width: 240px;
}

.app-navigation .logo {
	width: 100%;
	height: 32px;
	margin:  0;
	padding: 0 16px;
	cursor: pointer;
	flex-shrink: 0;
}

/* Ten rows of 64px with the storage under them are taller than a laptop's window once the
   browser's own bars are off it: on a short window the rows give up height, down to the menu
   item's minimum, and then scroll between the crest and the storage, which both stay put */
.app-navigation .nav-list {
	margin-top: var(--app-margin);
	margin-bottom: auto;
	padding: 0;
	display: flex;
	flex-direction: column;
	min-height: 0;
}



.app-navigation .toggle-theme svg {
	width: 24px;
	height: 24px;
}

/* nothing to dismiss beside a sidebar that is always there */
.nav-dismiss {
	display: none;
}

/* in the sidebar's own corner, not the screen's: at the screen's it would land on the
   header buttons of the view showing beside the panel */
.app-navigation .toggle-theme {
	position: absolute;
	top: 16px;
	right: 16px;
	opacity: 1;
}

@media (min-width: 1025px) {
	/* the rail has no room beside the crest, so the theme arrives with the labels */
	.app-navigation .toggle-theme {
		display: none;
	}

	.app-navigation.expanded .toggle-theme {
		display: block;
	}

	/* the rail's labels are placed beside it from outside the list, so the list can scroll;
	   only up and down, or the rows, wider than the rail while it opens, show a sideways bar.
	   A thin bar leaves the 72px rail room for its icons */
	.app-navigation .nav-list {
		overflow-y: auto;
		overflow-x: hidden;
		scrollbar-width: thin;
	}
}

@media (max-width: 1024px) {
	/* a panel beside the view, not a sheet in place of it: as wide as its own content,
	   and the same shape open or closed, so closing is a fade with nothing moving */
	.app-navigation,
	.app-navigation.expanded {
		width: max-content;
		max-width: 85vw;
	}

	.app-navigation {
		border-right: 1px solid var(--border-color);
		opacity: 0;
		pointer-events: none;
		transition: opacity 0.3s, padding 0s 0.3s;
	}

	.app-navigation.expanded {
		visibility: visible;
		opacity: 1;
		transition: opacity 0.3s;
		pointer-events: all;
	}

	/* labels and figure stay visible while the panel fades; a tooltip only earns its
	   place beside a rail of bare icons */
	.app-navigation .menu-item .menu__name,
	.app-navigation .navigation-storage .storage {
		opacity: 1;
	}

	.app-navigation .menu-item .menu__name {
		margin-left: 4px;
	}

	.app-navigation .menu-item .menu__tooltip {
		display: none;
	}

	/* a phone held sideways is shorter than even the shortest rows: in the panel, which has
	   no labels beside it to cut off, they scroll, with the storage staying under them */
	.app-navigation .nav-list {
		overflow-y: auto;
	}

	/* a tap on the view dismisses the panel, without dimming what is under it: the
	   layer starts at the panel's own edge, so a tap on the panel itself is not one */
	.app-navigation.expanded .nav-dismiss {
		display: block;
		position: absolute;
		top: 0;
		bottom: 0;
		left: 100%;
		width: 100vw;
		z-index: -1;
		background-color: transparent;
	}
}
</style>
