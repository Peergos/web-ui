<template>
	<div class="pg-gallery__mask" @click="close">
		<section class="pg-gallery" role="dialog" aria-modal="true" :aria-label="currentName.length > 0 ? currentName : 'Gallery'" @click.stop>
			<header class="pg-gallery__bar">
				<template v-if="! hideGalleryTitle && currentName.length > 0">
					<span v-if="showableFiles.length > 1" class="pg-gallery__count">{{ fileIndex + 1 }} / {{ showableFiles.length }}</span>
					<h2 class="pg-gallery__title">{{ currentName }}</h2>
				</template>
				<span v-else class="pg-gallery__spacer"></span>
				<template v-if="isImage(currentFile) && problem == null">
					<button type="button" class="pg-icon-btn pg-gallery__zoom" :aria-label="translate('GALLERY.ZOOM.OUT')" :title="translate('GALLERY.ZOOM.OUT')"
					        :disabled="! canZoomOut" @click="zoomBy(1 / 1.5)">
						<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8"/><path d="M21 21l-4.35-4.35M8 11h6"/></svg>
					</button>
					<button type="button" class="pg-icon-btn pg-gallery__zoom" :aria-label="translate('GALLERY.ZOOM.IN')" :title="translate('GALLERY.ZOOM.IN')"
					        :disabled="! canZoomIn" @click="zoomBy(1.5)">
						<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8"/><path d="M21 21l-4.35-4.35M8 11h6M11 8v6"/></svg>
					</button>
				</template>
				<div v-if="canDownload" class="pg-gallery__actions">
					<button v-if="canShowDetails" type="button" class="pg-icon-btn" :aria-label="translate('DRIVE.DETAILS')" :title="translate('DRIVE.DETAILS')" @click="$emit('details', currentFile)">
						<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="10"/><path d="M12 16v-4M12 8h.01"/></svg>
					</button>
					<button v-if="canShare" type="button" class="pg-icon-btn" :aria-label="translate('DRIVE.SHARE')" :title="translate('DRIVE.SHARE')" @click="$emit('share', currentFile)">
						<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="18" cy="5" r="3"/><circle cx="6" cy="12" r="3"/><circle cx="18" cy="19" r="3"/><path d="M8.6 13.5l6.8 4M15.4 6.5l-6.8 4"/></svg>
					</button>
					<button type="button" class="pg-icon-btn" :aria-label="translate('DRIVE.DOWNLOAD')" :title="translate('DRIVE.DOWNLOAD')" @click="$emit('download', currentFile)">
						<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><path d="M7 10l5 5 5-5"/><path d="M12 15V3"/></svg>
					</button>
				</div>
				<DialogClose @close="close"/>
			</header>
			<Spinner v-if="showSpinner"></Spinner>
            <Warning
                v-if="showWarning"
                v-on:hide-warning="hideWarning"
                :warning_message='warning_message'
                :warning_body="warning_body"
                :consumer_func="warning_consumer_func">
            </Warning>
            <div id="slideshow-container" class="pg-gallery__stage">
            	<!-- a video or audio goes in here; a picture, or word of what went wrong, is drawn in its place -->
            	<div v-show="problem == null" id="slideshow-wrapper-id" class="slideshow-wrapper">
            	</div>
            	<GalleryPicture v-if="isImage(currentFile) || problem != null" ref="picture" :key="currentName" :class="swiped"
            	                :url="url" :name="currentName" :problem="problem" :thumbnail="problem == null || currentFile == null ? '' : currentFile.getBase64Thumbnail()"
            	                :canDownload="canDownload" :hasPrevious="fileIndex > 0" :hasNext="fileIndex < showableFiles.length - 1"
            	                @zoom="z => { canZoomIn = z.canZoomIn; canZoomOut = z.canZoomOut; }" @swipe="swipe" @unshowable="problem = 'GALLERY.UNSHOWABLE'"
            	                @retry="update" @download="$emit('download', currentFile)"/>
            	<template v-if="showableFiles != null && showableFiles.length > 1">
            		<!-- the gallery does not wrap round: at either end the way on is shown, and closed -->
            		<button id="slideshow-prev" type="button" class="pg-gallery__arrow pg-gallery__arrow--prev" aria-label="Previous"
            		        :disabled="fileIndex === 0" @click="previous">
            			<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M15 18l-6-6 6-6"/></svg>
            		</button>
            		<button id="slideshow-next" type="button" class="pg-gallery__arrow pg-gallery__arrow--next" aria-label="Next"
            		        :disabled="fileIndex === showableFiles.length - 1" @click="next">
            			<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9 18l6-6-6-6"/></svg>
            		</button>
            	</template>
            </div>
		</section>
	</div>
