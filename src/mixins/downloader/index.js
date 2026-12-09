const ProgressBar = require("../../components/drive/ProgressBar.vue");
const loopback = require("../loopback/index.js");
const storage = require("../storage/index.js");
const downloadUrl = require("../download-url/index.js");
const transfers = require("../transfers/index.js");
module.exports = {

  methods: {
    /** Lists every folder under dir and hands each entry found to visit, with its path and its
     *  folder's. At most 8 folders are read at a time, not every subfolder as soon as it is found:
     *  a big tree had dozens of reads open at once, for minutes on a phone.
     *
     *  The answer is true once everything is listed, false if stopped() said to give up first,
     *  and fails with the first folder that can't be read, which before left it waiting for good.
     */
    walkTree(dir, path, visit, stopped) {
        let future = peergos.shared.util.Futures.incomplete();
        let waiting = [{dir: dir, path: path}];
        let reading = 0, over = false;
        let that = this;
        let fail = throwable => {
            if (! over) {
                over = true;
                future.completeExceptionally(throwable);
            }
            return null;
        };
        let next = () => {
            if (over)
                return;
            if (stopped != null && stopped()) {
                over = true;
                future.complete(false);
                return;
            }
            if (waiting.length == 0 && reading == 0) {
                over = true;
                future.complete(true);
                return;
            }
            while (! over && reading < 8 && waiting.length > 0) {
                let folder = waiting.pop();
                reading++;
                folder.dir.getChildren(that.context.crypto.hasher, that.context.network).thenApply(children => {
                    reading--;
                    if (over)
                        return;
                    children.toArray().forEach(child => {
                        let childPath = folder.path + "/" + child.getFileProperties().name;
                        visit(child, childPath, folder.path);
                        if (child.getFileProperties().isDirectory)
                            waiting.push({dir: child, path: childPath});
                    });
                    next();
                }).exceptionally(fail);
            }
        };
        // begun inside a future, as every later step is, so that anything thrown on the way fails
        // the walk as an exception its callers can read, rather than escaping them
        peergos.shared.util.Futures.of(true).thenApply(go => next()).exceptionally(fail);
        return future;
    },
    /** What a file or folder holds. Counted into totals when they are given, so that whoever
     *  shows them sees them grow, and only until stopped() says to give up. */
    calculateTotalSize(file, path, totals, stopped) {
        let props = file.getFileProperties();
        let counted = totals || {};
        counted.folderName = props.name;
        counted.actualSize = 0;
        counted.apparentSize = 4096;
        counted.fileCount = 0;
        counted.folderCount = 0;
        let that = this;
        let add = childProps => {
            if (childProps.isDirectory) {
                counted.folderCount += 1;
                counted.apparentSize += 4096;
            } else {
                counted.fileCount += 1;
                let size = that.getFileSize(childProps);
                counted.actualSize += size;
                counted.apparentSize += (size + (4096 - (size % 4096)));
            }
        };
        if (! file.isDirectory()) {
            add(props);
            return peergos.shared.util.Futures.of(counted);
        }
        return this.walkTree(file, path + props.name, child => add(child.getFileProperties()), stopped)
            .thenApply(done => counted);
    },
    // This will only work up to a file size of 2^52 bytes (the biggest integer you can fit in a double)
    // But who ever needed a filesize > 4 PB ? ;-)
    getFileSize: function (props) {
      var low = props.sizeLow()
      if (low < 0) low = low + Math.pow(2, 32)
      return low + props.sizeHigh() * Math.pow(2, 32)
    },

    supportsVideoStreaming: function() {
        try {
            return 'serviceWorker' in navigator && !!new ReadableStream() && !!new WritableStream()
        } catch(err) {
            return false;
        }
    },

    supportsStreaming: function () {
      try {
        return (
          'serviceWorker' in navigator &&
          !!new ReadableStream() &&
          !!new WritableStream()
        )
      } catch (err) {
        return false
      }
    },

    detectFirefoxWritableSteams: function () {
      let userAgent = navigator.userAgent
      let firefoxToken = 'Firefox/'
      if (userAgent.includes('Gecko/') && userAgent.includes(firefoxToken)) {
        let version = Number(
          userAgent.substring(
            userAgent.indexOf(firefoxToken) + firefoxToken.length
          )
        )
        return version >= 72 //indicates javascript.options.writable_streams is available in about:config
      } else {
        return false
      }
    },

    openItem: function (name, data, mimeType) {
      console.log('saving data of length ' + data.length + ' to ' + name)

      var blob = new Blob([data], { type: 'octet/stream' })
      var url = window.URL.createObjectURL(blob)
      var link = document.getElementById('downloadAnchor')
      link.href = url
      link.type = mimeType
      link.download = name
      link.click()
    },

    // again: whether this is the second try at a download the browser dropped as it started
    downloadFile: function (file, fileLabel, again) {
      console.log('downloading ' + file.getFileProperties().name)

      let result = peergos.shared.util.Futures.incomplete();
      var props = file.getFileProperties()

      // if android localhost use app to stream data rather than a serviceworker, which the download manager can't talk to
      if (loopback.isLoopbackHost(window.location.hostname) && navigator.userAgent.toLowerCase().indexOf("android") > -1) {
          console.log("Downloading " + file.getName() + " through localhost reflector");
          const reflector = "http://localhost:" + window.location.port + "/peergos/v0/reflector/";
          let href;
          if (file.isArchiveEntry) {
              // an entry has no capability of its own: the archive's says where to look, and the
              // path within it says what to take out
              const name = fileLabel != null ? fileLabel : props.name;
              href = reflector + "entry/" + file.archiveFile.toLink().substring(1)
                  + "?path=" + encodeURIComponent(file.entry.path)
                  + "&name=" + encodeURIComponent(name)
                  + "&mime=" + encodeURIComponent(props.mimeType);
          } else {
              href = reflector + "file/" + file.toLink().substring(1); // without #
          }
          let link = document.createElement('a')
          let click = new MouseEvent('click')
          link.type = props.mimeType;
          link.href = href;
          link.dispatchEvent(click);
          result.complete(true);
          return result;
      }
        
      var that = this
      var resultingSize = this.getFileSize(props)
      let filename = fileLabel != null ? fileLabel : props.name;

      var progress = {
        show: true,
        title: 'Downloading and decrypting ' + filename,
        stats: '',
        done: 0,
        max: resultingSize,
        kind: 'download',
        startTime: Date.now(),
        lastUpdateTime: 0
      }
        var that = this
        // unique, so two downloads of the same name each keep their own toast and Cancel
        let toastId = 'download-' + filename + '-' + Date.now() + '-' + Math.random()
        let transfer = transfers.start(toastId, 'download')
        that.$toast({
	    component: ProgressBar,
	    props:  progress,
	} , { icon: false , timeout:false, id: toastId, closeButton: false})
      let failNonStreaming = function (throwable) {
          transfers.finish(transfer)
          progress.show = false
          that.$toast.dismiss(toastId)
          if (! transfer.cancelled) {
            that.errorTitle = 'Error downloading file: ' + filename
            that.errorBody = throwable.getMessage() || ('' + throwable)
            that.showError = true
          }
          result.complete(false);
      }
    //   var context = this.getContext()
      file
        .getBufferedInputStream(
          this.context.network,
          this.context.crypto,
          props.sizeHigh(),
            props.sizeLow(),
            20,
          function (read) {
            progress.done += read.value_0
            const now = Date.now()
            if (now - progress.lastUpdateTime > 500) {
              progress.lastUpdateTime = now
              progress.stats = storage.formatTransferStats(progress.done, progress.max, progress.startTime)
              that.$toast.update(toastId, {
                content: {
                  component: ProgressBar,
                  props: {
                    title: progress.title,
                    kind: 'download',
                    stats: progress.stats,
                    done: progress.done,
                    max: progress.max
                  }
                }
              })
            }
              if (progress.done >= progress.max) {
                setTimeout(function () {
                    that.$toast.dismiss(toastId);
                }, 100)
              }
          }
        )
        .thenApply(function (reader) {
          if (that.supportsStreaming()) {
            var size = that.getFileSize(props)
            var maxBlockSize = 1024 * 1024 * 5
            var blockSize = size > maxBlockSize ? maxBlockSize : size
            // nothing to read, so no read finishes it: the pump's first turn is its last
            let empty = size == 0

            console.log('saving data of length ' + size + ' to ' + filename)
            let disposeFrame = null
            let interceptUrl = null
            // The service worker answers with a url to download from, and until it does there is
            // nothing to save into. When that answer never comes the page waits for ever behind a
            // progress bar that cannot move, so give up and say so instead.
            let handshakeTimer = setTimeout(() => {
              if (interceptUrl == null)
                fail('The download could not be started. Please reload the page and try again.')
            }, 60000)
            let fileStream = streamSaver.createWriteStream(
              filename,
              props.mimeType,
              function (url) {
                interceptUrl = url
                clearTimeout(handshakeTimer)
                window.__downloads = window.__downloads || {}
                window.__downloads[filename] = {url: url, served: false, written: false, read: false}
                disposeFrame = downloadUrl.startDownload(url)
              },
              function (seekHi, seekLo, seekLength, uuid) {},
              undefined,
              size
            )
            let writer = fileStream.getWriter()
            // The service worker tells us if it was restarted between registering this download
            // and the browser asking for it: the stream it was going to serve died with it, so
            // everything written from here on goes nowhere and no file is ever saved.
            let lostListener = null
            if (navigator.serviceWorker != null) {
              lostListener = e => {
                if (e.data == null || interceptUrl == null)
                  return
                if (e.data.startedDownload === interceptUrl && window.__downloads != null
                    && window.__downloads[filename] != null)
                  window.__downloads[filename].served = true
                // Read to the end by the browser, which is later than written to the end by us:
                // a download that fails between the two leaves no file and no error anywhere.
                if (e.data.finishedDownload === interceptUrl) {
                  if (window.__downloads != null && window.__downloads[filename] != null)
                    window.__downloads[filename].read = true
                  // nothing more to hear about this download
                  if (lostListener != null && navigator.serviceWorker != null) {
                    navigator.serviceWorker.removeEventListener('message', lostListener)
                    lostListener = null
                  }
                  return
                }
                // only our own download: another one going wrong is not this one's problem
                if (e.data.unknownDownload === interceptUrl)
                  fail('The browser stopped the download before it started. Please try again.')
                if (e.data.cancelledDownload === interceptUrl) {
                  // Dropped moments after it was served: nobody cancelled that. Chrome on windows
                  // has been seen to drop a download as it takes it over from the frame that
                  // started it, when the body comes from a service worker - a download started
                  // while another is running, mostly - within a quarter of a second, before the
                  // download is even in its list. Such a download is started again, once.
                  if (e.data.after < 1000 && ! again && ! transfer.cancelled) {
                    startingAgain = true
                    transfers.cancel(toastId)
                    that.downloadFile(file, fileLabel, true).thenApply(done => {
                      result.complete(done)
                      return true
                    }).exceptionally(t => {
                      result.completeExceptionally(t)
                      return null
                    })
                    return
                  }
                  // cancelled from the browser's own downloads list rather than from our toast
                  if (transfers.cancel(toastId) != null) {
                    that.$toast.dismiss(toastId)
                    that.$toast(that.translate != null ? that.translate('DRIVE.DOWNLOAD.CANCELLED') : 'Download cancelled', {timeout: 4000})
                  }
                }
              }
              navigator.serviceWorker.addEventListener('message', lostListener)
            }
            // a download that stops part way must fail the stream, otherwise the browser
            // sits on a part file for ever with no indication that anything went wrong
            let failed = false
            // set when this try gives way to another, which then completes the result
            let startingAgain = false
            let fail = (message) => {
              if (failed)
                return
              failed = true
              transfers.finish(transfer)
              clearTimeout(handshakeTimer)
              progress.show = false
              that.$toast.dismiss(toastId)
              if (! transfer.cancelled) {
                that.errorTitle = 'Error downloading file: ' + filename
                that.errorBody = message
                that.showError = true
              }
              writer.abort(message).catch(() => {})
              if (disposeFrame != null)
                disposeFrame()
              if (lostListener != null && navigator.serviceWorker != null) {
                navigator.serviceWorker.removeEventListener('message', lostListener)
                lostListener = null
              }
              if (transfer.cancelled) {
                reader.close()
                if (! startingAgain)
                  result.complete(false)
              } else
                result.completeExceptionally(new Error(message))
            }
            // stopping the pump stops the reads, and with them the chunks fetched ahead of it
            transfer.onCancel(() => fail('Download cancelled'))
            let pump = () => {
              if (failed)
                return
              if (blockSize == 0) {
                if (empty) {
                  transfers.finish(transfer)
                  that.$toast.dismiss(toastId)
                  result.complete(true)
                }
                // The frame is not disposed here. Closing the writer only says the last byte has
                // been handed to the service worker, and pulling the frame out from under a
                // transfer the browser has not finished aborts it - the frame goes when the
                // worker reports the body read to the end.
                writer.close().then(() => {
                  if (window.__downloads != null && window.__downloads[filename] != null)
                    window.__downloads[filename].written = true
                }).catch(err => fail('' + err))
              } else {
                var data = convertToByteArray(new Uint8Array(blockSize))
                reader
                  .readIntoArray(data, 0, blockSize)
                  .thenApply(function (read) {
                    size = size - read.value_0
                    blockSize = size > maxBlockSize ? maxBlockSize : size
                    writer.write(data).then(() => {
                      setTimeout(pump)
                    }).catch((err) => {
                        if (! transfer.cancelled)
                            console.error(err);
                        fail('' + err);
                    });
                    if (size == 0) {
                        transfers.finish(transfer);
                        result.complete(true);
                    }
                  }).exceptionally(t => {
                      console.log(t);
                      fail(t.getMessage() || ('' + t));
                  })
              }
            }
            pump()
          } else {
            var size = that.getFileSize(props)
            var data = convertToByteArray(new Int8Array(size))
            var blockSize = 1024 * 1024 * 5
            let readFrom = (offset) => {
              if (transfer.cancelled) {
                reader.close()
                result.complete(false)
                return
              }
              if (offset >= size) {
                transfers.finish(transfer)
                // an empty file reports no progress, which is what takes the toast down otherwise
                that.$toast.dismiss(toastId)
                that.openItem(filename, data, props.mimeType)
                result.complete(true)
                return
              }
              let length = Math.min(blockSize, size - offset)
              reader.readIntoArray(data, offset, length).thenApply(function (read) {
                // a boxed java Integer: added as it is, it joins the offset as a string
                readFrom(offset + read.value_0)
              }).exceptionally(function (throwable) {
                failNonStreaming(throwable)
              })
            }
            readFrom(0)
          }
        })
        .exceptionally(function (throwable) {
          failNonStreaming(throwable)
        })
      return result;
    },
    contents: function (file) {
      var props = file.getFileProperties()
      var that = this
      var resultingSize = this.getFileSize(props)
      let result = peergos.shared.util.Futures.incomplete();
      file.getBufferedInputStream(
          this.context.network,
          this.context.crypto,
          props.sizeHigh(),
            props.sizeLow(),
            20,
          function (read) {}
        ).thenApply(function (reader) {
            var size = that.getFileSize(props)
            var data = convertToByteArray(new Int8Array(size))
            reader.readIntoArray(data, 0, data.length).thenApply(function (read) {
                result.complete(data);
            })
        }).exceptionally(function (throwable) {
          result.complete(null);
        })
      return result;
    }
  }
}
