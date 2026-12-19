<template>
	<transition name="drop">
		<nav
			class="drive-menu pg-menu"
			:class="{'mobile' : isMobile}"
			tabindex="-1"
			@focus="arrive"
			@focusout="leave"
			@keydown="keydown"
			@keyup.capture="keyup"
			:style="menuPosition"
		>
			<ul role="menu">
				<slot />
			</ul>
		</nav>
	</transition>
</template>

<script>
module.exports = {
	data() {
		return {
			menuHeight: 0,
			// a key pressed down in here: the Enter that opened the menu comes up in it
			pressed: false,
		}
	},
	mounted() {
		this.measure()
		this.markItems()
	},
	updated() {
		this.measure()
		this.markItems()
		// entries that arrive late (offline access) can come before the one focused
		if (! this.pressed && this.$el.contains(document.activeElement))
			this.focusItem(0)
	},
	beforeUnmount() {
		// used from the keyboard, focus goes back to the button that opened the menu
		const opener = this.driveMenuTarget
		if (this.pressed && this.$el.contains(document.activeElement) && opener != null && opener.isConnected)
			opener.focus({preventScroll: true})
	},
	methods: {
		// the WAI-ARIA menu pattern: the entries are reached with the arrow keys, not Tab
		items() {
			return Array.from(this.$el.querySelectorAll('li:not(.divider)'))
		},
		markItems() {
			for (const li of this.items()) {
				li.setAttribute('role', 'menuitem')
				li.tabIndex = -1
			}
		},
		focusItem(index) {
			const items = this.items()
			if (items.length > 0)
				items[(index + items.length) % items.length].focus()
		},
		// focus put on the menu as it opens goes on to its first entry
		arrive(e) {
			if (! this.$el.contains(e.relatedTarget))
				this.focusItem(0)
		},
		keydown(e) {
			// a held Enter on the menu button repeats into the menu
			if (! e.repeat)
				this.pressed = true
			const at = this.items().indexOf(document.activeElement)
			if (e.key == 'ArrowDown') this.focusItem(at + 1)
			else if (e.key == 'ArrowUp') this.focusItem(at < 0 ? -1 : at - 1)
			else if (e.key == 'Home') this.focusItem(0)
			else if (e.key == 'End') this.focusItem(-1)
			// both close the menu, and focus goes back to its button
			else if (e.key == 'Escape' || e.key == 'Tab') this.$emit('closeMenu')
			else if (e.key != ' ') return
			e.preventDefault()
		},
		keyup(e) {
			if (! this.pressed) {
				e.stopPropagation()
				return
			}
			// the entries answer Enter themselves
			if (e.key == ' ' && this.items().includes(e.target))
				e.target.click()
		},
		leave(e) {
			if (! this.$el.contains(e.relatedTarget))
				this.$emit('closeMenu')
		},
		// the height is only known once rendered, and items come and go with the selection
		measure() {
			const height = this.$el.offsetHeight
			if (height != this.menuHeight)
				this.menuHeight = height
		}
	},
	computed: {
		...Vuex.mapState([
			'driveMenuTarget',
			'windowWidth'
		]),
		isMobile(){
			return this.windowWidth < 1024
		},
		menuPosition(){
			if(!this.isMobile){

				const target = this.driveMenuTarget.getBoundingClientRect();

				let maxWidth = this.windowWidth - 290;
				let xPos = target.left
				let yPos = target.top + window.scrollY

				if(xPos >maxWidth){
					xPos = maxWidth
				}
				const margin = 8
				const maxBottom = window.scrollY + window.innerHeight - margin
				if (yPos + this.menuHeight > maxBottom) {
					yPos = Math.max(window.scrollY + margin, maxBottom - this.menuHeight)
				}
				return `left: ${xPos}px; top: ${yPos}px;`
			}
		}

	}
}
</script>

<style>
/* The surface is .pg-menu in 2_status-cards.css. What is particular to this menu
   is where it sits: placed against the button that opened it on a desktop, and a
   sheet across the bottom of the screen on a phone. */
.drive-menu {
	display: block;
	position: absolute;
	z-index: 100;
	width: 250px;
	max-height: calc(100vh - 16px);
	overflow-y: auto;
}

.drive-menu li:focus-visible {
	outline: 2px solid var(--green-500);
	outline-offset: -2px;
	background-color: var(--pg-surface-2);
}

.drive-menu.mobile {
	position: sticky;
	bottom: 0;
	width: 100%;
	max-height: 60vh;
	padding: 8px 8px 12px;
	border: 0;
	border-top: 1px solid var(--border-color);
	border-radius: var(--radius-container) var(--radius-container) 0 0;
	box-shadow: var(--pg-shadow-sheet);
}

/* a finger needs more than a mouse, as .pg-btn already allows for. The rule that
   draws a divider as a line is no taller than a line, so it stays out of this */
.drive-menu.mobile li:not(.divider) {
	min-height: 48px;
	padding: 12px 16px;
	font-size: 15px;
}
</style>