</template>

<script>
const DialogClose = require("../dialog/DialogClose.vue");
const GalleryPicture = require("./GalleryPicture.vue");
const Spinner = require("../spinner/Spinner.vue");
const Warning = require('../Warning.vue');
const downloaderMixins = require("../../mixins/downloader/index.js");
const i18n = require("../../i18n/index.js");

module.exports = {
	components: {
	    DialogClose,
	    GalleryPicture,
    	Spinner,
	    Warning,
	},
	data() {
	    return {
		    showSpinner: false,
		    // the picture on show, as a blob url, or the name of the text to say in its place
		    url: null,
		    problem: null,
		    canZoomIn: false,
		    canZoomOut: false,
		    swiped: null,
		    fileIndex: 0,
            showWarning: false,
		    warning_message: "",
		    warning_body: "",
		    warning_consumer_func: () => {}
		};
	},
	// canDownload, canShare, canShowDetails: what the view it is in can do with a file, asked by an event of that name
	props: ["files", "initialFileName", "hideGalleryTitle", "canDownload", "canShare", "canShowDetails"],
	mixins: [downloaderMixins, i18n],
	computed: {
		...Vuex.mapState([
			'context',
		]),
		showableFiles() {
			if (this.files == null) return null;
			var that = this;
			return this.files.filter(function (file) {
				var is_image = that.isImage(file);
				var is_video = that.isVideo(file);
				var is_audio = that.isAudio(file);
				return is_image || is_video || is_audio;
			});
		},
        currentFile() {
            let showable = this.showableFiles;
            return showable == null ? null : showable[this.fileIndex];
        },
        currentName() {
            let file = this.currentFile;
            return file == null ? '' : file.getFileProperties().name;
        },
	},
	watch: {
		// an upload or a change of sharing has the folder listed again behind what is on show: stay with that
		showableFiles(files) {
			let index = files.findIndex(f => f.getFileProperties().name == this.showing);
			if (index >= 0)
				this.fileIndex = index;
			else if (files.length == 0)
				this.close();
			else {
				this.fileIndex = Math.min(this.fileIndex, files.length - 1);
				this.update();
			}
		}
	},
	created() {
	    // files read whole, by name: {url: the blob url once it is in, future: of that url}
	    this.reads = {};
	    var showable = this.showableFiles;
	    for (var i = 0; i < showable.length; i++) {
		    if (showable[i].getFileProperties().name == this.initialFileName) {
		        this.fileIndex = i;
		        break;
		    }
        }
	    this.showing = this.currentName;
	    console.log("Set initial gallery index to " + this.fileIndex);
	    window.addEventListener("keyup", this.keyup);
	    window.addEventListener("keydown", this.keydown);
	},
	mounted() {
        let that = this;
        if (this.showableFiles.length == 0) {
            return this.close();
        }
        let currentFile =  this.showableFiles[this.fileIndex];
        this.confirmView(currentFile, () => {
            that.showWarning = false;
            that.update();
        })
	},
	// however it goes - its x, Escape, or the browser's back button, which closes it without a
	// word to it - the keys and the streaming ping go with it
	beforeUnmount() {
	    window.removeEventListener("keyup", this.keyup);
	    window.removeEventListener("keydown", this.keydown);
	    this.releaseStream();
	    this.showing = null;
	    this.letGoExcept([]);
	},
	methods: {
		close() {
            this.showWarning = false;
		    this.$emit("hide-gallery");
		},
		// the reader keeps the chunks it has read, and the stream's message port outlives the
		// file, so let the reader go once the file is no longer shown
		releaseStream() {
			if (this.streamContext != null) {
				this.streamContext.released = true;
				this.streamContext.readerFuture = null;
			}
			this.streamContext = null;
		},

		hideWarning() {
            this.showWarning = false;
		},

		// a dialog over the gallery, its own warning or the drive's share, has the keys to itself
		isUnderDialog() {
			return document.querySelector(".pg-dialog") != null;
		},

		keyup(e) {
			if (this.isUnderDialog()) return;
			if (e.key === "ArrowLeft") this.previous();
			else if (e.key === "ArrowRight") this.next();
            else if (e.key === "ArrowUp") this.start();
            else if (e.key === "ArrowDown") this.end();
		},

		// as they go down, when a ctrl held with them says they are the browser's own zoom
		keydown(e) {
			if (e.ctrlKey || e.metaKey || e.altKey || this.isUnderDialog()) return;
			if (e.key === "+" || e.key === "=") this.zoomBy(1.5);
			else if (e.key === "-") this.zoomBy(1 / 1.5);
			else if (e.key === "0") this.zoomBy(0);
		},

		zoomBy(factor) {
			if (this.$refs.picture != null)
				this.$refs.picture.zoomBy(factor);
		},

		swipe(toNext) {
			if (toNext) this.next();
			else this.previous();
			this.swiped = toNext ? "gallery-picture--next" : "gallery-picture--previous";
		},

		start() {
		    if (this.fileIndex != 0) {
	    		this.fileIndex = 0;
    			this.update();
			}
		},

		end() {
			if (this.fileIndex != this.showableFiles.length - 1) {
                this.fileIndex = this.showableFiles.length - 1;
    			this.update();
            }
		},

		startPing(pingUrl, stream) {
			if (stream.released) return;
			this.sendPingRequest(pingUrl);
			setTimeout(() => this.startPing(pingUrl, stream), 5000);
		},
		sendPingRequest(url) {
            var req = new XMLHttpRequest();
            req.open('GET', url);
            req.onload = function() {
                if (!req.status == 200) {
                    console.log('sendPingRequest-status-!200. status:' + req.status);
                }
            };
            req.onerror = function(e) {
                console.log('sendPingRequest-onerror. error:' + e.toString());
            };
            req.send();
        },
		next() {
            if (this.fileIndex < this.showableFiles.length - 1) {
				this.fileIndex++;
			    this.update();
			}
		},

		previous() {
			if (this.fileIndex > 0) {
                this.fileIndex--;
    			this.update();
            }
		},
		confirmView(file, viewFn) {
			let size = this.getFileSize(file.getFileProperties());
			if (this.supportsVideoStreaming() || size < 50 * 1024 * 1024)
				return viewFn();
			let sizeMb = (size / 1024 / 1024) | 0;
			this.warning_message = 'Are you sure you want to view ' + file.getName() + " of size " + sizeMb + 'MiB?';
			if (this.detectFirefoxWritableSteams()) {
				this.warning_body = "Firefox has added support for streaming behind a feature flag. To enable streaming; open about:config, enable 'javascript.options.writable_streams' and then open a new tab";
			} else {
				this.warning_body = "We recommend Chrome for downloads of large files. Your browser doesn't support it and may crash or be very slow";
			}
			this.warning_consumer_func = viewFn;
			this.showWarning = true;
		},
        addMediaHandlers(mediaElement, file) {
            let that = this;
            // one it can't play, or that broke off
            mediaElement.onerror = () => {
                if (mediaElement.isConnected && that.problem == null)
                    that.problem = mediaElement.error.code === MediaError.MEDIA_ERR_NETWORK ? "GALLERY.LOAD.ERROR" : "GALLERY.UNSHOWABLE";
            };
            if ('mediaSession' in navigator) {
                let thumbnail = file.getBase64Thumbnail();
                navigator.mediaSession.metadata = new MediaMetadata({
                    title: file.getFileProperties().name,
                    artwork: [{ src: thumbnail}]
                });
                navigator.mediaSession.setActionHandler('pause', () => {
                    mediaElement.pause();
                });
                navigator.mediaSession.setActionHandler('play', () => {
                    mediaElement.play();
                });
                let defaultSeekOffset = 10;
                navigator.mediaSession.setActionHandler('seekbackward', (details) => {
                    mediaElement.currentTime = mediaElement.currentTime - (details.seekOffset || defaultSeekOffset);
                });
                navigator.mediaSession.setActionHandler('seekforward', (details) => {
                    mediaElement.currentTime = mediaElement.currentTime + (details.seekOffset || defaultSeekOffset);
                });
                navigator.mediaSession.setActionHandler('previoustrack', () => {
                    that.previous();
                });
                navigator.mediaSession.setActionHandler('nexttrack', () => {
                    that.next();
                });
            }
        },
        updateMediaElement(file, url) {
            let that = this;
            if (this.isImage(file)) {
                this.url = url;
                return;
            }
            this.$nextTick(function () {
                let wrapper = document.getElementById("slideshow-wrapper-id");
                wrapper.innerText = '';
                if(that.isVideo(file)) {
                    wrapper.style.backgroundImage = '';
                    let vid = document.createElement('video');
                    vid.setAttribute('autoplay','true');
                    vid.setAttribute('controls','true');
                    vid.setAttribute('controlsList','nodownload');
                    vid.setAttribute('src', url);
                    wrapper.appendChild(vid);
                    that.addMediaHandlers(vid, file);
                } else if(that.isAudio(file)) {
                    wrapper.style.backgroundImage = '';
                    let audio = document.createElement('audio');
                    audio.setAttribute('autoplay','true');
                    audio.setAttribute('controls','true');
                    audio.setAttribute('controlsList','nodownload');
                    audio.setAttribute('src', url);
                    wrapper.appendChild(audio);
                    that.addMediaHandlers(audio, file);
                }
            });
        },
        update() {
            this.releaseStream();
			let file = this.currentFile;
			let props = file.getFileProperties();
			let that = this;
			// what was on show goes at once, and its sound: the title already names the next one
			document.getElementById("slideshow-wrapper-id").innerText = '';
			this.url = null;
			this.problem = null;
			this.swiped = null;
			this.showing = props.name;
			// a slow one can come in after the gallery has moved on, or closed
			let isShowing = () => that.showing === props.name;
			let failed = function (throwable) {
				console.log(throwable);
				if (! isShowing()) return;
				that.showSpinner = false;
				that.problem = "GALLERY.LOAD.ERROR";
				that.releaseStream();
			};
			if (file.isDirectory()) return;
			this.showSpinner = true;
			// one just listed again is a stand-in that says it is empty until its file has been read
			if (file.isWrapper) {
				file.getFile().thenApply(f => isShowing() && that.update()).exceptionally(failed);
				return;
			}

			let isLargeAudioFile =
				that.isAudio(file) && that.getFileSize(props) > 1024 * 1024 * 5;
			let isRead = this.reads[props.name] != null && this.reads[props.name].url != null;
			if (
				! isRead && that.supportsVideoStreaming() &&
				(that.isVideo(file) || isLargeAudioFile)
			) {
				let size = that.getFileSize(props);
				function Context(file, network, crypto, sizeHigh, sizeLow) {
					this.maxBlockSize = 1024 * 1024 * 5;
					this.writer = null;
					this.file = file;
					this.network = network;
					this.crypto = crypto;
					(this.sizeHigh = sizeHigh), (this.sizeLow = sizeLow);
					this.readerFuture = null;
					// reads the viewer skipped past, so we stop filling them
					this.cancelled = new Set();
					this.cancel = function (uuid) {
						this.cancelled.add(uuid);
					};
					this.stream = function (seekHi, seekLo, length, uuid) {
						this.latest = uuid;
						let work = function (thatRef, header) {
							// what was read before plays on: it is said once that has run out, unless the player asks for more
							let broke = function (throwable, time = null) {
								setTimeout(() => {
									if (thatRef.released || thatRef.latest !== uuid) return;
									let media = document.getElementById("slideshow-wrapper-id").firstChild;
									// Firefox says it has enough to go on even then, so by its clock
									let stuck = media == null || media.currentTime === time &&
										(media.readyState < media.HAVE_CURRENT_DATA || ! media.paused && ! media.ended);
									if (stuck)
										failed(throwable);
									else
										broke(throwable, media.currentTime);
								}, 500);
							};
							var currentSize = length;
							var blockSize = currentSize > this.maxBlockSize ? this.maxBlockSize: currentSize;
							let pump = function (reader) {
								if (thatRef.released || thatRef.cancelled.has(uuid)) {
									thatRef.cancelled.delete(uuid);
									var cancelled = peergos.shared.util.Futures.incomplete();
									cancelled.complete(true);
									return cancelled;
								}
								if (blockSize > 0) {
                                    let bytes = new Uint8Array(blockSize + header.byteLength);
                                    for(var i=0;i < header.byteLength;i++){
                                        bytes[i] = header[i];
                                    }
                                    let data = convertToByteArray(bytes);
									return reader
										.readIntoArray(data, header.byteLength, blockSize)
										.thenApply(function (read) {
											currentSize = currentSize - read.value_0;
											blockSize = currentSize > thatRef.maxBlockSize ? thatRef.maxBlockSize
													: currentSize;
											thatRef.writer.write(data);
											return pump(reader);
										}).exceptionally(broke);
								} else {
									var future = peergos.shared.util.Futures.incomplete();
									future.complete(true);
									return future;
								}
							};
							var update = thatRef.readerFuture != null ? thatRef.readerFuture
									: file.getBufferedInputStream(network, crypto, sizeHigh, sizeLow, 10,
											function (read) {});
							update.thenCompose(function (reader) {
								return reader
									.seekJS(seekHi, seekLo)
									.thenCompose(function (seekReader) {
										var readerFuture = peergos.shared.util.Futures.incomplete();
										readerFuture.complete(seekReader);
										if (! thatRef.released)
											thatRef.readerFuture = readerFuture;
										return pump(seekReader);
									});
							}).exceptionally(broke);
						};
						if (this.released)
							return;
						return work(this, buildHeader(uuid));
					};
				}
				const context = new Context(file, this.context.network, this.context.crypto, props.sizeHigh(),
					props.sizeLow());
				console.log("streaming data of length " + size);
				let fileStream = streamSaver.createWriteStream("media/" + props.name, props.mimeType,
					function (url) {
					    if (context.released) return;
					    that.updateMediaElement(file, url);
						that.showSpinner = false;
						that.startPing(url + "/ping", context);
					},
					function (seekHi, seekLo, seekLength, uuid) {
						context.stream(seekHi, seekLo, seekLength, uuid);
					},
					undefined, size);
				context.writer = fileStream.getWriter();
				this.streamContext = context;
			} else {
				this.read(file).thenApply(function (url) {
					if (! isShowing()) return;
					that.updateMediaElement(file, url);
					that.showSpinner = false;
					that.prefetch();
				}).exceptionally(failed);
			}
		},
		buildHeader(uuid) {
            let encoder = new TextEncoder();
            let uuidBytes = encoder.encode(uuid);
            let uuidSize = uuidBytes.byteLength;
            let headerSize = 1 + uuidSize;
            let data = new Uint8Array(headerSize);
            var offset = 0;
            data.set([uuidSize], offset);
            offset = offset + 1;
            data.set(uuidBytes, offset);
            return data;
                },
            /** The blob url of a file read whole. It is read once, however often it is asked for meanwhile. */
            read(file) {
                let props = file.getFileProperties(), reads = this.reads;
                if (reads[props.name] != null)
                    return reads[props.name].future;
                let read = reads[props.name] = {url: null};
                let size = this.getFileSize(props);
                read.future = file.getInputStream(this.context.network, this.context.crypto, props.sizeHigh(), props.sizeLow(),
                    function (read) {}
                ).thenCompose(function (reader) {
                    let data = convertToByteArray(new Int8Array(size));
                    return reader.readIntoArray(data, 0, data.length).thenApply(function (count) {
                        read.url = window.URL.createObjectURL(new Blob([data], { type: props.mimeType }));
                        return read.url;
                    });
                });
                // one that failed can be tried again
                read.future.exceptionally(function (throwable) {
                    if (reads[props.name] === read)
                        delete reads[props.name];
                    return null;
                });
                return read.future;
            },
            letGoExcept(files) {
                let names = files.map(f => f.getFileProperties().name);
                for (let name of Object.keys(this.reads).filter(name => ! names.includes(name))) {
                    this.reads[name].future.thenApply(url => window.URL.revokeObjectURL(url));
                    delete this.reads[name];
                }
            },
            // the ones either side are read ahead, so that going on, or back, shows them at once
            prefetch() {
                let files = this.showableFiles, index = this.fileIndex;
                this.letGoExcept(files.slice(Math.max(0, index - 5), index + 6)); // keep memory small
                for (let file of [files[index + 1], files[index - 1]]) {
                    // only prefetch small files, and a stand-in doesn't say how big its file is
                    if (file != null && ! file.isDirectory() && ! file.isWrapper
                            && this.getFileSize(file.getFileProperties()) <= 10 * 1024 * 1024)
                        this.read(file);
                }
            },
		isImage(file) {
			if (file == null) return false;
			let mimeType = file.getFileProperties().mimeType;
			return mimeType.startsWith("image");
		},
		isVideo(file) {
			if (file == null) return false;
			let mimeType = file.getFileProperties().mimeType;
			return mimeType.startsWith("video");
		},
		isAudio(file) {
			if (file == null) return false;
			let mimeType = file.getFileProperties().mimeType;
			return mimeType.startsWith("audio");
		},
	}
};
</script>

