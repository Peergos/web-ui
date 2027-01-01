<template>
	<nav class="app-navigation" :class="{ expanded: isOpen }"
		@contextmenu="onContextMenu" @click.capture="swallowClick" @keydown="menuKeyOnRow">

		<div class="nav-dismiss" @click="toggleSidebar()" aria-hidden="true"></div>

		<AppIcon class="logo" :icon="isOpen ? 'logo-full' : 'logo-min'" @click="toggleSidebar()"/>

		<AppButton
			class="toggle-theme"
			size="small"
			:icon="isDark ? 'sun' : 'moon'"
			@click="toggleTheme()"
			aria-label="Toggle themes"
		/>

		<!-- the rows, in the order and with the entries this account chose -->
		<ul class="nav-list" ref="list" :class="{'nav-list--waiting': waiting, 'nav-list--moving': drag != null, 'nav-list--menu': menu != null}" @scroll.passive="onListScroll" @pointerdown="press" @touchmove="holdStill" @touchend="holdStill">
			<MenuItem v-for="(item, i) in items" :key="item.id" :data-id="item.id"
				:label="item.label" :icon="item.icon" :view="item.view" :app="item.app" :image="item.image"
				:class="{'menu-item--dragged': drag != null && drag.from == i, 'menu-item--shifted': drag != null && drag.from != i, 'menu-item--menu': menu != null && menu.id == item.id}"
				:style="shift(i)" />
			<!-- there once a view is taken off: its menu opens the view, or puts it back -->
			<MenuItem v-if="takenOff.length > 0" class="nav-more" :class="{active: takenOff.includes($store.state.currentView)}"
				:label="translate('APPNAV.MORE')" icon="more" :open="menu != null && menu.more"
				@press="openMenu(null, $event.currentTarget, null)" />
		</ul>

		<ul v-if="menu != null" ref="menu" class="nav-menu pg-menu" role="menu" tabindex="-1" :aria-label="menu.title"
			:style="menu.style" @keydown="menuKey" @focusout="menuLeave">
			<template v-for="entry in menu.entries">
				<li v-if="entry.divider" class="divider" role="separator"></li>
				<li v-else role="menuitem" tabindex="-1" :aria-disabled="entry.disabled ? 'true' : null"
					@click="choose(entry, $event)">{{ entry.label }}</li>
			</template>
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
const router = require("../../mixins/router/index.js");
const sidebar = require("../../mixins/sidebar/index.js");

const VIEWS = sidebar.VIEWS;
// how far a pointer travels before it is a drag (or, for a finger, a scroll), and how long a finger rests before it is a hold
const SLOP = 8, HOLD = 500, EDGE = 36;

