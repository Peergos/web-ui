<template>
	<div class="slideshow-wrapper gallery-picture" :class="{'gallery-picture--still': ! pageZoomed}"
		@wheel="wheel" @dragstart="(scale > 0 || pointers.size > 0) && $event.preventDefault()"
		@pointerdown="press" @pointermove="move" @pointerup="release" @pointercancel="release"
		@gesturestart="gesture" @gesturechange="gesture">
		<div v-if="problem != null" class="gallery-picture__problem" role="alert">
			<img v-if="thumbnail" class="gallery-picture__preview" :src="thumbnail" alt="">
			<p>{{ translate(problem) }}</p>
			<button v-if="problem === 'GALLERY.LOAD.ERROR'" type="button" class="pg-btn pg-btn--primary" @click="$emit('retry')">{{ translate("GALLERY.RETRY") }}</button>
			<button v-else-if="canDownload" type="button" class="pg-btn pg-btn--primary" @click="$emit('download')">{{ translate("DRIVE.DOWNLOAD") }}</button>
		</div>
		<img v-else-if="url != null" ref="img" class="image-display" :src="url" :alt="name"
			@load="zoomBy(1)" @error="$emit('unshowable')" @click="click">
	</div>
</template>

<script>
const i18n = require("../../i18n/index.js");

// how far a press may stray and still be a click, and how far a finger goes to change the picture
const STILL = 5, SWIPE = 50;

/** The picture on show in the gallery. All of it shows at first: the wheel, a pinch and zoomBy() zoom it in
 *  steps, and a click shows its full size where it was clicked. Zoomed, the mouse or a finger moves it; fitted,
 *  a finger swipes to the next one or back. A picture that can't be shown or read says so in its place. */