<style>
/* A dark stage the picture fills, with its controls round the edges. Solid: a photo is judged
   against what surrounds it, and the drive showing through would be part of that. */
.pg-gallery__mask {
  position: fixed;
  inset: var(--pg-banner-height, 0px) 0 0;
  z-index: 2500;
  display: flex;
  background-color: #0b1116;
  overscroll-behavior: contain;
}
.pg-gallery {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-width: 0;
  color: #ffffff;
}
.pg-gallery:focus {
  outline: none;
}
.pg-gallery__bar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 0 0 auto;
  min-height: 64px;
  padding: 0 12px 0 20px;
}
.pg-gallery__count {
  flex: 0 0 auto;
  padding: 4px 10px;
  border-radius: var(--radius-pill);
  background-color: rgba(255, 255, 255, .14);
  font-size: 13px;
  font-weight: var(--bold);
}
.pg-gallery__title {
  flex: 1 1 auto;
  min-width: 0;
  margin: 0;
  border: 0;
  font-size: 15px;
  font-weight: var(--bold);
  color: #ffffff;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.pg-gallery__spacer {
  flex: 1 1 auto;
}
/* a picture that is slow to load can still be left, or closed */
.pg-gallery > .pg-spinner {
  pointer-events: none;
}
.pg-gallery .pg-dialog__close,
.pg-gallery .pg-icon-btn {
  width: 44px;
  height: 44px;
  margin-top: 0;
  color: #ffffff;
  background-color: rgba(255, 255, 255, .1);
}
.pg-gallery .pg-icon-btn {
  border: 0;
  border-radius: 50%;
}
.pg-gallery .pg-icon-btn svg {
  width: 18px;
  height: 18px;
}
.pg-gallery__actions {
  display: flex;
  gap: 12px;
}
.pg-gallery__stage {
  position: relative;
  flex: 1 1 auto;
  min-height: 0;
  overflow: hidden;
}
.pg-gallery__arrow {
  position: absolute;
  top: 50%;
  z-index: 30;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 48px;
  height: 48px;
  margin-top: -24px;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background-color: rgba(255, 255, 255, .14);
  color: #ffffff;
  cursor: pointer;
}
.pg-gallery__arrow svg {
  width: 22px;
  height: 22px;
}
.pg-gallery__arrow--prev {
  left: 24px;
}
.pg-gallery__arrow--next {
  right: 24px;
}
.pg-gallery__arrow:disabled,
.pg-gallery .pg-icon-btn:disabled {
  opacity: .35;
  cursor: default;
}
.pg-gallery .pg-icon-btn:focus-visible,
.pg-gallery__arrow:focus-visible {
  outline: 2px solid var(--green-200);
  outline-offset: 2px;
}
@media (hover: hover) {
  .pg-gallery .pg-dialog__close:hover,
  .pg-gallery .pg-icon-btn:not(:disabled):hover,
  .pg-gallery__arrow:not(:disabled):hover {
    color: #ffffff;
    background-color: rgba(255, 255, 255, .24);
  }
}

/* the picture keeps clear of the arrows either side of it */
.slideshow-wrapper {
  position: absolute;
  inset: 0 96px 24px;
  background-position: center;
  background-size: contain;
  background-repeat: no-repeat;
}

@media (max-width: 600px) {
  .pg-gallery__bar {
    gap: 8px;
    min-height: 60px;
    padding: 0 6px 0 16px;
  }
  /* on a phone the arrows go under the picture, where a thumb reaches them */
  .slideshow-wrapper {
    inset: 0 0 76px;
  }
  .pg-gallery__arrow {
    top: auto;
    bottom: 14px;
    margin-top: 0;
  }
  .pg-gallery__arrow--prev {
    left: 16px;
  }
  .pg-gallery__arrow--next {
    right: 16px;
  }
  /* between them, so that the file's name keeps the bar */
  .pg-gallery__actions {
    position: absolute;
    bottom: 16px;
    left: 50%;
    z-index: 30;
    transform: translateX(-50%);
  }
  /* two fingers zoom, and a tap shows the full size */
  .pg-gallery__zoom {
    display: none;
  }
}

.slideshow-wrapper video,
.slideshow-wrapper audio {
  object-fit: contain;
  width:100%;
  height:100%;
  z-index: 20;
}
</style>