module.exports = {
	components: {
	    AppButton,
    	AppIcon,
		MenuItem,
		NavigationStorage,
	},
        mixins:[i18n, router, sidebar],
	data() {
		return {
			// the open menu: {id, more, entries, style, title, opener}
			menu: null,
			// the row being moved: {from, to, height, dy, ...}
			drag: null,
			// the saved order was waited for long enough
			waited: false,
		};
	},
        mounted: function() {
                setTimeout(() => this.waited = true, 1000);
                window.addEventListener("pointerdown", this.pressElsewhere, true);
                // a phone's panel starts closed however the last desktop session left it:
                // restoring "open" here reopened it every time picking a view remounted this
                if (this.$store.state.windowWidth <= 1024) {
                    this.$store.commit("SET_SIDEBAR", false);
                    return;
                }
                let open = localStorage.getItem("side-bar-open");
                if (open != null)
                    this.$store.commit("SET_SIDEBAR", "true" === open);
        },
	beforeUnmount() {
		lockPage(this, false);
		this.endPress();
		window.removeEventListener("pointerdown", this.pressElsewhere, true);
	},
	watch: {
		// up to 1024px the panel lies over the view, and a tap on the view only closes the
		// panel: the view doesn't scroll under it either
		overView(over) {
			lockPage(this, over);
		},
		isOpen() {
			this.menu = null;
		},
		// a phone was turned, say: the rows and the window's edge are elsewhere
		"$store.state.windowWidth"() {
			this.closeMenu(true);
		},
		// an app's picture is read once, when the app is first shown here
		items: {
			immediate: true,
			handler(items) {
				items.filter(item => item.app != null).forEach(item => this.loadIcon(item.app));
			},
		},
		// says, with nothing about the account in it, that a sidebar was arranged in this browser
		"$store.state.sidebar"(layout) {
			if (layout.order.length > 0 || layout.hidden.length > 0)
				localStorage.setItem("side-bar-arranged", "true");
		},
	},
	computed: {
		...Vuex.mapState(['context']),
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
		items() {
			const apps = this.$store.state.sandboxedApps.appsInstalled;
			return this.sidebarEntries().map(id => {
				if (! id.startsWith(sidebar.APP))
					return {id: id, view: id, label: this.translate(VIEWS[id].label), icon: VIEWS[id].icon};
				const app = apps.find(a => a.name == id.substring(sidebar.APP.length));
				// only a picture held in the page: an address could be fetched from anywhere
				const image = /^data:image\/(png|jpeg|webp);base64,/.test(app.thumbnail || "") ? app.thumbnail : "";
				return {id: id, app: app.name, label: app.displayName, image: image};
			});
		},
		takenOff() {
			const shown = this.items.map(item => item.id);
			return Object.keys(VIEWS).filter(view => ! shown.includes(view));
		},
		// where a sidebar was arranged before, the rows wait a moment for the saved order rather than jump to it
		waiting() {
			const layout = this.$store.state.sidebar;
			// the apps are read apart from the order that names them
			const read = layout.loaded && (this.$store.state.sandboxedApps.appsLoaded || ! layout.order.some(id => id.startsWith(sidebar.APP)));
			return ! read && ! this.waited && localStorage.getItem("side-bar-arranged") != null;
		},
	},
	methods: {
		// a row scrolled under a pointer that stays still gets no mouseenter to place its label
		onListScroll(e) {
			this.menu = null;
			const row = e.target.querySelector(".menu-item:hover");
			if (row) row.dispatchEvent(new MouseEvent("mouseenter"));
		},
		toggleSidebar() {
			this.$store.commit("TOGGLE_SIDEBAR");
			// only a desktop's rail is a preference worth keeping: a phone's panel opens
			// and closes with the view, and writing it here decided how the next desktop
			// session started - the same reason mounted() does not read it on a phone
			if (this.$store.state.windowWidth > 1024)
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

		// an app's picture, as its tile in the launcher shows it
		loadIcon(name) {
			const app = this.$store.state.sandboxedApps.appsInstalled.find(a => a.name == name);
			if (app == null || app.thumbnail != null || app.appIcon.length == 0)
				return;
			if (app.templateIconBase64 != null && app.templateIconBase64.length > 0) {
				app.thumbnail = app.templateIconBase64;
				return;
			}
			const context = this.$store.state.context;
			context.getByPath("/" + context.username + "/.apps/" + name + "/assets/" + app.appIcon).thenApply(file => {
				if (file.ref != null)
					app.thumbnail = file.get().getBase64Thumbnail();
			});
		},

		/* The menu, by the WAI-ARIA menu pattern: for a row its own entries first, for More the views
		   taken off, to open; then what can be added, which is all an empty place offers. at: where
		   the pointer was, or null for beside the element it was opened from. */
		openMenu(id, opener, at, resting) {
			const items = this.items, i = items.findIndex(item => item.id == id), item = items[i];
			// opened from the More row itself: an empty place has no opener
			const more = item == null && opener != null;
			const entries = [];
			// as a row does: a phone's panel doesn't stay open over the view
			const open = view => () => {
				if (this.overView)
					this.$store.commit("SET_SIDEBAR", false);
				this.openFileOrDir(view, this.context.username, {filename: ""});
			};
			if (item != null) {
				entries.push({label: this.translate("APPNAV.EDIT.UP"), disabled: i == 0,
					run: () => this.changeSidebar({move: id, before: items[i - 1].id})});
				entries.push({label: this.translate("APPNAV.EDIT.DOWN"), disabled: i == items.length - 1,
					run: () => this.changeSidebar({move: id, before: i + 2 < items.length ? items[i + 2].id : null})});
				if (id != sidebar.FIXED)
					entries.push({label: this.translate("APPNAV.EDIT.REMOVE"),
						run: () => this.changeSidebar(item.app != null ? {remove: item.app} : {hide: id})});
				entries.push({divider: true});
			}
			if (more) {
				this.takenOff.forEach(view => entries.push({label: this.translate(VIEWS[view].label), run: open(view)}));
				entries.push({divider: true});
			}
			this.takenOff.forEach(view => entries.push({
				label: this.translate("APPNAV.EDIT.ADD").replace("$NAME", this.translate(VIEWS[view].label)),
				run: () => this.changeSidebar({show: view})}));
			entries.push({label: this.translate("APPNAV.EDIT.APPS"), run: open("Launcher")});
			if (opener == null)
				opener = item == null ? this.lastButton() : this.$el.querySelector('[data-id="' + CSS.escape(id) + '"] button');
			if (at == null) {
				const box = opener.getBoundingClientRect();
				at = {x: box.right - 8, y: box.top + box.height / 2};
			}
			this.menu = {id: id, more: more, entries: entries, opener: opener,
				title: item != null ? item.label : this.translate(more ? "APPNAV.MORE" : "APPNAV.EDIT"),
				style: {left: at.x + "px", top: at.y + "px"}};
			// its size is only known once drawn: then, before it is painted, it is kept inside the window and takes the focus
			this.$nextTick(() => {
				const menu = this.$refs.menu;
				if (menu == null)
					return;
				const gap = 8, width = menu.offsetWidth, height = menu.offsetHeight;
				const left = Math.max(gap, Math.min(at.x, window.innerWidth - width - gap));
				const top = Math.max(gap, Math.min(at.y, window.innerHeight - height - gap));
				this.menu.style = {left: left + "px", top: top + "px"};
				// a finger still resting is waited for: Android's own long press gives the focus to the row, and a menu that loses it closes
				if (! resting)
					this.focusEntry(0);
			});
		},
		menuEntries() {
			return this.$refs.menu == null ? [] : Array.from(this.$refs.menu.querySelectorAll('[role="menuitem"]'));
		},
		focusEntry(index) {
			const all = this.menuEntries();
			if (all.length == 0)
				return;
			const entry = all[(index + all.length) % all.length];
			entry.focus({preventScroll: true});
			// a menu taller than the window scrolls inside itself, and nothing else scrolls for it
			const menu = this.$refs.menu;
			menu.scrollTop = Math.max(Math.min(menu.scrollTop, entry.offsetTop), entry.offsetTop + entry.offsetHeight - menu.clientHeight);
		},
		closeMenu(refocus) {
			const menu = this.menu;
			this.menu = null;
			if (refocus && menu != null && menu.opener != null && menu.opener.isConnected)
				menu.opener.focus({preventScroll: true});
		},
		// of the last row, which is More once a view is taken off
		lastButton() {
			return this.$el.querySelector(".nav-list .menu-item:last-child button");
		},
		choose(entry, e) {
			if (entry.disabled)
				return;
			const opener = this.menu.opener;
			this.closeMenu(false);
			entry.run();
			// once the rows are drawn again: a row that moved up was taken out and put back, which loses
			// the focus, and one that is gone leaves it to the last. Chosen by key, the list follows the
			// focus; chosen by a pointer, it stays where it is.
			this.$nextTick(() => (opener.isConnected ? opener : this.lastButton()).focus({preventScroll: e.detail > 0}));
		},
		menuKey(e) {
			const all = this.menuEntries(), at = all.indexOf(document.activeElement);
			if (e.key == "ArrowDown") this.focusEntry(at + 1);
			else if (e.key == "ArrowUp") this.focusEntry(at < 0 ? -1 : at - 1);
			else if (e.key == "Home") this.focusEntry(0);
			else if (e.key == "End") this.focusEntry(-1);
			else if (e.key == "Escape" || e.key == "Tab") this.closeMenu(true);
			else if ((e.key == "Enter" || e.key == " ") && at >= 0) all[at].click();
			else return;
			e.preventDefault();
			e.stopPropagation();
		},
		// a press anywhere else closes the menu, also where a tap moves no focus
		pressElsewhere(e) {
			// a new press: the click to let pass belonged to the one before
			this.swallow = null;
			const menu = this.menu;
			if (menu == null || this.$refs.menu == null || this.$refs.menu.contains(e.target))
				return;
			this.closeMenu(false);
			// beside the panel it closes the menu only, not the panel with it; on the button that opens
			// the menu, not to open it again; and a finger's tap on the sidebar opens nothing, as in the drive
			if (e.target.closest(".nav-dismiss") != null || (menu.more && menu.opener.contains(e.target))
					|| (e.pointerType != "mouse" && this.$el.contains(e.target)))
				this.swallow = Date.now() + 400;
		},
		menuLeave(e) {
			if (this.menu != null && ! this.$refs.menu.contains(e.relatedTarget))
				this.closeMenu(false);
		},
		// Shift+F10 and the menu key, for the engines that send no contextmenu event for them
		menuKeyOnRow(e) {
			if (! ((e.key == "F10" && e.shiftKey) || e.key == "ContextMenu") || this.menu != null)
				return;
			const row = e.target.closest(".menu-item");
			if (row == null)
				return;
			e.preventDefault();
			this.openMenu(row.dataset.id || null, row.querySelector("button"), null);
		},
		/* A right-click, the menu key, or the browser's own long press. Every one on the sidebar is
		   ours, also where there is little to offer: the desktop app would open its own menu instead. */
		onContextMenu(e) {
			if (e.target.closest(".nav-dismiss") != null)
				return;
			e.preventDefault();
			if (e.target.closest(".nav-menu") != null)
				return;
			const p = this.pressed;
			if (p != null && p.touch) {
				// the browser's long press came before ours
				if (! p.held)
					this.hold(p);
				return;
			}
			const row = e.target.closest(".menu-item[data-id]");
			const pointed = e.clientX > 0 || e.clientY > 0;
			// the press that asked can end in a click too (Ctrl and a click on a Mac, in Firefox), which is not one on the row
			if (pointed)
				this.swallow = Date.now() + 400;
			this.openMenu(row == null ? null : row.dataset.id, null, pointed ? {x: e.clientX, y: e.clientY} : null);
		},

		/* One press, three meanings. A mouse that travels with its button down moves the row. A
		   finger that travels at once scrolls the list, which is the browser's to do; one that
		   rests opens the menu, and if it then travels it moves the row instead. */
		press(e) {
			if (e.pointerType == "mouse" && e.button != 0)
				return;
			this.endPress();
			const row = e.target.closest(".menu-item[data-id]");
			const p = {pointer: e.pointerId, touch: e.pointerType != "mouse", x: e.clientX, y: e.clientY,
				id: row == null ? null : row.dataset.id, held: false, timer: null};
			this.pressed = p;
			if (p.touch)
				p.timer = setTimeout(() => this.hold(p), HOLD);
			window.addEventListener("pointermove", this.travel);
			window.addEventListener("pointerup", this.release);
			window.addEventListener("pointercancel", this.endPress);
		},
		hold(p) {
			clearTimeout(p.timer);
			p.held = true;
			// under the row rather than under the finger, which would cover its first entry
			const row = p.id == null ? null : this.$el.querySelector('[data-id="' + CSS.escape(p.id) + '"]');
			this.openMenu(p.id, null, {x: p.x, y: row == null ? p.y : row.getBoundingClientRect().bottom}, true);
		},
		travel(e) {
			const p = this.pressed;
			if (p == null || e.pointerId != p.pointer)
				return;
			// a mouse let go where the page wasn't told, over another window, moves no row
			if (! p.touch && e.buttons == 0) {
				this.endPress();
				return;
			}
			if (this.drag != null) {
				this.drag.y = e.clientY;
				this.dragTo();
				return;
			}
			if (Math.abs(e.clientX - p.x) <= SLOP && Math.abs(e.clientY - p.y) <= SLOP)
				return;
			if (p.touch && ! p.held)
				this.endPress();
			else if (p.id != null)
				this.startDrag(p, e.clientY);
		},
		/* Once a finger holds or moves a row, the list must not scroll under it; and when it lifts,
		   the mouse events and the click a browser makes of a touch must not follow: the mousedown
		   would take the focus from the menu, the click would open the row. */
		holdStill(e) {
			const p = this.pressed;
			if (((p != null && (p.held || this.drag != null)) || (this.swallow != null && Date.now() < this.swallow)) && e.cancelable)
				e.preventDefault();
		},
		release() {
			const p = this.pressed;
			if (p == null)
				return;
			const dropped = this.drag;
			// the click that ends a move or a hold is not a click on the row, nor is a slow one whose press closed the menu
			if (dropped != null || p.held || this.swallow != null)
				this.swallow = Date.now() + 400;
			this.endPress();
			if (dropped != null && dropped.to != dropped.from) {
				const ids = this.items.map(item => item.id);
				const id = ids.splice(dropped.from, 1)[0];
				this.changeSidebar({move: id, before: dropped.to < ids.length ? ids[dropped.to] : null});
			}
		},
		endPress() {
			const p = this.pressed;
			if (p != null)
				clearTimeout(p.timer);
			this.pressed = null;
			this.drag = null;
			cancelAnimationFrame(this.scrolling);
			window.removeEventListener("pointermove", this.travel);
			window.removeEventListener("pointerup", this.release);
			window.removeEventListener("pointercancel", this.endPress);
			window.removeEventListener("keydown", this.dragKey, true);
			// the finger has lifted, or the phone took the touch away
			if (p != null && p.held)
				this.focusEntry(0);
		},
		// only a click the browser makes of a press: Enter on a menu's entry clicks it too
		swallowClick(e) {
			if (e.isTrusted && this.swallow != null && Date.now() < this.swallow) {
				e.stopPropagation();
				e.preventDefault();
			}
			this.swallow = null;
		},
		startDrag(p, y) {
			this.menu = null;
			const list = this.$refs.list, rows = Array.from(list.querySelectorAll(".menu-item[data-id]"));
			const from = rows.findIndex(row => row.dataset.id == p.id);
			if (from < 0 || rows.length < 2)
				return;
			this.drag = {from: from, to: from, count: rows.length, height: rows[from].getBoundingClientRect().height,
				startY: p.y, y: y, startScroll: list.scrollTop, dy: 0};
			window.addEventListener("keydown", this.dragKey, true);
			this.dragTo();
		},
		// the row follows the pointer, the rows it passes step aside, and near an end the list scrolls
		dragTo() {
			const d = this.drag, list = this.$refs.list;
			if (d == null)
				return;
			const box = list.getBoundingClientRect();
			const edge = d.y < box.top + EDGE ? -6 : d.y > box.bottom - EDGE ? 6 : 0;
			cancelAnimationFrame(this.scrolling);
			if (edge != 0) {
				const before = list.scrollTop;
				list.scrollTop = before + edge;
				if (list.scrollTop != before)
					this.scrolling = requestAnimationFrame(this.dragTo);
			}
			const dy = d.y - d.startY + list.scrollTop - d.startScroll;
			d.dy = Math.max(- d.from * d.height, Math.min((d.count - 1 - d.from) * d.height, dy));
			d.to = d.from + Math.round(d.dy / d.height);
		},
		dragKey(e) {
			if (e.key != "Escape")
				return;
			e.preventDefault();
			e.stopPropagation();
			// the press goes on with no row to move, so that the click it ends in opens nothing, however late
			this.pressed.id = null;
			this.pressed.held = true;
			this.drag = null;
			cancelAnimationFrame(this.scrolling);
			window.removeEventListener("keydown", this.dragKey, true);
		},
		shift(i) {
			const d = this.drag;
			if (d == null)
				return null;
			if (i == d.from)
				return {transform: "translateY(" + d.dy + "px)"};
			if (i > d.from && i <= d.to)
				return {transform: "translateY(" + (- d.height) + "px)"};
			if (i < d.from && i >= d.to)
				return {transform: "translateY(" + d.height + "px)"};
			return null;
		},
	},
};
</script>

<style>
.app-navigation {
	position: fixed;
	top: var(--pg-banner-height, 0px);
	left: 0;
	z-index: 300;

	display: flex;
	flex-direction: column;
	height: calc(100% - var(--pg-banner-height, 0px));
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
	   only up and down, or the rows, wider than the rail while it opens, show a sideways bar */
	.app-navigation .nav-list {
		overflow-y: auto;
		overflow-x: hidden;
	}
}

@media (max-width: 1024px) {
	/* a panel beside the view, not a sheet in place of it: as wide as its own content,
	   and the same shape open or closed, so closing is a fade with nothing moving */
	.app-navigation,
	.app-navigation.expanded {
		width: max-content;
		/* the crest and the theme button beside it: until the storage figures are known nothing else is that wide */
		min-width: 216px;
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

/* a press on a row is a move or a hold, never a selection of its label or the phone's own callout */
.app-navigation {
	-webkit-user-select: none;
	user-select: none;
	-webkit-touch-callout: none;
}

.app-navigation .nav-list--waiting .menu-item {
	visibility: hidden;
}

.app-navigation .menu-item--dragged {
	z-index: 2;
	color: var(--color);
	background: var(--bg);
	border-radius: var(--radius-control);
	box-shadow: var(--pg-shadow-dialog);
	cursor: grabbing;
}

/* a row that is moved places its own fixed label, and the list would scroll to reach it;
   under an open menu the label of the row pointed at would show past the menu's edge */
.app-navigation .nav-list--moving .menu__tooltip,
.app-navigation .nav-list--menu .menu__tooltip {
	display: none;
}

.app-navigation .menu-item--menu {
	color: var(--color-hover);
	background: var(--bg-2-hover);
}

@media (prefers-reduced-motion: no-preference) {
	.app-navigation .menu-item--shifted {
		transition: transform 0.15s ease;
	}
}

/* over the rail and the panel, placed where it was asked for */
.app-navigation .nav-menu {
	position: fixed;
	z-index: 310;
	/* its entries say how wide, not the room left beside the place it was asked for */
	width: max-content;
	min-width: 200px;
	max-width: calc(100vw - 16px);
	overscroll-behavior: contain;
}

.app-navigation .nav-menu:focus {
	outline: none;
}

.app-navigation .nav-menu li[aria-disabled="true"] {
	color: var(--pg-muted);
	cursor: default;
}

.app-navigation .nav-menu li[aria-disabled="true"]:hover {
	background-color: transparent;
}
</style>