module.exports = {
	mixins: [i18n],
	emits: ["zoom", "swipe", "unshowable", "retry", "download"],
	props: ["url", "name", "problem", "thumbnail", "canDownload", "hasPrevious", "hasNext"],
	data() {
		return {
			// the browser has zoomed the page itself, and only its own pinch can bring it back
			pageZoomed: false,
		};
	},
	created() {
		// pixels of the screen to one of the picture's, 0 while it is fitted
		this.scale = 0;
		// what is pressing on it, a mouse or fingers, by pointer id; and where that went of late
		this.pointers = new Map();
		this.trail = [];
	},
	mounted() {
		this.pageResized();
		window.addEventListener("resize", this.resized);
		window.visualViewport.addEventListener("resize", this.pageResized);
	},
	beforeUnmount() {
		window.removeEventListener("resize", this.resized);
		window.visualViewport.removeEventListener("resize", this.pageResized);
	},
	methods: {
		pageResized() {
			this.pageZoomed = window.visualViewport.scale > 1.01;
		},
		resized() {
			this.zoomBy(1);
		},
		isLoaded() {
			return this.$refs.img != null && this.$refs.img.complete;
		},
		size() {
			// an svg need not have a size of its own: it has the one it is fitted to, then
			const frame = this.$el, img = this.$refs.img;
			const width = img.naturalWidth || frame.offsetWidth, height = img.naturalHeight || frame.offsetHeight;
			return {width, height, fit: Math.min(frame.offsetWidth / width, frame.offsetHeight / height)};
		},
		middle() {
			const box = this.$el.getBoundingClientRect();
			return {x: box.left + box.width / 2, y: box.top + box.height / 2};
		},

		/** The pixel of the picture at a place on the screen, or the nearest to it. */
		pixelAt(at) {
			const {width, height, fit} = this.size(), box = this.$refs.img.getBoundingClientRect();
			const scale = this.scale || fit;
			const along = (from, room, pixels) => Math.max(0, Math.min(pixels, (from - (room - pixels * scale) / 2) / scale));
			return {x: along(at.x - box.left, box.width, width), y: along(at.y - box.top, box.height, height)};
		},

		/** Draws the picture at a scale, with one pixel of it held at a place on the screen as far as its edges allow. */
		draw(scale, pixel, at) {
			const frame = this.$el, img = this.$refs.img, {width, height, fit} = this.size();
			const most = 4 * Math.max(1, fit);
			const zoomed = scale > fit * 1.001;
			this.scale = zoomed ? Math.min(scale, most) : 0;
			img.className = zoomed ? "image-display-zoomed" : "image-display";
			img.style.width = zoomed ? width * this.scale + "px" : "";
			img.style.height = zoomed ? height * this.scale + "px" : "";
			img.style.cursor = zoomed ? "grab" : fit < 1 ? "zoom-in" : "";
			frame.style.overflow = zoomed ? "auto" : "";
			if (zoomed) {
				const box = img.getBoundingClientRect();
				frame.scrollLeft += box.left + pixel.x * this.scale - at.x;
				frame.scrollTop += box.top + pixel.y * this.scale - at.y;
			}
			this.$emit("zoom", {canZoomIn: (this.scale || fit) < most, canZoomOut: zoomed});
		},

		/** Zooms by a factor, round the middle; 0 fits the picture again. */
		zoomBy(factor) {
			if (this.isLoaded())
				this.draw((this.scale || this.size().fit) * factor, this.pixelAt(this.middle()), this.middle());
		},

		click(e) {
			if (this.moved)
				return;
			if (this.scale > 0)
				this.zoomBy(0);
			else if (this.size().fit < 1) // its full size, with what was clicked in the middle
				this.draw(1, this.pixelAt({x: e.clientX, y: e.clientY}), this.middle());
		},

		wheel(e) {
			// one that goes sideways scrolls, which a zoomed picture does by itself
			if (Math.abs(e.deltaX) > Math.abs(e.deltaY) || ! this.isLoaded())
				return;
			e.preventDefault();
			// turns that follow each other in one place all zoom to what the first was on: centring a side
			// that is shorter than the stage takes it from under the pointer for a while
			const {clientX: x, clientY: y, timeStamp: time} = e, last = this.aim;
			const goesOn = last != null && last.x === x && last.y === y && time - last.time < 500;
			this.aim = {x, y, time, pixel: goesOn ? last.pixel : this.pixelAt({x, y})};
			// a trackpad's pinch comes as a wheel with ctrl held, and turns it much less
			const steps = Math.max(-.5, Math.min(.5, e.deltaY * (e.ctrlKey ? .02 : .002)));
			this.draw((this.scale || this.size().fit) * Math.pow(2, -steps), this.aim.pixel, this.aim);
		},

		/** A trackpad's pinch in Safari on a Mac, which has events of its own. */
		gesture(e) {
			// one that starts on a zoomed page stays the page's
			if (e.type === "gesturestart")
				this.pinch = this.pageZoomed ? null : {};
			if (this.pinch == null)
				return;
			e.preventDefault();
			if (this.pointers.size > 0 || ! this.isLoaded())
				return;
			const at = {x: e.clientX, y: e.clientY};
			if (this.pinch.pixel == null)
				this.pinch = {scale: (this.scale || this.size().fit) / e.scale, pixel: this.pixelAt(at)};
			this.draw(this.pinch.scale * e.scale, this.pinch.pixel, at);
		},

		press(e) {
			if (this.pointers.size === 0)
				this.moved = false;
			// the frame's scroll bars are the browser's, and so is dragging a fitted picture out with the mouse
			if (this.pageZoomed || e.target.closest("button") != null
					|| e.pointerType === "mouse" && (e.button !== 0 || this.scale === 0 || e.target !== this.$refs.img))
				return;
			e.target.setPointerCapture(e.pointerId);
			this.pointers.set(e.pointerId, {x: e.clientX, y: e.clientY});
			this.hold();
		},

		// where the first two are: the middle between them, and how far apart
		where() {
			const [a, b = a] = this.pointers.values();
			return {x: (a.x + b.x) / 2, y: (a.y + b.y) / 2, apart: Math.hypot(a.x - b.x, a.y - b.y)};
		},

		// what is pressed is taken hold of as it is now, whenever a finger comes or goes
		hold() {
			const at = this.where();
			this.slide(0);
			this.trail = [];
			this.swiping = this.pointers.size === 1 && this.scale === 0 && ! this.moved;
			this.grip = {at, scale: this.scale};
			if (this.isLoaded()) {
				this.grip.scale = this.scale || this.size().fit;
				this.grip.pixel = this.pixelAt(at);
			}
		},

		move(e) {
			if (! this.pointers.has(e.pointerId))
				return;
			this.pointers.set(e.pointerId, {x: e.clientX, y: e.clientY});
			const from = this.grip.at, at = this.where();
			const dx = at.x - from.x, dy = at.y - from.y;
			if (! this.moved) {
				if (from.apart === 0 && Math.hypot(dx, dy) < STILL)
					return;
				this.moved = true;
				this.swiping = this.swiping && Math.abs(dx) > Math.abs(dy);
			}
			this.trail = this.trail.filter(p => e.timeStamp - p.time < 100).concat({x: at.x, y: at.y, time: e.timeStamp});
			if (this.swiping)
				this.slide(dx);
			else if (this.isLoaded() && (from.apart > 0 || this.scale > 0))
				this.draw(this.grip.scale * (from.apart > 0 ? at.apart / from.apart : 1), this.grip.pixel, at);
		},

		release(e) {
			if (! this.pointers.delete(e.pointerId))
				return;
			if (this.pointers.size > 0) {
				this.hold();
				return;
			}
			const recent = this.trail.filter(p => e.timeStamp - p.time < 100);
			const first = recent[0], last = recent[recent.length - 1], time = recent.length > 1 ? last.time - first.time : 0;
			const speed = time > 0 ? {x: (last.x - first.x) / time, y: (last.y - first.y) / time} : {x: 0, y: 0};
			if (this.swiping) {
				const dx = e.clientX - this.grip.at.x, far = Math.abs(dx) > SWIPE || Math.abs(speed.x) > .4 && speed.x * dx > 0;
				if (this.moved && far && e.type === "pointerup" && (dx < 0 ? this.hasNext : this.hasPrevious))
					this.$emit("swipe", dx < 0);
				else
					this.slide(0);
			} else if (e.pointerType !== "mouse" && e.type === "pointerup" && this.scale > 0)
				this.glide(speed);
		},

		/** Has the picture follow a finger that swipes. Where there is no other to go to, it gives a little. */
		slide(dx) {
			const shown = this.$el.firstElementChild;
			if (shown == null)
				return;
			const give = (dx < 0 ? this.hasNext : this.hasPrevious) ? 1 : .25;
			shown.style.transition = dx === 0 ? "transform .15s" : "";
			shown.style.transform = dx === 0 ? "" : "translateX(" + dx * give + "px)";
		},

		/** Lets a zoomed picture run on for a moment after the finger, as a page does. */
		glide(speed) {
			let {x, y} = speed, before = performance.now();
			const step = now => {
				if (this.pointers.size > 0 || this.scale === 0 || Math.hypot(x, y) < .03)
					return;
				const time = now - before;
				before = now;
				this.$el.scrollLeft -= x * time;
				this.$el.scrollTop -= y * time;
				const slower = Math.pow(.996, time);
				x *= slower;
				y *= slower;
				requestAnimationFrame(step);
			};
			requestAnimationFrame(step);
		},
	},
};
</script>

