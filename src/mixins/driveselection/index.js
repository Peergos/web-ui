// Picking files in the drive as other file managers do: a box drawn with the mouse, clicks with Ctrl or Shift,
// the keyboard and a right click. What is picked is the drive's own selectedFiles, while it says picking.
const FILE = ".grid-card, .table__item";
const isMac = /^(Mac|iP)/.test(navigator.platform);
// on a Mac it is Cmd, where Ctrl and a click is a right click
const withCtrl = event => isMac ? event.metaKey : event.ctrlKey;
// the letter on the key, also where the keyboard is set to another alphabet
const letterOf = event => (/^[\x20-\x7e]$/.test(event.key) ? event.key : event.code.replace("Key", "")).toLowerCase();

module.exports = {
	data() {
		return {
			// the file a range starts at, and what was picked before that range
			rangeStart: null,
			pickedBefore: [],
			// While a box is drawn the selection bar stays up or down as it was: it moves the files under the pointer.
			barWhileBoxing: null,
			// the last press drew a box, so the click it ends in clears nothing
			boxDrawn: false,
		};
	},

	computed: {
		// a set, as looking each of thousands of files up in a list of thousands takes seconds
		marked() {
			return new Set(this.picking ? this.selectedFiles : []);
		},
	},

	created() {
		// on its way down, while a menu that the key closes is still open
		document.addEventListener("keydown", this.onKey, true);
	},

	beforeUnmount() {
		document.removeEventListener("keydown", this.onKey, true);
		if (this.stopBox != null)
			this.stopBox();
	},

	methods: {
		// the tiles or rows, in the order of sortedFiles
		fileElements() {
			return Array.from(document.getElementById("dnd").querySelectorAll(FILE));
		},

		fileAt(element) {
			return this.sortedFiles[this.fileElements().indexOf(element.closest(FILE))];
		},

		startRange(file) {
			this.rangeStart = file;
			this.pickedBefore = this.picking ? this.selectedFiles.slice() : [];
		},

		// From where the range starts to this file, either way, in place of the range picked before it
		pickRange(file) {
			if (! this.picking)
				this.pickedBefore = [];
			const files = this.sortedFiles, before = new Set(this.pickedBefore);
			const ends = [Math.max(0, files.indexOf(this.rangeStart)), files.indexOf(file)].sort((a, b) => a - b);
			this.pickFromList(files.filter((f, i) => before.has(f) || (i >= ends[0] && i <= ends[1])));
		},

		// Ahead of what a click means to the tile, the row or the control in it that it lands on
		onFileClick(event) {
			const file = this.fileAt(event.target);
			if (file == null || this.menuAtPress || event.target.closest(".card__menu, .table__menu, input") != null)
				return;
			if (event.shiftKey)
				this.pickRange(file);
			else if (withCtrl(event))
				this.toggleSelection(file);
			else if (! event.ctrlKey)
				return this.startRange(file);
			event.preventDefault();
			event.stopPropagation();
		},

		// the file's own menu, or for one of several that are picked, what can be done with them all
		onContextMenu(event) {
			const file = this.fileAt(event.target);
			// a finger's press and hold picks
			if (file == null || this.isTouch(event))
				return;
			event.preventDefault();
			const x = event.clientX, y = event.clientY;
			if (this.isMarked(file) && this.selectedFiles.length > 1)
				return this.$refs.selectionBar.openAt(x, y);
			const element = event.target.closest(FILE);
			this.$store.commit("SET_DRIVE_MENU_TARGET", {
				getBoundingClientRect: () => ({left: x, top: y}),
				isConnected: true,
				focus: options => element.focus(options),
			});
			this.openMenu(file);
		},

		isEmptySpace(element) {
			return element.closest(FILE + ", thead, .drive-menu, .app-dropdown, button, input, label, a") == null;
		},

		// A press on the empty space between the files that travels draws a box, and picks the files it touches
		onPress(event) {
			if (this.stopBox != null)
				this.stopBox();
			this.boxDrawn = false;
			// a press here unmarks no text by itself, and Ctrl+C would copy that in place of the files
			window.getSelection().removeAllRanges();
			if (event.button != 0 || ! this.isGrid || ! this.isEmptySpace(event.target))
				return;
			const box = this.$refs.box;
			const before = this.picking ? this.selectedFiles.slice() : [];
			const kept = event.shiftKey || withCtrl(event) ? before : [];
			// where it starts stays put on the page while that scrolls
			const startX = event.pageX, startY = event.pageY;
			let x = event.clientX, y = event.clientY, frame = null;

			const draw = () => {
				// the page follows a pointer at its top or bottom
				window.scrollBy(0, (Math.min(0, y - 80) + Math.max(0, y - window.innerHeight + 40)) / 4);
				const left = Math.min(x, startX - window.scrollX), right = Math.max(x, startX - window.scrollX);
				const top = Math.min(y, startY - window.scrollY), bottom = Math.max(y, startY - window.scrollY);
				Object.assign(box.style, {left: left + "px", top: top + "px", width: right - left + "px", height: bottom - top + "px"});
				const files = this.sortedFiles, touched = new Set(kept);
				this.fileElements().forEach((element, i) => {
					const r = element.getBoundingClientRect();
					if (r.left < right && r.right > left && r.top < bottom && r.bottom > top)
						touched.add(files[i]);
				});
				const picked = files.filter(f => touched.has(f));
				if (picked.length != this.marked.size || picked.some(f => ! this.marked.has(f)))
					this.pickFromList(picked);
			};
			const drawOn = () => {
				draw();
				frame = requestAnimationFrame(drawOn);
			};
			const move = e => {
				x = e.clientX;
				y = e.clientY;
				if (e.buttons == 0)
					this.stopBox(); // let go where no page saw it
				else if (frame == null && Math.hypot(e.pageX - startX, e.pageY - startY) > 4) {
					this.barWhileBoxing = this.selectionBarShown;
					this.boxDrawn = true;
					box.hidden = false;
					drawOn();
				}
			};
			const up = () => this.stopBox();
			window.addEventListener("mousemove", move);
			window.addEventListener("mouseup", up);
			this.stopBox = undo => {
				window.removeEventListener("mousemove", move);
				window.removeEventListener("mouseup", up);
				this.stopBox = null;
				if (frame == null)
					return;
				cancelAnimationFrame(frame);
				if (undo)
					this.pickFromList(before);
				else
					draw();
				box.hidden = true;
				this.barWhileBoxing = null;
				this.startRange(this.selectedFiles.find(f => ! before.includes(f)) || this.rangeStart);
			};
		},

		onKey(event) {
			if (this.stopBox != null)
				return event.key == "Escape" ? this.stopBox(true) : null;
			// a key for a field, or for a dialog, viewer or menu over the drive
			if (this.showSpinner || this.opening || event.target.closest("input:not([type=checkbox]), textarea, [contenteditable]") != null
					|| document.querySelector("[aria-modal=true], .pg-dialog__mask, .pg-menu") != null)
				return;
			const action = this.keyAction(event);
			if (action == null)
				return;
			event.preventDefault();
			window.getSelection().removeAllRanges();
			// of the keys that are held, only the arrows go on
			if (! event.repeat || event.key.startsWith("Arrow"))
				action();
		},

		keyAction(event) {
			const elements = this.fileElements(), files = this.sortedFiles;
			const at = elements.indexOf(event.target.closest(FILE));
			const shift = event.shiftKey, plain = ! event.ctrlKey && ! event.altKey && ! event.metaKey;

			const to = plain && (at >= 0 || event.target === document.body) ? this.keyTarget(event.key, at, elements) : -1;
			if (to >= 0)
				return () => {
					elements[to].focus();
					if (shift && at >= 0 && ! this.isMarked(files[at]))
						this.startRange(files[at]);
					if (shift)
						this.pickRange(files[to]);
					else
						this.startRange(files[to]);
				};
			// on the file, or on its box in the list
			if (event.key == " " && plain && at >= 0 && event.target.closest("button") == null)
				return () => shift ? this.pickRange(files[at]) : this.toggleSelection(files[at]);
			if (event.key == "ArrowUp" && ! shift && (isMac ? event.metaKey : event.altKey))
				return () => event.repeat || this.goUp();
			if (shift)
				return null;

			const writable = this.isWritable || this.canEditArchive;
			if (event.key == "Escape" && this.picking)
				return () => this.selectedFiles = [];
			// Delete moves what is picked to the trash, and where there is none asks to delete it, as the selection bar offers
			if (event.key == "Delete" && plain && this.picking && writable)
				return () => this.canTrashHere ? this.trashFilesMultiSelect() : this.deleteFilesMultiSelect();

			// what is picked, or else the file the keyboard is on
			const wanted = this.picking ? this.selectedFiles.slice() : files.slice(at, at + 1);
			if (event.key == "F2" && plain && wanted.length == 1 && writable)
				return () => {
					this.pickFromList(wanted);
					this.rename();
				};
			if (! withCtrl(event) || event.altKey)
				return null;
			const letter = letterOf(event);
			if (letter == "a")
				return () => this.pickFromList(this.files.slice());
			if (letter == "v" && writable)
				return () => this.pasteHere();
			if (letter == "x" && wanted.length > 0 && this.isWritable)
				return () => this.toClipboard(wanted, this.cut, this.cutMultiSelect);
			// With text marked it is the text that is copied. Safari marks line breaks on a click with Shift.
			if (letter == "c" && this.isLoggedIn && this.path.length > 0 && String(window.getSelection()).trim() == ""
					&& (this.archive == null ? wanted.length > 0 : wanted.length == 1))
				return () => this.toClipboard(wanted, this.copy, this.copyMultiSelect);
			return null;
		},

		// The file an arrow, Home or End goes to, or -1. The arrows keep to the rows and columns there are.
		keyTarget(key, at, elements) {
			const last = elements.length - 1;
			if (key == "Home" && last >= 0)
				return 0;
			if (key == "End")
				return last;
			const wraps = elements.findIndex(e => e.offsetTop > elements[0].offsetTop);
			const columns = wraps < 0 ? elements.length : wraps;
			const step = {ArrowDown: columns, ArrowUp: -columns, ArrowRight: this.isGrid ? 1 : 0, ArrowLeft: this.isGrid ? -1 : 0}[key];
			if (! step)
				return -1;
			// from nowhere, to the file last clicked or picked, or else the first
			if (at < 0)
				return Math.min(last, Math.max(0, this.sortedFiles.indexOf(this.rangeStart)));
			if (at + step > last)
				// down from above the gap in the last row
				return at - at % columns + columns <= last ? last : at;
			return at + step < 0 ? at : at + step;
		},

		// a copy or cut with a key leaves the files picked
		toClipboard(files, one, several) {
			this.pickFromList(files);
			if (files.length > 1)
				return several();
			one();
			this.pickFromList(files);
		},

		// into the folder shown, whatever is picked in it
		pasteHere() {
			const picked = this.selectedFiles;
			this.selectedFiles = [];
			const clipboard = this.isPasteToFolderMultiSelectAvailable(this.currentDir) ? this.clipboardMultiSelect : this.clipboard;
			// what was cut here is here already
			if (this.isPasteOptionAvailable && ! (clipboard.op == "cut" && clipboard.path == this.getPath))
				this.pasteToFolder();
			else
				this.selectedFiles = picked;
		},

		// as the path in the header, which goes no higher than the contents of an app's folder
		goUp() {
			const top = this.path.length > 2 && this.path[1] == ".apps" ? 4 : 0;
			if (this.path.length > top)
				this.goBackToLevel(this.path.length - 1);
		},
	},
};