<style>
.gallery-picture {
	display: flex;
	color-scheme: dark; /* its scroll bars too */
	-webkit-user-select: none;
	user-select: none;
}
/* its fingers are read here, not by the browser, which would zoom the whole page and its buttons away */
.gallery-picture--still {
	touch-action: none;
}
.image-display {
	object-fit: contain;
	width: 100%;
	height: 100%;
	z-index: 20;
}
/* sized by the zoom. The margins centre a side shorter than the stage, and are nothing on a longer one */
.image-display-zoomed {
	display: block;
	flex: none;
	margin: auto;
	max-width: none;
	max-height: none;
	z-index: 20;
}
.gallery-picture__problem {
	display: flex;
	flex-direction: column;
	align-items: center;
	justify-content: center;
	gap: 16px;
	flex: 1 1 auto;
	min-width: 0;
	padding: 16px;
	text-align: center;
}
.gallery-picture__problem p {
	margin: 0;
	font-size: 15px;
}
.gallery-picture__preview {
	min-height: 0;
	max-width: 100%;
	border-radius: var(--radius-control);
}
.gallery-picture__problem .pg-btn {
	flex: none;
}

/* the next picture comes in from the side it was swiped from */
@media (prefers-reduced-motion: no-preference) {
	.gallery-picture--next,
	.gallery-picture--previous {
		animation: gallery-picture-in .18s ease-out;
	}
	.gallery-picture--previous {
		--from: -30%;
	}
	@keyframes gallery-picture-in {
		from {
			opacity: 0;
			transform: translateX(var(--from, 30%));
		}
	}
}
</style>
