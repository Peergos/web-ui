function convertToByteArray(target) {
    var source = peergos.shared.user.JavaScriptPoster.emptyArray();
    // This relies on internal implementation details of GWT's byte[] emulation
    target.___clazz = source.___clazz;
    target.castableTypeMap = source.castableTypeMap;
    target.typeMarker = source.typeMarker;
    target.__elementTypeCategory$ = source.__elementTypeCategory$;
    target.__elementTypeId$ = source.__elementTypeId$;
    var len = target.length;
    target.__proto__ = source.__proto__;
    target.length = len;
    return target;
}

function propsToFragment(props) {
    // Manually percent encode commas to work around some broken clients, like signal
    return encodeURI(JSON.stringify(props)).split(",").join("%2c");
}

function fragmentToProps(fragment) {
    var decoded = decodeURIComponent(fragment);
    return JSON.parse(decoded);
}

var MAX_CONCURRENT_REQUESTS = 50;
// A request that never fires load, error, abort or timeout holds its slot for ever, and the
// browser does exactly that to requests it cancels itself. Without a deadline those slots are
// lost one at a time until nothing can be sent at all.
var REQUEST_TIMEOUT_MILLIS = 120000;
var activeRequests = 0;
var requestQueue = [];

function acquireRequestSlot(cb) {
    if (activeRequests < MAX_CONCURRENT_REQUESTS) {
        activeRequests++;
        cb();
    } else {
        requestQueue.push(cb);
    }
}

function releaseRequestSlot() {
    if (requestQueue.length > 0) {
        requestQueue.shift()();
    } else {
        activeRequests--;
    }
}

// the drive goes by this to tell that the folder it is opening without the server isn't on this device
function noteFailedRead(req, url) {
    req.addEventListener('loadend', () => {
        if (req.status != 200 && /\/(champ|block)\/get/.test(url))
            window.lastFailedRead = Date.now();
    });
}

function getProm(url) {
    return getWithHeadersProm(url, []);
}

function getWithHeadersProm(url, headers) {
    var future = peergos.shared.util.Futures.incomplete();
    var req = new XMLHttpRequest();
    req.open('GET', url);
    noteFailedRead(req, url);
    req.responseType = 'arraybuffer';
    var index = 0;
    while (index < headers.length){
	var name = headers[index++];
    	var value = headers[index++];
	if (name != "Host" && name != "Content-Length")
	    req.setRequestHeader(name, value);
    }
    
    req.onload = function() {
        releaseRequestSlot();
        // This is called even on 404 etc
        // so check the status
        if (req.status == 200) {
	    future.complete(convertToByteArray(new Int8Array(req.response)));
        } else if (req.status == 404) {
	    future.completeExceptionally(new peergos.shared.storage.HttpFileNotFoundException());
        } else if (req.status == 429 || req.status == 503 || req.status == 504) {
	    future.completeExceptionally(new peergos.shared.storage.RateLimitException());
        } else {
	        future.completeExceptionally(java.lang.Throwable.of(Error(req.getResponseHeader("Trailer"))));
        }
    };
    
    req.onerror = function(e) {
        releaseRequestSlot();
        future.completeExceptionally(new peergos.shared.storage.RateLimitException());
    };

    req.onabort = function(e) {
        releaseRequestSlot();
        future.completeExceptionally(new peergos.shared.storage.RateLimitException());
    };

    req.ontimeout = function(e) {
        releaseRequestSlot();
        future.completeExceptionally(new peergos.shared.storage.RateLimitException());
    };

    acquireRequestSlot(() => {
        // the deadline only starts once we actually have a slot, so time spent queued here
        // is not counted against it
        req.timeout = REQUEST_TIMEOUT_MILLIS;
        req.send();
    });
    return future;
}

function postProm(url, data, timeout) {
    var future = peergos.shared.util.Futures.incomplete();
    new Promise(function(resolve, reject) {
	var req = new XMLHttpRequest();
	req.open('POST', url);
	noteFailedRead(req, url);
        if (timeout >= 0)
            req.timeout = timeout;
	req.responseType = 'arraybuffer';

	req.onload = function() {
            releaseRequestSlot();
            // This is called even on 404 etc
            // so check the status
            if (req.status == 200) {
		resolve(new Int8Array(req.response));
            }
            else {
		try {
            let trailer = req.getResponseHeader("Trailer");
            if (trailer == null) {
                if (req.status == 429)
                    future.completeExceptionally(new peergos.shared.storage.TooManyRequestsException("Too Many Requests"));
                else
                    reject('Unexpected error from server. Status code: ' + req.status);
            } else {
                if (trailer.startsWith('Storage+quota+reached')) {
                    future.completeExceptionally(new peergos.shared.storage.StorageQuotaExceededException(decodeURIComponent(trailer)));
                } else if (trailer.startsWith('CAS+exception') || trailer.startsWith('Mutable+pointer+update+failed')) {
                    future.completeExceptionally(new peergos.shared.storage.CasException(decodeURIComponent(trailer)));
                } else if (trailer.startsWith('PointerCAS')) {
                    future.completeExceptionally(peergos.shared.storage.PointerCasException.fromString(decodeURIComponent(trailer)));
                } else if (trailer.startsWith('Rate+Limit')) {
                    future.completeExceptionally(new peergos.shared.storage.MajorRateLimitException(decodeURIComponent(trailer)));
                } else if (req.status == 429) {
                    // refused without being acted on, so even a bulk commit can be retried
                    future.completeExceptionally(new peergos.shared.storage.TooManyRequestsException(decodeURIComponent(trailer)));
                } else {
                    reject(decodeURIComponent(trailer));
                }
            }
		} catch (e) {
		    reject(e);
		}
            }
	};
	
	req.onerror = function(e) {
            releaseRequestSlot();
            future.completeExceptionally(new java.net.ConnectException("Unable to connect"));
	};

        req.onabort = function(e) {
            releaseRequestSlot();
            future.completeExceptionally(new java.net.ConnectException("Connection aborted"));
        };

        req.ontimeout = function() {
            releaseRequestSlot();
            reject(Error("Network timeout"));
        };

	acquireRequestSlot(() => {
            if (!(timeout >= 0))
                req.timeout = REQUEST_TIMEOUT_MILLIS;
            req.send(data);
        });
    }).then(function(result, err) {
        if (err != null)
            future.completeExceptionally(java.lang.Throwable.of(err));
        else
            future.complete(convertToByteArray(result));
    }, function(err) {
	future.completeExceptionally(java.lang.Throwable.of(err)); 
    });
    return future;
}

function postMultipartProm(url, dataArrays, timeout) {
    var future = peergos.shared.util.Futures.incomplete();
    new Promise(function(resolve, reject) {
	var req = new XMLHttpRequest();
	req.open('POST', url);
        if (timeout >= 0)
            req.timeout = timeout;
	req.responseType = 'arraybuffer';
	
	req.onload = function() {
            // This is called even on 404 etc
            // so check the status
            if (req.status == 200) {
		resolve(new Int8Array(req.response));
            }
            else {
		try {
		    let trailer = req.getResponseHeader("Trailer");
            if (trailer == null) {
                reject('Unexpected error from server. Status code: ' + req.status);
            } else {
                if (trailer.startsWith('Storage+quota+reached')) {
                    future.completeExceptionally(new peergos.shared.storage.StorageQuotaExceededException(trailer));
                } else if (trailer.startsWith('CAS+exception') || trailer.startsWith('Mutable+pointer+update+failed')) {
                    future.completeExceptionally(new peergos.shared.storage.CasException(trailer));
                } else {
                    reject(trailer);
                }
            }
		} catch (e) {
		    reject("Error");
		}
            }
	};
	
	req.onerror = function(e) {
            future.completeExceptionally(new java.net.ConnectException("Unable to connect"));
	};

        req.onabort = function(e) {
            future.completeExceptionally(new java.net.ConnectException("Connection aborted"));
        };
        
	req.ontimeout = function(e) {
            future.completeExceptionally(new peergos.shared.storage.RateLimitException());
	};
	var form = new FormData();

	for (var i=0; i < dataArrays.array.length; i++)
	    form.append(i, new Blob([dataArrays.array[i]]));

        req.send(form);
    }).then(function(result, err) {
        if (err != null)
            future.completeExceptionally(java.lang.Throwable.of(err));
        else
            future.complete(convertToByteArray(result));
    }, function(err) {
	future.completeExceptionally(java.lang.Throwable.of(err)); 
    });
    return future;
}

// A page served from the S3 bucket itself, framed so that block puts are same origin from it. Cross origin each
// put carries signed headers to a url never seen before, so the browser sends a CORS preflight first, every time.
// Under COEP require-corp only a credentialless frame can show it, as S3 can't send COEP or CORP, so where those
// aren't supported, or the page never says it's ready, puts go direct as they always have.
var s3Uploader = {
    origin: null,
    frame: null,
    ready: false,
    nextId: 0,
    pending: new Map()
};

function useS3Uploader(pageUrl) {
    if (s3Uploader.frame != null || ! ('credentialless' in HTMLIFrameElement.prototype))
        return;
    var origin;
    try {
        origin = new URL(pageUrl).origin;
    } catch (e) {
        return;
    }
    var frame = document.createElement('iframe');
    frame.credentialless = true;
    frame.style.display = 'none';
    s3Uploader.origin = origin;
    s3Uploader.frame = frame;
    window.addEventListener('message', function(e) {
        if (e.source !== frame.contentWindow || e.origin !== origin)
            return;
        var m = e.data;
        if (m.type === 'ready') {
            s3Uploader.ready = true;
            return;
        }
        var reply = s3Uploader.pending.get(m.id);
        if (reply != null) {
            s3Uploader.pending.delete(m.id);
            reply(m);
        }
    });
    frame.src = pageUrl + '#' + encodeURIComponent(window.location.origin);
    document.body.appendChild(frame);
}

function putViaS3Uploader(url, data, headers) {
    var future = peergos.shared.util.Futures.incomplete();
    var plainHeaders = [];
    for (var i = 0; i < headers.length; i++)
        plainHeaders.push(headers[i]);
    var id = s3Uploader.nextId++;
    var finished = false;
    var deadline = null;
    var finish = function(m) {
        if (finished)
            return;
        finished = true;
        clearTimeout(deadline);
        s3Uploader.pending.delete(id);
        releaseRequestSlot();
        if (m.status == 200) {
            future.complete(convertToByteArray(new Int8Array(m.response)));
        } else if (m.status == 0 || m.status == 429 || m.status == 500 || m.status == 503) {
            future.completeExceptionally(new peergos.shared.storage.RateLimitException());
        } else {
            future.completeExceptionally(java.lang.Throwable.of(Error("HTTP " + m.status)));
        }
    };
    acquireRequestSlot(() => {
        s3Uploader.pending.set(id, finish);
        // the frame can go away without answering, and a put that never completes stalls a writer for good
        deadline = setTimeout(() => finish({status: 0}), REQUEST_TIMEOUT_MILLIS + 10000);
        // a copy, not a transfer: a retry sends the same bytes again
        s3Uploader.frame.contentWindow.postMessage({type: 'put', id: id, url: url, headers: plainHeaders,
            data: new Uint8Array(data), timeout: REQUEST_TIMEOUT_MILLIS}, s3Uploader.origin);
    });
    return future;
}

function putProm(url, data, headers) {
    if (s3Uploader.ready && url.startsWith(s3Uploader.origin + '/'))
        return putViaS3Uploader(url, data, headers);
    return putDirect(url, data, headers);
}

function putDirect(url, data, headers) {
    var future = peergos.shared.util.Futures.incomplete();
    var req = new XMLHttpRequest();
    req.open('PUT', url);
    req.responseType = 'arraybuffer';
    var index = 0;
    while (index < headers.length){
	var name = headers[index++];
    	var value = headers[index++];
	if (name != "Host" && name != "Content-Length")
	    req.setRequestHeader(name, value);
    }

    req.onload = function() {
        releaseRequestSlot();
        // This is called even on 404 etc
        // so check the status
        if (req.status == 200) {
	    future.complete(convertToByteArray(new Int8Array(req.response)));
        } else if (req.status == 429 || req.status == 500 || req.status == 503) {
	    future.completeExceptionally(new peergos.shared.storage.RateLimitException());
        } else {
	    future.completeExceptionally(java.lang.Throwable.of(Error("HTTP " + req.status)));
        }
    };

    // the uploader holds a concurrency permit until this completes, so a put that never
    // completes stalls a writer for good
    req.onerror = function(e) {
        releaseRequestSlot();
        future.completeExceptionally(new peergos.shared.storage.RateLimitException());
    };

    req.onabort = function(e) {
        releaseRequestSlot();
        future.completeExceptionally(new peergos.shared.storage.RateLimitException());
    };

    req.ontimeout = function(e) {
        releaseRequestSlot();
        future.completeExceptionally(new peergos.shared.storage.RateLimitException());
    };

    acquireRequestSlot(() => {
        req.timeout = REQUEST_TIMEOUT_MILLIS;
        req.send(data);
    });
    return future;
}

var callback = {
    NativeJSScheduler: function() {
	    this.callAfterDelay = function callbackFunc(func, delay) {
           setTimeout(function(){
                func.call();
           }, delay);
       }
    }
};

var http = {
    NativeJSHttp: function() {
	this.get = getProm;
	this.getWithHeaders = getWithHeadersProm;
	this.post = postProm;
	this.postMultipart = postMultipartProm;
	this.put = putProm;
	this.useS3Uploader = useS3Uploader;
    }
};

var online = {
    NativeJsOnlineState: function() {
	this.isOnline = function() {
            return window.navigator.onLine;
        };
    }
};

var cache = {
    NativeJSCache: function() {
    this.cacheStore = null;
    this.cacheStoreMetadata = null;
    this.cacheDesiredSizeStore = null;
    this.cacheMetadataArray = [];
    this.cacheMetadataRefs = {};
    this.maxSizeBytes = 0;
    this.currentCacheSize = 0;
    this.currentCacheBlockCount = 0;
    this.MAX_CACHE_BLOCKS = 30000; // must be > 1000
    this.enablePolicyEvictOnBlockCount = false;
    this.evicting = false;
    this.isCachingEnabled = false;
    this.isOpfsCachingEnabled = false;
    this.isIndexedDBCachingEnabled = false;
    this.desiredCacheSize = 0;

    this.init = function init(maxSizeMiB) {
        let that = this;
        if (window.location.hostname == "localhost")
            return;
        bindCacheStore(that);
        isOPFSAvailable().thenApply(function(isOpfsCachingEnabled) {
            isIndexedDBAvailable().thenApply(function(isIndexedDBCachingEnabled) {
                that.isIndexedDBCachingEnabled = isIndexedDBCachingEnabled;
                that.isOpfsCachingEnabled = isIndexedDBCachingEnabled && isOpfsCachingEnabled;
                that.isCachingEnabled = isOpfsCachingEnabled || isIndexedDBCachingEnabled;
                if (that.isCachingEnabled) {
                    that.cacheStore = isOpfsCachingEnabled ? 'data' : createStoreIDBKV('data', 'keyval');
                    that.cacheStoreMetadata = isOpfsCachingEnabled ? null : createStoreIDBKV('metadata', 'keyval');
                    that.cacheDesiredSizeStore = createStoreIDBKV('size', 'keyval');
                    getDesiredCacheSize().thenApply(desiredCacheSize => {
                        getBrowserStorageQuota().then(browserStorageQuota => {
                            that.maxSizeBytes = calculateCacheSize(maxSizeMiB * 1024 * 1024, browserStorageQuota, desiredCacheSize);
                            that.desiredCacheSize = that.maxSizeBytes;
                            if (isOpfsCachingEnabled) {
                                removeIndexedDBIfExists().thenApply((done) => {
                                    valuesOPFSKV(that.cacheStore).thenApply((values) => {
                                        values.forEach((json, idx) => {
                                            that.cacheMetadataArray.push(json);
                                            that.cacheMetadataRefs['k'+json.key] = that.cacheMetadataArray[idx]; // 'k' prefix as key may start with a digit
                                            that.currentCacheSize = that.currentCacheSize + json.l;
                                        });
                                        that.prepare(values);
                                    });
                                });
                            } else {
                                valuesIDBKV(that.cacheStoreMetadata).then((values) => {
                                    values.forEach((value, idx) => {
                                        let json = JSON.parse(value);
                                        that.cacheMetadataArray.push(json);
                                        that.cacheMetadataRefs['k'+json.key] = that.cacheMetadataArray[idx]; // 'k' prefix as key may start with a digit
                                        that.currentCacheSize = that.currentCacheSize + json.l;
                                    });
                                    that.prepare(values);
                                });
                            }
                        });
                    });
                }
            });
        });
    };
    this.prepare = function(values) {
        let that = this;
        that.currentCacheBlockCount = values.length;
        prepareLRU().thenApply(lruInitialised => {
            setDesiredCacheSize(that.maxSizeBytes).thenApply(done => {
                let currentMiB = (that.currentCacheSize /1024 /1024).toFixed(2);
                let maxMiB = (that.maxSizeBytes /1024 /1024).toFixed(2);
                getBrowserStorageUsage().then(browserStorageUsage => {
                    let actualMiB = (browserStorageUsage /1024 /1024).toFixed(2);
                    console.log('Block Cache. Actual usage:' + actualMiB + ' MiB');
                    console.log('Block Cache. Objects:' + that.currentCacheBlockCount + " Size:" + currentMiB + " MiB" + " Max:" + maxMiB + " MiB");
                });
            });
        });
    }
	this.put = putIntoCacheProm;
	this.get = getFromCacheProm;
	this.hasBlock = hasBlockInCache;
	this.clear = clearCache;
    }
};
function prepareLRU() {
    let future = peergos.shared.util.Futures.incomplete();
    evictLRU(blockStoreCache, function() {future.complete(true)});
    return future;
}

var rootDirectory = null;

function delManyOPFSKV(filesArray, directory) {
    let future = peergos.shared.util.Futures.incomplete();
    deleteFiles(filesArray, directory).then(() => {
        future.complete(true);
    })
    return future;
}
async function deleteFiles(filesArray, directory) {
      const promises = [];
      for await (const name of filesArray) {
        let prom = new Promise(function(resolve, reject) {
            let work = function(filename) {
                getParentDirectoryHandle(filename, directory).then(parentDirHandle => {
                    parentDirHandle.removeEntry(filename).then(() => {
                        resolve(true);
                    }).catch(e => {
                        if (e.toString().startsWith("NotFoundError") || e.toString().startsWith("NoModificationAllowedError")) {
                            resolve(true);
                        } else {
                            console.log(e);
                            resolve(true);
                        }
                    });
                });
            };
            work(name, 0);
        });
        promises.push(prom);
      }
      return Promise.all(promises);
}
function clearOPFSKV(directory) {
    let future = peergos.shared.util.Futures.incomplete();
    rootDirectory.removeEntry(directory, { recursive: true }).then(() => {
        future.complete(true)
    });
    return future;
}
function getParentDirectoryHandle(filename, directory) {
    let blockFolder = filename.substring(filename.length - 3, filename.length - 1);
    return rootDirectory.getDirectoryHandle(directory, { create: true })
        .then(dirHandle =>
            dirHandle.getDirectoryHandle(blockFolder, { create: true }));
}
function getParentDirectoryHandleReadOnly(filename, directory) {
    let blockFolder = filename.substring(filename.length - 3, filename.length - 1);
    return rootDirectory.getDirectoryHandle(directory, { create: false })
        .then(dirHandle =>
            dirHandle.getDirectoryHandle(blockFolder, { create: false }));
}
function getFileHandle(filename, directory) {
    return getParentDirectoryHandleReadOnly(filename, directory)
        .then(blockDirHandle =>
            blockDirHandle.getFileHandle(filename));
}
function getFileHandleCreateIfNecessary(filename, directory) {
    return getParentDirectoryHandle(filename, directory)
        .then(blockDirHandle =>
            blockDirHandle.getFileHandle(filename, { create: true }));
}
let pendingWrites = new Map(); //key: String, value: byte[]
let pendingReads = new Map(); //key: String, value: Future
let waitingForPendingRead = new Map(); //key: String, value: Future[]
let recentReadCache = new Map(); //key: String, value: byte[]
function setOPFSKV(filename, value, directory) {
    let future = peergos.shared.util.Futures.incomplete();
    let alreadyWritten = pendingWrites.get(filename);
    if (alreadyWritten != null) {
        future.complete(true);
    } else {
        pendingWrites.set(filename, value)
        getFileHandleCreateIfNecessary(filename, directory).then(file => {
          writeFileContents(file, value).thenApply(done => {
                if (done) {
                    setTimeout(() => {
                      pendingWrites.delete(filename);
                    }, 5000);
                } else {
                    pendingWrites.delete(filename);
                }
                future.complete(done);
          });
        }).catch(e => {
            console.log('setOPFSKV error: ' + e);
            future.complete(false);
        });
    }
    return future;
}
function resolveWaiting(filename) {
    let waitList = waitingForPendingRead.get(filename);
    if (waitList.length > 0) {
        const pendingReadFuture = pendingReads.get(filename);
        pendingReadFuture.thenApply(res => {
            pendingReads.delete(filename);
            waitingForPendingRead.delete(filename);
            let waitLength = waitList.length;
            for(var i = 0; i < waitLength; i++) {
                let waitingFuture = waitList[i];
                waitingFuture.complete(res);
            }
            if (waitLength > 1 && res != null) {
                recentReadCache.set(filename, res);
                setTimeout(() => {recentReadCache.delete(filename);}, 10000);
            }
        });
    } else {
        pendingReads.delete(filename);
        waitingForPendingRead.delete(filename);
    }
}
function getOPFSKV(filename, directory) {
    let future = peergos.shared.util.Futures.incomplete();
    const pending = pendingWrites.get(filename);
    if (pending != null) {
        future.complete(pending);
    } else {
        const recentCachedResult = recentReadCache.get(filename);
        if (recentCachedResult != null) {
            future.complete(recentCachedResult);
        } else {
            const pendingReadFuture = pendingReads.get(filename);
            if (pendingReadFuture != null) {
                let waitList = waitingForPendingRead.get(filename);
                waitList.push(future);
            } else {
                pendingReads.set(filename, future)
                waitingForPendingRead.set(filename, []);
                getFileHandle(filename, directory).then(file => {
                    readFileContents(file).thenApply(contents => {
                        if (contents == null) {
                            console.log('unable to read opfs file contents: ' + filename);
                            future.complete(null);
                            resolveWaiting(filename, 0);
                        } else {
                            let data = new Int8Array(contents);
                            if (data.byteLength == 0) { //file has been created, but contents not written yet
                                console.log('cache miss in directory: ' + directory);
                                future.complete(null);
                                resolveWaiting(filename, 0);
                            } else {
                                future.complete(data);
                                resolveWaiting(filename, 0);
                            }
                        }
                    });
                }).catch(e => {
                    future.complete(null);
                    resolveWaiting(filename, 0);
                });
            }
        }
    }
    return future;
}
function valuesOPFSKV(directory) {
    let future = peergos.shared.util.Futures.incomplete();
    rootDirectory.getDirectoryHandle(directory, { create: true }).then(dirHandle => {
        getFilesMetadata(dirHandle).then(values => {
            future.complete(values);
        });
    });
    return future;
}
function readFileContents(fileHandle) {
    let future = peergos.shared.util.Futures.incomplete();
    fileHandle.getFile().then(file => {
        file.arrayBuffer().then(contents => {
            future.complete(contents);
        }).catch(e2 => {
            console.log("unexpected file read exception: " + e2);
            future.complete(null);
        });
    }).catch(e => {
        console.log('readFileContents error: ' + e);
        future.complete(null);
    });
    return future;
}
function writeFileContents(file, value) {
    let future = peergos.shared.util.Futures.incomplete();
    file.createWritable().then(writableStream => {
        writableStream.write(value).then( () => {
            writableStream.close().then( () => {
                future.complete(true);
            }).catch(e1 => {
                console.log('writableStream.close error: ' + e1);
                future.complete(false);
            });
        }).catch(e2 => {
            console.log('writableStream.write error: ' + e2);
            future.complete(false);
        });
    }).catch(e3 => {
        console.log('file.createWritable error: ' + e3);
        future.complete(false);
    });
    return future;
}
async function getFilesMetadata(directoryHandle) {
    const filesMetadata = [];
    for await (const stats of getFileStatsRecursively(directoryHandle)) {
        filesMetadata.push(stats);
    }
    return filesMetadata;
}
async function* getFileStatsRecursively(entry) { //https://developer.mozilla.org/en-US/docs/Web/API/FileSystemDirectoryHandle
  if (entry.kind === "file") {
    const file = await entry.getFile();
    if (file !== null) {
        let json = {key: file.name, l: file.size, t: file.lastModified};
        yield json;
    }
  } else if (entry.kind === "directory") {
    for await (const handle of entry.values()) {
      yield* getFileStatsRecursively(handle);
    }
  }
}
/*
mobile browsers - not confirmed to work and difficult to debug.
*/
function isOPFSAvailable() {
    let future = peergos.shared.util.Futures.incomplete();
    try {
        let isMobile = /Mobi|Android/i.test(navigator.userAgent); // https://stackoverflow.com/a/24600597
        let isLinuxOnFirefox = navigator.userAgent.search('Linux')!==-1 && navigator.userAgent.search('X11')!==-1
            && navigator.userAgent.toLowerCase().indexOf("firefox") > -1;
        if (!isMobile && !isLinuxOnFirefox) {
            navigator.storage.getDirectory().then(root => {
                if (rootDirectory == null) {
                    rootDirectory = root;
                }
                console.log('OPFS available');
                future.complete(true);
            }).catch(e => {
                console.log('OPFS not available:' + e);
                future.complete(false);
            });
        } else {
            console.log('OPFS support not currently available for your browser');
            future.complete(false);
        }
    } catch (e) {
        future.complete(false);
    }
    return future;
}
//Firefox private mode does not support IndexedDB.  https://bugzilla.mozilla.org/show_bug.cgi?id=781982
function isIndexedDBAvailable() {
    let future = peergos.shared.util.Futures.incomplete();
    if (navigator.userAgent.toLowerCase().indexOf("firefox") > -1
        || navigator.userAgent.toLowerCase().indexOf("iphone") > -1){
        //console.log("Firefox")
        try {
          var db = indexedDB.open("IsPBMode");
          db.onerror = function() {
                future.complete(false);
          };
          db.onsuccess = function() {
                console.log('IndexedDB available');
                future.complete(true);
          };
        }
        catch(err) {
            future.complete(false);
        }
    } else {
        console.log('IndexedDB available');
        future.complete(true);
    }
    return future;
}
var blockStoreCache;
var pointerStoreCache;
var batStoreCache;
var accountStoreCache;
var pkiStoreCache;
var rootKeyCache;
let SAFARI_CACHE_SIZE = 1024 * 1024 * 700;
let DEFAULT_CACHE_SIZE = 200 * 1024 * 1024;

function bindCacheStore(storeCache) {
    blockStoreCache = storeCache;
}
function isCachingAvailable() {
    return blockStoreCache.isCachingEnabled;
}
function getCurrentCacheSizeMiB() {
    return blockStoreCache.maxSizeBytes /1024 /1024;
}
function getCurrentDesiredCacheSize() {
    return blockStoreCache.desiredCacheSize /1024/1024;
}
function getDesiredCacheSize() {
    let future = peergos.shared.util.Futures.incomplete();
    getIDBKV("desiredSize", blockStoreCache.cacheDesiredSizeStore).then((val) => {
        if (val == null || val == -1) {
            future.complete(DEFAULT_CACHE_SIZE);
        } else if(val == 0 && isSafariTest()) {
            future.complete(SAFARI_CACHE_SIZE);
        } else {
            future.complete(val);
        }
    });
    return future;
}
function setDesiredCacheSize(desiredSize) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    if (!blockStoreCache.isCachingEnabled) {
        future.complete(true);
    } else {
        setIDBKV("desiredSize", desiredSize, blockStoreCache.cacheDesiredSizeStore).then(() => {
            future.complete(true);
        }).catch(err => {
            console.error("unable to update desired size!", err.message);
            clearCacheFully(blockStoreCache, function() {
                setIDBKV("desiredSize", desiredSize, blockStoreCache.cacheDesiredSizeStore).then(() => {
                    future.complete(true);
                }).catch(err => {
                    future.complete(true);
                });
            });
        });
    }
    return future;
}
function modifyCacheSize(newCacheSizeMiB) {
    let future = peergos.shared.util.Futures.incomplete();
    if (window.location.hostname == "localhost") {
        // the local server's config api needs the token the app hands this page (local-auth.js)
        window.peergosLocalAuth.headers().then(headers => new Promise(function(resolve, reject) {
	    var req = new XMLHttpRequest();
	    req.open('POST', "peergos/v0/config/cache/set-size-mb?size="+newCacheSizeMiB);
	    for (const name in headers)
	        req.setRequestHeader(name, headers[name]);
            req.responseType = 'json';
	    
	    req.onload = function() {
                // This is called even on 404 etc
                // so check the status
                if (req.status == 200) {
		    resolve(true);
                }
                else {
		    try {
                        let trailer = req.getResponseHeader("Trailer");
                        if (trailer == null) {
                            reject('Unexpected error from server. Status code: ' + req.status);
                        } else {
                            reject(decodeURIComponent(trailer.replace(/\+/g, ' ')));
                        }
		    } catch (e) {
		        reject(e);
		    }
                }
	    };
	    
	    req.onerror = function(e) {
                future.completeExceptionally(new java.net.ConnectException("Unable to connect"));
	    };
            
            req.ontimeout = function() {
                reject(Error("Network timeout"));
            };
            
	    req.send(new Int8Array(0));
        })).then(function(result, err) {
            if (err != null)
                future.completeExceptionally(java.lang.Throwable.of(err));
            else
                future.complete(result);
        }, function(err) {
	    future.completeExceptionally(java.lang.Throwable.of(err)); 
        })
        return future;
    }
    let newSizeBytes = newCacheSizeMiB * 1024 * 1024;
    if (!blockStoreCache.isCachingEnabled) {
        future.complete(true);
    } else {
        setDesiredCacheSize(newSizeBytes).thenApply(done => {
            blockStoreCache.desiredCacheSize = newSizeBytes;
            if (newSizeBytes == 0) {
                clearCacheFully(blockStoreCache, function() {
                    clearPointerCacheFully(pointerStoreCache, function() {
                        blockStoreCache.maxSizeBytes = 0;
                        future.complete(true);
                    });
                });
            } else if (newSizeBytes < blockStoreCache.maxSizeBytes) { //less than current max
                blockStoreCache.maxSizeBytes = newSizeBytes;
                if (triggerEviction(blockStoreCache)) {
                    evictLRU(blockStoreCache, function() {future.complete(true)});
                } else {
                    future.complete(true);
                }
            } else {
                blockStoreCache.maxSizeBytes = newSizeBytes;
                future.complete(true);
            }
        });
    }
    return future;
}

function getBrowserStorageUsage() {
    if (navigator.storage && navigator.storage.estimate) {
        return navigator.storage.estimate().then(quota => quota.usage);
    } else {
        let prom = new Promise(function(resolve, reject) { resolve(0)});
        return prom;
    }
}
function isSafariTest() {
    let test =
        /constructor/i.test(window.HTMLElement) ||
        (function (p) {
        return p.toString() === "[object SafariRemoteNotification]";
        })(!window["safari"] || safari.pushNotification);
    return test;
}
function getBrowserStorageQuota() {
    if (window.location.hostname == "localhost") {
        return window.peergosLocalAuth.headers().then(headers => new Promise(function(resolve, reject) {
	    var req = new XMLHttpRequest();
	    req.open('POST', "peergos/v0/config/cache/get-size");
	    for (const name in headers)
	        req.setRequestHeader(name, headers[name]);
            req.responseType = 'json';
	    
	    req.onload = function() {
                // This is called even on 404 etc
                // so check the status
                if (req.status == 200) {
		    let r = typeof req.response === "string" ? JSON.parse(req.response) : req.response;
		    resolve(r.size*1024*1024);
                }
                else {
		    try {
                        let trailer = req.getResponseHeader("Trailer");
                        if (trailer == null) {
                            reject('Unexpected error from server. Status code: ' + req.status);
                        } else {
                            reject(decodeURIComponent(trailer.replace(/\+/g, ' ')));
                        }
		    } catch (e) {
		        reject(e);
		    }
                }
	    };
	    
	    req.onerror = function(e) {
                reject(Error("Unable to connect"));
	    };
            
            req.ontimeout = function() {
                reject(Error("Network timeout"));
            };
            
	    req.send(new Int8Array(0));
        }));
    }
    if (navigator.storage && navigator.storage.estimate) {
        return navigator.storage.estimate().then(quota => quota.quota);
    } else {

        let prom = new Promise(function(resolve, reject) { resolve(isSafariTest() ? SAFARI_CACHE_SIZE : 0)});
        return prom;
    }
}
function calculateCacheSize(maxSizeBytes, maxBrowserStorageBytes, desiredCacheSize) {
    if (maxBrowserStorageBytes == 0) {
        return 0;//no cache
    } else if (maxSizeBytes <= 0) {
        if (desiredCacheSize > -1 && desiredCacheSize < maxBrowserStorageBytes) {
            return desiredCacheSize;
        } else {
            return maxBrowserStorageBytes;
        }
    } else {
        let newLimit  = maxSizeBytes > maxBrowserStorageBytes ? maxBrowserStorageBytes : maxSizeBytes;
        if (desiredCacheSize > -1 && desiredCacheSize < maxBrowserStorageBytes && desiredCacheSize < newLimit) {
            return desiredCacheSize;
        } else {
            return newLimit;
        }
    }
}
function triggerEviction(cache) {
    if (!cache.isCachingEnabled) {
        return false;
    }
    //above 90% of max
    return (cache.currentCacheSize / cache.maxSizeBytes) * 100.0 > 90.0
        || (cache.enablePolicyEvictOnBlockCount && cache.currentCacheBlockCount > cache.MAX_CACHE_BLOCKS);
}
function reclaim(cache) {
    //80% of max
    return Math.floor(cache.maxSizeBytes / 100 * 80);
}
function evictLRU(cache, callback) {
    if (!cache.isCachingEnabled) {
        return;
    }
    if (cache.evicting) {
        return;
    }
    cache.evicting = true;
    var cacheSize = cache.currentCacheSize;
    var cacheBlockCount = cache.currentCacheBlockCount;
    let toDelete = [];
    let newLimit = reclaim(cache);
    let isOverBlockCountLimit = (cache.enablePolicyEvictOnBlockCount && cache.currentCacheBlockCount > cache.MAX_CACHE_BLOCKS);
    let newBlockCountLimit = isOverBlockCountLimit ? cache.MAX_CACHE_BLOCKS - 1000 : cache.MAX_CACHE_BLOCKS;
    if (!isOverBlockCountLimit && cacheSize <= newLimit) {
        callback();
        cache.evicting=false;
    } else {
        let sorted = cache.cacheMetadataArray.slice().sort((a, b) => a.t < b.t);
        for(var i=0; i < sorted.length; i++) {
            cacheSize = cacheSize - sorted[i].l;
            toDelete.push(sorted[i].key);
            cacheBlockCount = cacheBlockCount - 1;
            if (cacheSize <= newLimit && cacheBlockCount <= newBlockCountLimit) {
                cache.currentCacheSize = cacheSize;
                cache.currentCacheBlockCount = cacheBlockCount;
                break;
            }
        }
        for (var i=0; i < toDelete.length; i++) {
            sorted.splice(sorted.findIndex(v => v.key === toDelete[i]), 1);
            try {
                delete cache.cacheMetadataRefs['k' + toDelete[i]];
            } catch(e) {}
        }
        cache.cacheMetadataArray = sorted;
        if (cache.isOpfsCachingEnabled) {
           delManyOPFSKV(toDelete, cache.cacheStore)
                .thenApply(() => { callback();cache.evicting=false;});
        } else {
            delManyIDBKV(toDelete, cache.cacheStore)
                .then(() => {
                    delManyIDBKV(toDelete, cache.cacheStoreMetadata)
                        .then(() => { callback();cache.evicting=false;})
                        .catch((err) => {
                            console.log("block cache metadata evict error:" + err);
                            clearCacheFully(cache, function(){callback();cache.evicting=false;});
                        });
                }).catch((err) => {
                    console.log("block cache evict error:" + err);
                    clearCacheFully(cache, function(){callback();cache.evicting=false;});
            });
        }
    }
}
function createBlockCacheMetadataRecord(key, blockLength) {
    let now = new Date();
    let length = blockLength + (key.length * 2);
    let json = {key: key, l: length, t: now.getTime()};
    var record = JSON.stringify(json);
    json.l = length + record.length;//close enough
    return json;
}
//public native CompletableFuture<Boolean> put(Cid hash, byte[] data);
function putIntoCacheProm(hash, data) {
    let future = peergos.shared.util.Futures.incomplete();
    if (this.maxSizeBytes == 0 || !this.isCachingEnabled) {
        future.complete(true);
    } else {
        let that = this;
        let key = hash.toString();
        if (this.isOpfsCachingEnabled) {
            if (data.byteLength == 0) {
                console.log("OPFS: attempt to write 0 byte data. hash:" + key);
                future.complete(true); //We don't want to force .exceptionally() handling and OPFS is just a cache, so .get() can return empty.
            } else {
                setOPFSKV(key, data, this.cacheStore).thenApply(() => {
                    that.currentCacheSize = that.currentCacheSize + data.byteLength;
                    let now = new Date();
                    let metaData = {key: key, l: data.byteLength, t: now.getTime()};
                    let length = that.cacheMetadataArray.length;
                    that.cacheMetadataArray.push(metaData);
                    that.cacheMetadataRefs['k'+metaData.key] = that.cacheMetadataArray[length];
                    that.currentCacheBlockCount = that.currentCacheBlockCount + 1;
                    if (triggerEviction(this)) {
                        evictLRU(this, function() {future.complete(true)});
                    } else {
                        future.complete(true);
                    }
                });
            }
        } else {
            setIDBKV(key, data, this.cacheStore).then(() => {
                let metaData = createBlockCacheMetadataRecord(key, data.byteLength);
                that.currentCacheSize = that.currentCacheSize + metaData.l;
                setIDBKV(key, JSON.stringify(metaData), that.cacheStoreMetadata).then(() => {
                    let length = that.cacheMetadataArray.length;
                    that.cacheMetadataArray.push(metaData);
                    that.cacheMetadataRefs['k'+metaData.key] = that.cacheMetadataArray[length];
                    that.currentCacheBlockCount = that.currentCacheBlockCount + 1;
                    if (triggerEviction(this)) {
                        evictLRU(this, function() {future.complete(true)});
                    } else {
                        future.complete(true);
                    }
                }).catch(err => {
                    delIDBKV(key, that.cacheStore).then(() => {
                        future.complete(true);
                    });
                });
            }).catch(err => {
                evictLRU(blockStoreCache, function() {future.complete(true)});
            });
        }
    }
    return future;
}
function noop() {
}
//public native CompletableFuture<Optional<byte[]>> get(Cid hash);
function getFromCacheProm(hash) {
    let future = peergos.shared.util.Futures.incomplete();
    return getFromCachePromWithRetry(this, future, hash);
}
function getFromCachePromWithRetry(context, future, hash) {
    let that = context;
    // a cache read that never completes stalls the whole download that asked for the block,
    // so every path here has to end in a completed future - a miss is always safe
    let miss = (err) => {
        if (err != null)
            console.log('block cache read failed: ' + err);
        future.complete(peergos.client.JsUtil.emptyOptional());
    };
    if (!that.isCachingEnabled) {
        miss(null);
    } else {
        let key = hash.toString();
        if (that.isOpfsCachingEnabled) {
            getOPFSKV(key, that.cacheStore).thenApply((val) => {
                if (val == null) {
                    miss(null);
                } else {
                    try {
                        try {
                            let now = new Date();
                            that.cacheMetadataRefs['k'+key].t = now.getTime();
                        } catch(e) {}
                        future.complete(peergos.client.JsUtil.optionalOf(convertToByteArray(val)));
                    } catch (e) {
                        miss(e);
                    }
                }
            }).exceptionally(t => {
                miss(t);
                return null;
            });
        } else {
            getIDBKV(key, that.cacheStore).then((val) => {
                if (val == null) {
                    miss(null);
                } else {
                    setTimeout(() => {
                        let metaData = createBlockCacheMetadataRecord(key, val.length);
                        setIDBKV(key, JSON.stringify(metaData), that.cacheStoreMetadata).then(() => {
                            try {
                                let now = new Date();
                                that.cacheMetadataRefs['k'+key].t = now.getTime();
                            } catch(e) {}
                        }).catch(err => {
                            noop();
                        });
                    });
                    future.complete(peergos.client.JsUtil.optionalOf(convertToByteArray(val)));
                }
            }).catch(err => {
                miss(err);
            });
        }
    }
    return future;
}
//public native boolean hasBlock(Cid hash);
function hasBlockInCache(hash) {
    return this.cacheEntrySizes.get(hash.toString()) != null;
}
//public native CompletableFuture<Boolean> clear();
function clearCache() {
    let future = peergos.shared.util.Futures.incomplete();
    if (cache.isCachingEnabled) {
        clearCacheFully(this, function() {
            future.complete(true);
        });
    } else {
        future.complete(true);
    }
    return future;
}
function removeIndexedDBIfExists() {
    let future = peergos.shared.util.Futures.incomplete();
    let cacheStore = createStoreIDBKV('data', 'keyval');
    let cacheStoreMetadata = createStoreIDBKV('metadata', 'keyval');
    clearIDBKV(cacheStore).then((res1) => {
        clearIDBKV(cacheStoreMetadata).then((res2) => {
            future.complete(true);
        });
    });
    return future;
}
function clearCacheFully(cache, func) {
    if (cache.isCachingEnabled) {
        cache.cacheMetadataArray = [];
        cache.cacheMetadataRefs = {};
        cache.currentCacheSize = 0;
        if (cache.isOpfsCachingEnabled) {
            clearOPFSKV(cache.cacheStore).thenApply((res2) => func());
        } else {
            clearIDBKV(cache.cacheStore).then((res1) => {
                clearIDBKV(cache.cacheStoreMetadata).then((res2) => func());
            });
        }
    } else {
        func();
    }
}

var pointerCache = {
    NativeJSPointerCache: function() {
    this.cachePointerStore = createStoreIDBKV('pointers', 'keyval');
    this.cachePointerStoreMetadata = createStoreIDBKV('pmetadata', 'keyval');
    this.cachePointerMetadataArray = [];
    this.cachePointerRefs = {};
    this.maxItems = 2000;
    this.currentCacheSize = 0;
    this.evicting = false;
    this.isCachingEnabled = false;
    this.init = function init(maxItems) {
        let that = this;
        bindPointerCacheStore(that);
        isIndexedDBAvailable().thenApply(function(isCachingEnabled) {
            that.isCachingEnabled = isCachingEnabled;
            if (isCachingEnabled) {
                valuesIDBKV(that.cachePointerStoreMetadata).then((values) => {
                    values.forEach((value, idx) => {
                        let json = JSON.parse(value);
                        that.cachePointerMetadataArray.push(json);
                        that.cachePointerRefs['k'+json.key] = that.cachePointerMetadataArray[idx];
                    });
                    that.currentCacheSize = values.length;
                    console.log('Pointer Cache. Objects:' + that.currentCacheSize);
                });
            }
        });
    };
	this.put = putIntoPointerCacheProm;
	this.get = getFromPointerCacheProm;
    }
};

function bindPointerCacheStore(storeCache) {
    pointerStoreCache = storeCache;
}
function triggerPointerCacheEviction(cache) {
    //above 90% of max
    return (cache.currentCacheSize / cache.maxItems) * 100.0 > 90.0;
}
function reclaimPointerCache(cache) {
    //80% of max
    return Math.floor(cache.maxItems / 100 * 80);
}
function evictPointerCacheLRU(cache, callback) {
    if (cache.evicting || !cache.isCachingEnabled) {
        return;
    }
    cache.evicting = true;
    let sorted = cache.cachePointerMetadataArray.slice().sort((a, b) => a.t < b.t);
    var cacheSize = cache.currentCacheSize;
    let toDelete = [];
    let newLimit = reclaimPointerCache(cache);
    if (cacheSize <= newLimit) {
        callback();
        cache.evicting=false;
    } else {
        for(var i=0; i < sorted.length; i++) {
            cacheSize--;
            toDelete.push(sorted[i].key);
            if (cacheSize <= newLimit) {
                cache.currentCacheSize = cacheSize;
                break;
            }
        }
        for (var i=0; i < toDelete.length; i++) {
            sorted.splice(sorted.findIndex(v => v.key === toDelete[i]), 1);
            try {
                delete cache.cachePointerRefs['k' + toDelete[i]];
            } catch(e) {}
        }
        cache.cachePointerMetadataArray = sorted;
        delManyIDBKV(toDelete, cache.cachePointerStore)
            .then(() => {
                delManyIDBKV(toDelete, cache.cachePointerStoreMetadata)
                    .then(() => { callback();cache.evicting=false;})
                    .catch((err) => {
                        console.log("pointer cache metadata evict error:" + err);
                        clearPointerCacheFully(cache, function(){callback();cache.evicting=false;});
                    });
            }).catch((err) => {
                console.log("pointer cache evict error:" + err);
                clearPointerCacheFully(cache, function(){callback();cache.evicting=false;});
        });
    }
}
//    public native CompletableFuture<Boolean> put(PublicKeyHash owner, PublicKeyHash writer, byte[] writerSignedBtreeRootHash);
function putIntoPointerCacheProm(owner, writer, writerSignedBtreeRootHash) {
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        future.complete(true);
    } else {
        let that = this;
        let key = owner.toString() + "-" + writer.toString();
        setIDBKV(key, writerSignedBtreeRootHash, this.cachePointerStore).then(() => {
            let now = new Date();
            let json = {key: key, t: now.getTime()};
            let value = JSON.stringify(json);
            that.currentCacheSize++;
            setIDBKV(key, value, that.cachePointerStoreMetadata).then(() => {
                let length = that.cachePointerMetadataArray.length;
                that.cachePointerMetadataArray.push(json);
                that.cachePointerRefs['k'+json.key] = that.cachePointerMetadataArray[length];
                if (triggerPointerCacheEviction(this)) {
                    evictPointerCacheLRU(this, function() {future.complete(true)});
                } else {
                    future.complete(true);
                }
            }).catch(err => {
                delIDBKV(key, that.cachePointerStore).then(() => {
                    future.complete(true);
                });
            });
        }).catch(err => {
            future.complete(true);
        });
    }
    return future;
}
//    public native CompletableFuture<Optional<byte[]>> get(PublicKeyHash owner, PublicKeyHash writer);
function getFromPointerCacheProm(owner, writer) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        future.complete(peergos.client.JsUtil.emptyOptional());
    } else {
        let key = owner.toString() + "-" + writer.toString();
        getIDBKV(key, this.cachePointerStore).then((val) => {
            if (val == null) {
                future.complete(peergos.client.JsUtil.emptyOptional());
            } else {
                setTimeout(() => {
                    let now = new Date();
                    let json = {key: key, t: now.getTime()};
                    setIDBKV(key, JSON.stringify(json), that.cachePointerStoreMetadata).then(() => {
                        try {
                            let now = new Date();
                            that.cachePointerRefs['k'+key].t = now.getTime();
                        } catch(e) {}
                    }).catch(err => {
                        noop();
                    });
                });
                future.complete(peergos.client.JsUtil.optionalOf(convertToByteArray(val)));
            }
        });
    }
    return future;
}
function clearPointerCacheFully(cache, func) {
    if (cache.isCachingEnabled) {
        cache.cachePointerMetadataArray = [];
        cache.currentCacheSize = 0;
        cache.cachePointerRefs = {};
        clearIDBKV(cache.cachePointerStore).then((res1) => {
            clearIDBKV(cache.cachePointerStoreMetadata).then((res2) => func());
        });
    } else {
        func();
    }
}

var batCache = {
    NativeJSBatCache: function() {
    this.cacheBatStore = createStoreIDBKV('bats', 'keyval');
    this.isCachingEnabled = false;
    this.init = function init() {
        let that = this;
        bindBatCacheStore(that);
        isIndexedDBAvailable().thenApply(function(isCachingEnabled) {
            that.isCachingEnabled = isCachingEnabled;
            if (isCachingEnabled) {
                valuesIDBKV(that.cacheBatStore).then((values) => {
                    console.log('Bat Cache. Objects:' + values.length);
                });
            }
        });
    };
	this.setUserBats = setUserBatsIntoCacheProm;
	this.getUserBats = getUserBatsFromCacheProm;
    }
};

function bindBatCacheStore(storeCache) {
    batStoreCache = storeCache;
}
//        public native CompletableFuture<Boolean> setUserBats(String username, byte[] serialisedBats);
function setUserBatsIntoCacheProm(username, serialisedBats) {
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        future.complete(true);
    } else {
        let that = this;
        setIDBKV(username, serialisedBats, this.cacheBatStore).then(() => {
            future.complete(true);
        }).catch(err => {
            future.complete(true);
        });
    }
    return future;
}

//    public native CompletableFuture<byte[]> getUserBats(String username);
function getUserBatsFromCacheProm(username) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        future.complete(null);
    } else {
        getIDBKV(username, this.cacheBatStore).then((val) => {
            if (val == null) {
                future.complete(null);
            } else {
                future.complete(convertToByteArray(val));
            }
        });
    }
    return future;
}

function clearBatCacheFully(func) {
    if (batStoreCache.isCachingEnabled) {
        clearIDBKV(batStoreCache.cacheBatStore).then(res => func());
    } else {
        func();
    }
}

function getRootKeyEntryFromCacheProm() {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    isIndexedDBAvailable().thenApply(function(isCachingEnabled) {
        if (isCachingEnabled) {
            that.rootKeyCache = createStoreIDBKV('rootKey', 'keyval');
            getIDBKV('rootKey', that.rootKeyCache).then((val) => {
                if (val == null) {
                    future.complete(null);
                } else {
                    decodeRootKey(val, future);
                }
            }).catch(err => future.completeExceptionally(java.lang.Throwable.of(err)));
        } else {
            let val = window.localStorage.getItem('logindata-rootKey');
            if (val == null) {
                future.complete(null);
            } else {
                decodeRootKey(val, future);
            }
        }
    });
    return future;
}
function decodeRootKey(val, future) {
    let json = JSON.parse(val);
    let storedUsername = json.username;
    let binary = window.atob(json.rootKey);
    var data = new Int8Array(binary.length);
    for (var i = 0; i < binary.length; i++) {
        data[i] = binary.charCodeAt(i);
    }
    let storedRootKey =  convertToByteArray(data);
    future.complete({username: storedUsername, rootKey: storedRootKey, salt: json.salt});
}
function setRootKeyIntoCacheProm(username, rootKeySerialised, network) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    // kept with the account's salt, which a password change replaces
    peergos.shared.user.UserContext.getLoginSalt(username, network).exceptionally(t => null)
    .thenCompose(salt => isIndexedDBAvailable().thenApply(function(isCachingEnabled) {
        let encodedRootKey = encodeRootKey(username, rootKeySerialised, salt);
        if (isCachingEnabled) {
            that.rootKeyCache = createStoreIDBKV('rootKey', 'keyval');
            setIDBKV('rootKey', encodedRootKey, that.rootKeyCache).then(() => {
                future.complete(true);
            }).catch(err => {
                future.complete(false);
            });
        } else {
            window.localStorage.setItem('logindata-rootKey', encodedRootKey);
            future.complete(true);
        }
    }));
    return future;
}
function encodeRootKey(username, rootKeySerialised, salt) {
    let json = {};
    json.username = username;
    json.salt = salt;
    var str = "";
    for (let i = 0; i < rootKeySerialised.byteLength; i++) {
        str = str + String.fromCharCode(rootKeySerialised[i] & 0xff);
    }
    json.rootKey = window.btoa(str);
    let asStr = JSON.stringify(json);
    return asStr;
}
function clearRootKeyCacheFully(func) {
    if (rootKeyCache != null) {
        clearIDBKV(rootKeyCache).then(res => func(), failed => {
            console.log(failed);
            func(false);
        });
    } else {
        window.localStorage.removeItem('logindata-rootKey');
        func();
    }
}

var accountCache = {
    NativeJSAccountCache: function() {
    this.cacheAccountStore = createStoreIDBKV('account', 'keyval');
    this.isCachingEnabled = false;
    this.offlineAccess = true;
    this.init = function init() {
        let that = this;
        bindAccountCacheStore(that);
        that.known = isIndexedDBAvailable().thenApply(function(isCachingEnabled) {
            that.isCachingEnabled = isCachingEnabled;
        });
    };
    // Each waits for that answer. A first sign-in can be quicker than it, and what it saved then went to
    // localStorage, where the next start doesn't look when there is a database.
    const onceKnown = f => function(...args) { return this.known.thenCompose(() => f.apply(this, args)); };
	this.setLoginData = onceKnown(setLoginDataIntoCacheProm);
	this.remove = onceKnown(removeLoginDataFromCacheProm);
	this.getEntryData = onceKnown(getEntryDataFromCacheProm);
    }
};

// kept apart from the logindata- keys, which are cleared on logout: the device is still known after one
var deviceTokens = {
    NativeJSDeviceTokens: function() {
        this.get = function(username) {
            try {
                return window.localStorage.getItem('devicetoken-' + username);
            } catch (e) {
                return null;
            }
        };
        this.set = function(username, token) {
            try {
                window.localStorage.setItem('devicetoken-' + username, token);
            } catch (e) {}
        };
    }
};

function bindAccountCacheStore(storeCache) {
    accountStoreCache = storeCache;
}
//      public native CompletableFuture<Boolean> setLoginData(String key, byte[] entryPoints);
function setLoginDataIntoCacheProm(key, entryPoints) {
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        let encodedEntryPoints = encodeEntryPoints(entryPoints);
        window.localStorage.setItem('logindata-' + key, encodedEntryPoints);
        future.complete(true);
    } else {
        let that = this;
        setIDBKV(key, entryPoints, this.cacheAccountStore).then(() => {
            future.complete(true);
        }).catch(err => {
            future.complete(true);
        });
    }
    return future;
}
function encodeEntryPoints(entryPoints) {
    var str = "";
    for (let i = 0; i < entryPoints.byteLength; i++) {
        str = str + String.fromCharCode(entryPoints[i] & 0xff);
    }
    return window.btoa(str);
}
function removeLoginDataFromCacheProm(key) {
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        window.localStorage.removeItem('logindata-' + key);
        future.complete(true);
    } else {
        let that = this;
        delIDBKV(key, this.cacheAccountStore).then(() => {
            future.complete(true);
        }).catch(err => {
            future.complete(true);
        });
    }
    return future;
}

//      public native CompletableFuture<byte[]> getEntryData(String key);
function getEntryDataFromCacheProm(key) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        let val = window.localStorage.getItem('logindata-' + key);
        if (val == null) {
            future.complete(null);
        } else {
            decodeEntryData(val, future);
        }
    } else {
        getIDBKV(key, this.cacheAccountStore).then((val) => {
            if (val == null) {
                future.complete(null);
            } else {
                future.complete(convertToByteArray(val));
            }
        });
    }
    return future;
}

function directGetEntryDataFromCacheProm(key) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    isIndexedDBAvailable().thenApply(function(isCachingEnabled) {
        if (!isCachingEnabled) {
            let val = window.localStorage.getItem('logindata-' + key);
            if (val == null) {
                future.complete(null);
            } else {
                decodeEntryData(val, future);
            }
        } else {
            let accountStoreCache = createStoreIDBKV('account', 'keyval');
            getIDBKV(key, accountStoreCache).then((val) => {
                if (val == null) {
                    future.complete(null);
                } else {
                    future.complete(convertToByteArray(val));
                }
            }).catch(err => future.completeExceptionally(java.lang.Throwable.of(err)));
        }
    });
    return future;
}
function decodeEntryData(val, future) {
    let binary = window.atob(val);
    var data = new Int8Array(binary.length);
    for (var i = 0; i < binary.length; i++) {
        data[i] = binary.charCodeAt(i);
    }
    future.complete(convertToByteArray(data));
}
function clearAccountCacheFully(func) {
    if (accountStoreCache.isCachingEnabled) {
        clearIDBKV(accountStoreCache.cacheAccountStore).then(res => func());
    } else {
        for (var i = 0; i < window.localStorage.length; i++) {
            let key = window.localStorage.key(i);
            if (key.startsWith('logindata-')) {
                window.localStorage.removeItem('logindata-' + key);
            }
        }
        func();
    }
}

var pkiCache = {
    NativeJSPkiCache: function() {
    this.cachePkiStore = createStoreIDBKV('pki', 'keyval');
    this.cachePkiOwnerToUsernameStore = createStoreIDBKV('pkiOwnerToUsername', 'keyval');
    this.isCachingEnabled = false;
    this.init = function init() {
        let that = this;
        bindPkiCacheStore(that);
        isIndexedDBAvailable().thenApply(function(isCachingEnabled) {
            that.isCachingEnabled = isCachingEnabled;
        });
    };
	this.getChain = getChainFromCacheProm;
	this.setChain = setChainIntoCacheProm;
	this.getUsername = getUsernameFromCacheProm;
    }
};

function bindPkiCacheStore(storeCache) {
    pkiStoreCache = storeCache;
}

//    public native CompletableFuture<Boolean> setChain(String username, String[] serialisedUserPublicKeyLinkChain, String serialisedOwner);
function setChainIntoCacheProm(username, serialisedUserPublicKeyLinkChain, serialisedOwner) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        future.complete(true);
    } else {
        let that = this;
        let jsChain = [];
        for(var i = 0; i < serialisedUserPublicKeyLinkChain.length; i++) {
            jsChain.push(serialisedUserPublicKeyLinkChain[i]);
        }
        setIDBKV(username, jsChain, this.cachePkiStore).then(() => {
            setIDBKV(serialisedOwner, username, that.cachePkiOwnerToUsernameStore).then(() => {
                future.complete(true);
            }).catch(err => {
                delIDBKV(username, that.cachePkiStore).then(() => {
                    future.complete(true);
                });
            });
        }).catch(err => {
            future.complete(true);
        });
    }
    return future;
}

//    public native CompletableFuture<List<String>> getChain(String username);
function getChainFromCacheProm(username) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        future.complete(peergos.client.JsUtil.emptyList());
    } else {
        getIDBKV(username, this.cachePkiStore).then((val) => {
            if (val == null) {
                future.complete(peergos.client.JsUtil.emptyList());
            } else {
                future.complete(peergos.client.JsUtil.asList(val));
            }
        });
    }
    return future;
}

//    public native CompletableFuture<String> getUsername(String serialisedPublicKeyHash);
function getUsernameFromCacheProm(serialisedPublicKeyHash) {
    let that = this;
    let future = peergos.shared.util.Futures.incomplete();
    if (!this.isCachingEnabled) {
        future.complete("");
    } else {
        getIDBKV(serialisedPublicKeyHash, this.cachePkiOwnerToUsernameStore).then((username) => {
            if (username == null) {
                future.complete("");
            } else {
                future.complete(username);
            }
        });
    }
    return future;
}

function clearPkiCacheFully(func) {
    if (pkiStoreCache.isCachingEnabled) {
        clearIDBKV(pkiStoreCache.cachePkiStore).then(res => {
            clearIDBKV(pkiStoreCache.cachePkiOwnerToUsernameStore).then(res => {
                func();
            });
        });
    } else {
        func();
    }
}

function decodeUTF8(s) {
  var i, d = unescape(encodeURIComponent(s)), b = new Uint8Array(d.length);
  for (i = 0; i < d.length; i++) b[i] = d.charCodeAt(i);
  return b;
}

function decodeBase64(s) {
  if (typeof atob === 'undefined') {
    return new Uint8Array(Array.prototype.slice.call(new Buffer(s, 'base64'), 0));
  } else {
    var i, d = atob(s), b = new Uint8Array(d.length);
    for (i = 0; i < d.length; i++) b[i] = d.charCodeAt(i);
    return b;
  }
}

function hashToKeyBytesProm(username, password, algorithm) {
    var future = peergos.shared.util.Futures.incomplete();
    new Promise(function(resolve, reject) {
        var t1 = Date.now();
        var hash = sha256(decodeUTF8(password));
        var salt = decodeUTF8(username)
	if (algorithm.getType().value != 1)
	    throw "Unknown UserGenerationAlgorithm type: " + algorithm.getType();
	var memCost = algorithm.memoryCost;
	var cpuCost = algorithm.cpuCost;
	var outputBytes = algorithm.outputBytes;
	var parallelism = algorithm.parallelism;
	if (parallelism != 1)
	    throw "Unimplemented scrypt parallelism: " + parallelism;
	
        scrypt(hash, salt, memCost, cpuCost, outputBytes, 1000, function(keyBytes) {
            console.log("JS Scrypt complete in: "+ (Date.now()-t1)+"mS");
            var hashedBytes = decodeBase64(keyBytes);
            resolve(hashedBytes);
        }, 'base64');  
    }).then(function(result, err) {
        if (err != null)
            future.completeExceptionally(err);
        else
            future.complete(convertToByteArray(new Int8Array(result)));
    }, function(err) {
        // a browser short of memory refuses scrypt's 128 MB
        future.completeExceptionally(java.lang.Throwable.of(err));
    });
    return future;
}

function generateRandomBytes(len) {    
    var bytes = nacl.randomBytes(len);
    return convertToByteArray(new Int8Array(bytes));
}

function generateSecretbox(data, nonce, key) {
    var bytes = nacl.secretbox(new Uint8Array(data), new Uint8Array(nonce), new Uint8Array(key));
    return convertToByteArray(new Int8Array(bytes));
}

function generateSecretbox_open(cipher, nonce, key) {
    var bytes = nacl.secretbox.open(new Uint8Array(cipher), new Uint8Array(nonce), new Uint8Array(key));
    if(bytes === null) {
        throw "Invalid encryption!";
    }
    return convertToByteArray(new Int8Array(bytes.buffer, bytes.byteOffset, bytes.byteLength));
}

function generateCrypto_sign_open(signed, publicSigningKey) {
    var future = peergos.shared.util.Futures.incomplete();
    var bytes = nacl.sign.open(new Uint8Array(signed), new Uint8Array(publicSigningKey));
    if (bytes != null)
        future.complete(convertToByteArray(new Int8Array(bytes)));
    else
        future.completeExceptionally(java.lang.Throwable.of(Error("Invalid signature")));
    return future;
}

var derHeaderPublic = [48, 42, 48, 5, 6, 3, 43, 101, 112, 3, 33, 0];

function generateCrypto_sign_open_webcrypto(signed, publicSigningKey) {
    var future = peergos.shared.util.Futures.incomplete();
    let signature = signed.slice(0, 64);
    let encoded = signed.slice(64, signed.length);
    var spki = new Int8Array(44);
    for (var i=0; i < 12; i++)
        spki[i] = derHeaderPublic[i];
    for (var i=0; i < 32; i++)
        spki[12+i] = publicSigningKey[i];
    window.crypto.subtle.importKey("spki", spki, "Ed25519", false, ["verify"]).then(publicKey => {
        return window.crypto.subtle.verify(
            "Ed25519",
            publicKey,
            signature,
            encoded
        ).then(valid => {
            if (valid)
                future.complete(convertToByteArray(new Int8Array(encoded)));
            future.completeExceptionally(java.lang.Throwable.of(Error("Invalid signature")));
        });
    }).catch(t => {
        var bytes = nacl.sign.open(new Uint8Array(signed), new Uint8Array(publicSigningKey));
        if (bytes != null)
            future.complete(convertToByteArray(new Int8Array(bytes)));
        else
            future.completeExceptionally(java.lang.Throwable.of(Error("Invalid signature")));
    });
    return future;
}

var derHeader = [48, 46, 2, 1, 0, 48, 5, 6, 3, 43, 101, 112, 4, 34, 4, 32];

function generateCrypto_sign(message, secretSigningKey) {
    var future = peergos.shared.util.Futures.incomplete();
    var bytes = nacl.sign(new Uint8Array(message), new Uint8Array(secretSigningKey));
    future.complete(convertToByteArray(new Int8Array(bytes)));
    return future;
}

function generateCrypto_sign_webcrypto(message, secretSigningKey) {
    var future = peergos.shared.util.Futures.incomplete();
    var pkcs8der = new Int8Array(48);
    for (var i=0; i < 16; i++)
        pkcs8der[i] = derHeader[i];
    for (var i=0; i < 32; i++)
        pkcs8der[16+i] = secretSigningKey[i]; // first 32 bytes are the private key
    window.crypto.subtle.importKey("pkcs8", pkcs8der, "Ed25519", false, ["sign"]).then(secretKey => {
        return window.crypto.subtle.sign(
            "Ed25519",
            secretKey,
            message
        ).then(signature => {
            var res = new Int8Array(signature.byteLength + message.length);
            res.set(new Int8Array(signature));
            res.set(message, signature.byteLength);
            future.complete(convertToByteArray(res));
        });
    }).catch (e => {
        var bytes = nacl.sign(new Uint8Array(message), new Uint8Array(secretSigningKey));
        future.complete(convertToByteArray(new Int8Array(bytes)));
    });
    return future;
}

function generateCrypto_sign_keypair(publicKey, secretKey) {    
    var signSeed = new Uint8Array(secretKey.slice(0, 32));
    var signPair = nacl.sign.keyPair.fromSeed(signSeed);
    for (var i=0; i < signPair.secretKey.length; i++)
        secretKey[i] = signPair.secretKey[i];
    for (var i=0; i < signPair.publicKey.length; i++)
        publicKey[i] = signPair.publicKey[i];
    
    var returnArrays = [];
    returnArrays.push(publicKey);
    returnArrays.push(secretKey);
    return returnArrays;
}

function generateCrypto_box_open(cipher, nonce, theirPublicBoxingKey, ourSecretBoxingKey) {    
    var res = nacl.box.open(new Uint8Array(cipher), new Uint8Array(nonce), new Uint8Array(theirPublicBoxingKey), new Uint8Array(ourSecretBoxingKey));
    var i8Array = new Int8Array(res);
    return convertToByteArray(i8Array);
}

function generateCrypto_box(message, nonce, theirPublicBoxingKey, ourSecretBoxingKey) {    
    var res = nacl.box(new Uint8Array(message), new Uint8Array(nonce), new Uint8Array(theirPublicBoxingKey), new Uint8Array(ourSecretBoxingKey));
    var i8Array = new Int8Array(res);
    return convertToByteArray(i8Array);
}

function generateCrypto_box_keypair(publicKey, secretKey) {    
    var boxPair = nacl.box.keyPair.fromSecretKey(new Uint8Array(secretKey));
    for (var i=0; i < boxPair.publicKey.length; i++)
        publicKey[i] = boxPair.publicKey[i];
    
    return publicKey;
}

function generate_mlkem_keypair() {
    var future = peergos.shared.util.Futures.incomplete();
    const recipient = new MlKem1024();
    recipient.generateKeyPair().then(function([pkR, skR]) {
        var pki8Array = new Int8Array(pkR);
        var pk = convertToByteArray(pki8Array);
        var ski8Array = new Int8Array(skR);
        var sk = convertToByteArray(ski8Array);
        future.complete(convertToByteArray([pk, sk]));
    });
    return future;
}

function encapsulate(pk) {
    var future = peergos.shared.util.Futures.incomplete();
    const recipient = new MlKem1024();
    recipient.encap(new Uint8Array(pk)).then(function([ct, ssS]) {
        var cti8Array = new Int8Array(ct);
        var c = convertToByteArray(cti8Array);
        var ssi8Array = new Int8Array(ssS);
        var ss = convertToByteArray(ssi8Array);
        future.complete(convertToByteArray([ss, c]));
    });
    return future;
}

function decapsulate(ct, sk) {
    var future = peergos.shared.util.Futures.incomplete();
    const recipient = new MlKem1024();
    recipient.decap(new Uint8Array(ct), new Uint8Array(sk)).then(function(ssS) {
        var ssi8Array = new Int8Array(ssS);
        var ss = convertToByteArray(ssi8Array);
        future.complete(ss);
    });
    return future;
}

function mldsa44_public_key(seed) {
    var keys = window.ml_dsa44.keygen(new Uint8Array(seed));
    return convertToByteArray(new Int8Array(keys.publicKey));
}

function mldsa44_sign(message, seed) {
    var future = peergos.shared.util.Futures.incomplete();
    try {
        var keys = window.ml_dsa44.keygen(new Uint8Array(seed));
        var sig = window.ml_dsa44.sign(keys.secretKey, new Uint8Array(message));
        future.complete(convertToByteArray(new Int8Array(sig)));
    } catch (e) {
        future.completeExceptionally(java.lang.Throwable.of(e));
    }
    return future;
}

function mldsa44_verify(signature, message, publicKey) {
    var future = peergos.shared.util.Futures.incomplete();
    pqCall({op: 'mldsa-verify', signature: new Uint8Array(signature), message: new Uint8Array(message), publicKey: new Uint8Array(publicKey)},
        function(valid) { future.complete(valid); },
        function(err) { future.complete(false); });
    return future;
}

function slhdsa_sha2_128f_public_key(seed) {
    var keys = window.slh_dsa_sha2_128f.keygen(new Uint8Array(seed));
    return convertToByteArray(new Int8Array(keys.publicKey));
}

// SLH-DSA signing takes a few hundred ms, and a login verifies batches of ML-DSA and SLH-DSA signatures, which would
// hold the page in one task, so all of these run off the page's thread, a few at once
var pqWorkerCount = Math.max(1, Math.min(navigator.hardwareConcurrency || 4, 4));
var pqCallbacks = new Map();
var pqNextId = 0;
// outstanding calls per worker: an idle one is used first, so another starts only when all are busy
var pqBusy = [];
function pqPickWorker() {
    var best = 0;
    for (var i = 0; i < pqWorkerCount; i++) {
        if (!(pqBusy[i] > 0))
            return i;
        if (pqBusy[i] < pqBusy[best])
            best = i;
    }
    return best;
}
var pqWorkers = lazyWorkerPool(pqWorkerCount, function() {
    var w = new Worker('/js/pq-worker.js');
    w.onmessage = function(e) {
        var pending = pqCallbacks.get(e.data.id);
        if (pending) {
            pqCallbacks.delete(e.data.id);
            pqBusy[pending.worker]--;
            if (e.data.error)
                pending.reject(e.data.error);
            else
                pending.resolve(e.data.result);
        }
    };
    return w;
});

function pqCall(msg, resolve, reject) {
    var id = pqNextId++;
    var worker = pqPickWorker();
    pqBusy[worker] = (pqBusy[worker] || 0) + 1;
    pqCallbacks.set(id, {worker: worker, resolve: resolve, reject: reject});
    msg.id = id;
    pqWorkers(worker).postMessage(msg);
}

function slhdsa_sha2_128f_sign(message, context, seed) {
    var future = peergos.shared.util.Futures.incomplete();
    pqCall({op: 'slhdsa-sign', message: new Uint8Array(message), context: new Uint8Array(context), seed: new Uint8Array(seed)},
        function(sig) { future.complete(convertToByteArray(new Int8Array(sig))); },
        function(err) { future.completeExceptionally(java.lang.Throwable.of(new Error(err))); });
    return future;
}

function slhdsa_sha2_128f_verify(signature, message, context, publicKey) {
    var future = peergos.shared.util.Futures.incomplete();
    pqCall({op: 'slhdsa-verify', signature: new Uint8Array(signature), message: new Uint8Array(message), context: new Uint8Array(context), publicKey: new Uint8Array(publicKey)},
        function(valid) { future.complete(valid); },
        function(err) { future.complete(false); });
    return future;
}

if (window.crypto.subtle == null) { // polyfill webcrypto if it is absent
    console.log("Using webcrypto polyfill.");
    window.crypto.subtle = {
        digest: function(props, data) {
            return new Promise(function(resolve, reject) {
                if (props.name != "SHA-256") {
                    reject(Error("Unknown hash function: " + props.name));
                    return;
                }
                resolve(sha256(data));
            });
        }
    }
}

var tryProofOfWork = function(counter, difficulty, combined, future) {
    // Put the counter into the first 8 bytes little endian (JS can't reach 8th byte)
    combined[0] = counter;
    combined[1] = (counter >> 8);
    combined[2] = (counter >> 16);
    combined[3] = (counter >> 24);
    combined[4] = (counter / 4294967296);
    combined[5] = ((counter / 4294967296) >> 8);
    combined[6] = ((counter / 4294967296) >> 16);
    window.crypto.subtle.digest(
	{
	    name: "SHA-256",
	},
	combined
    ).then(function(hash){
	//returns the hash as an ArrayBuffer
	var data = new Int8Array(hash);
	var res = convertToByteArray(data.slice(0, 32));
	if (peergos.shared.crypto.ProofOfWork.satisfiesDifficulty(difficulty, res))
	    future.complete(peergos.shared.crypto.ProofOfWork.buildSha256(convertToByteArray(combined.slice(0, 8))));
	else
	    setTimeout(() => tryProofOfWork(counter + 1, difficulty, combined, future), 0);
    }).catch(function(err){
	future.completeExceptionally(java.lang.Throwable.of(err));
    });
}

// A pool of workers started as they are first needed: four pools of up to eight
// started as the page loads were a few dozen threads, each loading its script, on a
// phone that was still drawing the sign-in page. Round-robin over the count.
function lazyWorkerPool(count, start) {
    var workers = [];
    return function(index) {
        var at = index % count;
        if (workers[at] == null)
            workers[at] = start();
        return workers[at];
    };
}

// SHA-256 web worker pool — dispatches calls round-robin across N workers.
var sha256WorkerCount = Math.max(1, Math.min(navigator.hardwareConcurrency || 4, 8));
var sha256Callbacks = new Map();
var sha256NextId = 0;
var sha256NextWorker = 0;

var sha256Workers = lazyWorkerPool(sha256WorkerCount, function() {
    var w = new Worker('/js/sha256-worker.js');
    w.onmessage = function(e) {
        var pending = sha256Callbacks.get(e.data.id);
        if (pending) {
            sha256Callbacks.delete(e.data.id);
            if (e.data.error)
                pending.reject(e.data.error);
            else
                pending.resolve(e.data.result);
        }
    };
    return w;
});

// SHA-256 file worker pool — workers read file slices and hash them directly.
var sha256FileWorkerCount = Math.max(1, Math.min(navigator.hardwareConcurrency || 4, 8));
var sha256FileCallbacks = new Map();
var sha256FileNextId = 0;
var sha256FileNextWorker = 0;

var sha256FileWorkers = lazyWorkerPool(sha256FileWorkerCount, function() {
    var w = new Worker('/js/sha256-file-worker.js');
    w.onmessage = function(e) {
        var pending = sha256FileCallbacks.get(e.data.id);
        if (pending) {
            sha256FileCallbacks.delete(e.data.id);
            if (e.data.error)
                pending.reject(e.data.error);
            else
                pending.resolve(e.data.result);
        }
    };
    return w;
});

// BLAKE3 web worker pools. Module workers, because the implementation ships as ES
// modules; there is no WebCrypto BLAKE3, so these always do the work themselves.
var blake3WorkerCount = Math.max(1, Math.min(navigator.hardwareConcurrency || 4, 8));
var blake3Callbacks = new Map();
var blake3NextId = 0;
var blake3NextWorker = 0;

var blake3FileWorkerCount = Math.max(1, Math.min(navigator.hardwareConcurrency || 4, 8));
var blake3FileCallbacks = new Map();
var blake3FileNextId = 0;
var blake3FileNextWorker = 0;

function blake3Dispatch(worker, callbacks) {
    worker.onmessage = function(e) {
        var pending = callbacks.get(e.data.id);
        if (pending) {
            callbacks.delete(e.data.id);
            if (e.data.error)
                pending.reject(e.data.error);
            else
                pending.resolve(e.data.result);
        }
    };
    return worker;
}

var blake3Workers = lazyWorkerPool(blake3WorkerCount, function() {
    return blake3Dispatch(new Worker('/js/blake3-worker.js', {type: 'module'}), blake3Callbacks);
});
var blake3FileWorkers = lazyWorkerPool(blake3FileWorkerCount, function() {
    return blake3Dispatch(new Worker('/js/blake3-file-worker.js', {type: 'module'}), blake3FileCallbacks);
});

var scryptJS = {
    NativeScryptJS: function() {
        this.hashToKeyBytes = hashToKeyBytesProm;

	this.generateProofOfWork = function(difficulty, data) {
	    var future = peergos.shared.util.Futures.incomplete();
	    var combined = new Int8Array(data.length + 8);
	    for (var i=0; i < data.length; i++)
		combined[8 + i] = data[i];
	    
	    tryProofOfWork(0, difficulty, combined, future);
	    return future;
	}
	
	this.sha256 = function(input) {
	    var future = peergos.shared.util.Futures.incomplete();
	    var id = sha256NextId++;
	    sha256Callbacks.set(id, {
		resolve: function(data) {
		    future.complete(convertToByteArray(data.slice(0, 32)));
		},
		reject: function(err) {
		    future.completeExceptionally(java.lang.Throwable.of(new Error(err)));
		}
	    });
            var buf = input.buffer.slice(input.byteOffset || 0, (input.byteOffset || 0) + input.length);
            sha256Workers(sha256NextWorker++).postMessage({id: id, data: buf}, [buf]);
	    return future;
	}

	this.streamSha256 = function(asyncReader, fileSize) {
	    var future = peergos.shared.util.Futures.incomplete();
	    if (fileSize > 10*1024*1024) {
		var buf = peergos.shared.util.Serialize.newByteArray(5*1024*1024);
		var h = new sha256stream([]);
		var priv = {};
		
		priv.recurse = function(toRead) {
		    if (toRead == 0) {
			var data = new Int8Array(h.complete());
			var res = convertToByteArray(data.slice(0, 32));
			future.complete(res);
			return;
		    }
		    asyncReader.readIntoArray(buf, 0, Math.min(buf.length, toRead)).thenApply(function(bytesRead){
			h.update(bytesRead.value_0 == buf.length ? buf : buf.slice(0, bytesRead.value_0));
			// on a fresh stack: a few thousand reads nested in each other overflow it, and the hash never completes
			queueMicrotask(function() { priv.recurse(toRead - bytesRead.value_0); });
		    }).exceptionally(function(t) {
			future.completeExceptionally(t);
		    });
		}
		priv.recurse(fileSize);
		return future;
	    }
	    // load entire file into ram if < 10 MiB (webcrypto is 20x faster)
            var input = peergos.shared.util.Serialize.newByteArray(fileSize);
            asyncReader.readIntoArray(input, 0, fileSize).thenApply(function(bytesRead) {
		window.crypto.subtle.digest(
		    {
			name: "SHA-256",
		    }, input).then(function(hash){
			//returns the hash as an ArrayBuffer
			var data = new Int8Array(hash);
			var res = convertToByteArray(data.slice(0, 32));
			future.complete(res);
		    }).catch(function(err){
			future.completeExceptionally(java.lang.Throwable.of(err));
		    });
            }).exceptionally(function(t) {
		future.completeExceptionally(t);
	    });
	    return future;
	}

	this.blake2b = function(input, outputLength) {
		var data = new Int8Array(blake2b.blake2b(input, outputLength));
	    var res = convertToByteArray(data.slice(0, outputLength));
	    return res;
	}

        // An upload cancelled while its files are still being hashed says so through the
        // readers, so that what is left of a file is neither read nor hashed for nothing.
        function readerCancelled(reader, future) {
            if (typeof reader.isCancelled !== 'function' || ! reader.isCancelled())
                return false;
            future.completeExceptionally(java.lang.Throwable.of(new Error('Cancelled')));
            return true;
        }

        this.sha256FileSection = function(reader, startHi, startLo, endHi, endLo) {
            var future = peergos.shared.util.Futures.incomplete();
            if (readerCancelled(reader, future))
                return future;
            var start = startHi * 4294967296 + (startLo >>> 0);
            var end = endHi * 4294967296 + (endLo >>> 0);
            var id = sha256FileNextId++;
            sha256FileCallbacks.set(id, {
                resolve: function(data) { future.complete(convertToByteArray(data.slice(0, 32))); },
                reject: function(err) { future.completeExceptionally(java.lang.Throwable.of(new Error(err))); }
            });
            var worker = sha256FileWorkers(sha256FileNextWorker++);
            var file = reader.file;
            if (typeof Blob !== 'undefined' && file instanceof Blob) {
                worker.postMessage({id: id, file: file, start: start, end: end});
            } else {
                // A file handed to us by the desktop app holds no bytes of its own,
                // so it cannot be cloned into a worker. Read the slice here instead
                // and hand over the bytes.
                file.slice(start, end).arrayBuffer().then(function(buf) {
                    worker.postMessage({id: id, buffer: buf}, [buf]);
                }).catch(function(err) {
                    var pending = sha256FileCallbacks.get(id);
                    if (pending) {
                        sha256FileCallbacks.delete(id);
                        pending.reject('' + err);
                    }
                });
            }
            return future;
        }

        // BLAKE3. `chainingValue` picks between the file's root hash and one chunk's
        // chaining value; the Java side decides which, since only it knows whether the
        // chunk is the whole file (see HashTree.chunkHash).
        function blake3Post(worker, callbacks, id, msg, transfer) {
            var future = peergos.shared.util.Futures.incomplete();
            callbacks.set(id, {
                resolve: function(data) { future.complete(convertToByteArray(data.slice(0, 32))); },
                reject: function(err) { future.completeExceptionally(java.lang.Throwable.of(new Error(err))); }
            });
            worker.postMessage(msg, transfer);
            return future;
        }

        this.blake3 = function(input) {
            var id = blake3NextId++;
            var buf = input.buffer.slice(input.byteOffset || 0, (input.byteOffset || 0) + input.length);
            return blake3Post(blake3Workers(blake3NextWorker++), blake3Callbacks, id,
                {id: id, data: buf, chainingValue: false}, [buf]);
        }

        this.blake3ChainingValue = function(input, startChunkHi, startChunkLo) {
            var id = blake3NextId++;
            var buf = input.buffer.slice(input.byteOffset || 0, (input.byteOffset || 0) + input.length);
            return blake3Post(blake3Workers(blake3NextWorker++), blake3Callbacks, id,
                {id: id, data: buf, chainingValue: true, startChunkHi: startChunkHi, startChunkLo: startChunkLo}, [buf]);
        }

        this.blake3FileSection = function(reader, startHi, startLo, endHi, endLo, asChainingValue, startChunkHi, startChunkLo) {
            var future = peergos.shared.util.Futures.incomplete();
            if (readerCancelled(reader, future))
                return future;
            var start = startHi * 4294967296 + (startLo >>> 0);
            var end = endHi * 4294967296 + (endLo >>> 0);
            var id = blake3FileNextId++;
            blake3FileCallbacks.set(id, {
                resolve: function(data) { future.complete(convertToByteArray(data.slice(0, 32))); },
                reject: function(err) { future.completeExceptionally(java.lang.Throwable.of(new Error(err))); }
            });
            var worker = blake3FileWorkers(blake3FileNextWorker++);
            var common = {id: id, chainingValue: asChainingValue, startChunkHi: startChunkHi, startChunkLo: startChunkLo};
            var file = reader.file;
            if (typeof Blob !== 'undefined' && file instanceof Blob) {
                common.file = file; common.start = start; common.end = end;
                worker.postMessage(common);
            } else {
                // A file handed to us by the desktop app holds no bytes of its own,
                // so it cannot be cloned into a worker. Read the slice here instead
                // and hand over the bytes.
                file.slice(start, end).arrayBuffer().then(function(buf) {
                    common.buffer = buf;
                    worker.postMessage(common, [buf]);
                }).catch(function(err) {
                    var pending = blake3FileCallbacks.get(id);
                    if (pending) {
                        blake3FileCallbacks.delete(id);
                        pending.reject('' + err);
                    }
                });
            }
            return future;
        }

        this.hmacSha256 = function(secretKey, message) {
            var future = peergos.shared.util.Futures.incomplete();
            crypto.subtle.importKey(
    		'raw',
    		secretKey,
   		{ name: 'HMAC', hash: 'SHA-256' },
    		false,
    		['sign', 'verify'],
  	    ).then(function(key) {
	        return window.crypto.subtle.sign(
		    'HMAC',
                    key,
		    message
	        ).then(function(sig){
		    //returns the hash as an ArrayBuffer
		    var data = new Int8Array(sig);
		    var res = convertToByteArray(data.slice(0, 32));
		    future.complete(res);
	        }).catch(function(err){
		    future.completeExceptionally(java.lang.Throwable.of(err));
	        });
            })
	    return future;
        }
    }
};

var ForkJoinJS = (function() {
    var queue = [];
    var channel = new MessageChannel();
    channel.port1.onmessage = function() {
        var task = queue.shift();
        if (task) task.run();
    };
    return {
        JSForkJoinPool: function() {
            this.execute = function(task) {
                queue.push(task);
                channel.port2.postMessage(null);
            };
        }
    };
}());

var thumbnail = {
    NativeJSThumbnail: function() {
        this.generateThumbnail = generateThumbnailProm;
        this.generateVideoThumbnail = generateVideoThumbnailProm;
    }   
};

var tweetNaCl = {
    useWebcyptoVerify : false,
    useWebcyptoSign : false,    
    JSNaCl: function() {
        this.randombytes = generateRandomBytes;
        this.secretbox = generateSecretbox;
        this.secretbox_open = generateSecretbox_open;

        if (tweetNaCl.useWebcryptoVerify) {
            this.crypto_sign_open = generateCrypto_sign_open_webcrypto;
        } else {
            this.crypto_sign_open = generateCrypto_sign_open;
        }
        if (tweetNaCl.useWebcryptoSign) {
            this.crypto_sign = generateCrypto_sign_webcrypto;
        } else {
            this.crypto_sign = generateCrypto_sign;
        }
            
        this.crypto_sign_keypair = generateCrypto_sign_keypair;
        this.crypto_box_open = generateCrypto_box_open;
        this.crypto_box = generateCrypto_box;
        this.crypto_box_keypair = generateCrypto_box_keypair;
        this.generateMlkemKeyPair = generate_mlkem_keypair;
        this.encapsulate = encapsulate;
        this.decapsulate = decapsulate;
        this.mldsa44_public_key = mldsa44_public_key;
        this.mldsa44_sign = mldsa44_sign;
        this.mldsa44_verify = mldsa44_verify;
        this.slhdsa_sha2_128f_public_key = slhdsa_sha2_128f_public_key;
        this.slhdsa_sha2_128f_sign = slhdsa_sha2_128f_sign;
        this.slhdsa_sha2_128f_verify = slhdsa_sha2_128f_verify;
    }   
};

// use webcrypto verify if present
var spki = new Int8Array(44);
for (var i=0; i < 12; i++)
    spki[i] = derHeaderPublic[i];
window.crypto.subtle.importKey != null && window.crypto.subtle.importKey("spki", spki, "Ed25519", false, ["verify"]).then(publicKey => {
    console.log("Using optimised webcrypto Ed25519 verify implementation.");
    tweetNaCl.useWebcryptoVerify = true;
});
// use webcrypto sign if present
var pkcs8der = new Int8Array(48);
for (var i=0; i < 16; i++)
    pkcs8der[i] = derHeader[i];
window.crypto.subtle.importKey != null && window.crypto.subtle.importKey("pkcs8", pkcs8der, "Ed25519", false, ["sign"]).then(secretKey => {
    console.log("Using optimised webcrypto Ed25519 sign implementation.");
    tweetNaCl.useWebcryptoSign = true;
});


var browserio = {
    // `isCancelled`, if given, says when the rest of the file is no longer wanted
    JSFileReader: function(file, isCancelled) {
	this.name = file.name;
	this.file = file;
	this.size = file.size;
	this.offset = 0;
	this.isCancelled = isCancelled;
	
	// a long comes from gwt as two signed 32-bit halves
	this.seek = function(hi, low) {
	    this.offset = hi * 4294967296 + (low >>> 0);
	    var fut = peergos.shared.util.Futures.incomplete();
	    fut.complete(true);
	    return fut;
	}

        this.readIntoArray = function(res, offset, length) {                                                                                                                                              
           var future = peergos.shared.util.Futures.incomplete();
           var sliceStart = this.offset;
           this.offset += length;
           file.slice(sliceStart, sliceStart + length).arrayBuffer().then(function(buf) {
               // not every browser fails to read a file cut shorter since it was picked
               if (buf.byteLength != length)
                   throw new Error('The file has changed since it was picked');
               new Int8Array(res.buffer, (res.byteOffset || 0) + offset, length).set(new Uint8Array(buf));
               future.complete({value_0: length});
           }).catch(function(err) {
               future.completeExceptionally(java.lang.Throwable.of(err));
           });
           return future;
        }

	this.reset = function() {
	    this.offset = 0;
	    var fut = peergos.shared.util.Futures.incomplete();
	    fut.complete(true);
	    return fut;
	}

	this.close = function() {
	    
	}
    }
};

function generateThumbnailProm(asyncReader, fileSize, filename) {
    var future = peergos.shared.util.Futures.incomplete();
    var bytes = peergos.shared.util.Serialize.newByteArray(fileSize);
    asyncReader.readIntoArray(bytes, 0, fileSize).thenApply(function(bytesRead) {
        renderThumbnail(bytes, future, 400, filename);
    }).exceptionally(function(t) {
        future.complete("");
    });
    return future;
}

function renderThumbnail(bytes, future, size, filename) {
    var canvas = document.createElement('canvas');
    var ctx = canvas.getContext('2d', { willReadFrequently: true });
    var img = new Image();
    img.onload = function(){
        getThumbnailFromCanvas(canvas, img, img.width, img.height, size, future);
    }
    img.onerror = function(e) {
	    console.log("thumbnail generation failed for:" + filename);
	future.complete("");
    }
    var blob = new Blob([bytes], {type: "octet/stream"});
    var url = window.URL.createObjectURL(blob);
    future.thenApply(function() {
        releaseMedia(img, url);
    });
    img.src = url;
}

// an unrevoked object url pins the whole file for the life of the page
function releaseMedia(element, url) {
    element.onload = element.onerror = element.onloadedmetadata = element.oncanplay = null;
    element.removeAttribute('src');
    if (element.load)
        element.load();
    if (url)
        (window.webkitURL || window.URL).revokeObjectURL(url);
}

function getThumbnailFromCanvas(canvas, img, width, height, size, future) {
    if (img != null) {
        let tall = height > width;
        let canvasWidth = tall ? width*size/height : size;
        let canvasHeight = tall ? size : height*size/width;
        canvas.width = canvasWidth;
        canvas.height = canvasHeight;
        let context = canvas.getContext('2d', { willReadFrequently: true });
        //canvas.getContext('2d').drawImage(img, 0, 0, width, height, 0, 0, canvasWidth, canvasHeight);
        try {
            context.drawImage(img, 0, 0, width, height, 0, 0, canvasWidth, canvasHeight);
        } catch (ex) {
            console.log("Unable to capture thumbnail. Maybe blocked by browser addon?");
            future.complete("");
            return;
        }
    }
    var dataUrl = canvas.toDataURL("image/webp");
    if (dataUrl.startsWith("data:image/png")) {
        // browser doesn't support webp
        dataUrl = canvas.toDataURL("image/jpeg");
    }
    let byteSize = dataUrl.substring(dataUrl.indexOf(",")+1).length * 3 / 4;
    if (byteSize < 100*1024) {
        future.complete(dataUrl);
        return;
    }
    return getThumbnailFromCanvas(canvas, img, width, height, size/2, future);
}

function supportsStreaming() {
    try {
        return 'serviceWorker' in navigator && !!new ReadableStream() && !!new WritableStream()
    } catch(err) {
        return false;
    }
}

function generateVideoThumbnailProm(asyncReader, fileSize, fileName, mimeType) {
    var future = peergos.shared.util.Futures.incomplete();
    if(supportsStreaming() && fileSize > 50 * 1000 * 1000) {
        return createVideoThumbnailStreamingProm(future, asyncReader, fileSize, fileName, mimeType);
    }else{
        return createVideoThumbnailProm(future, asyncReader, fileSize, fileName, mimeType);
    }
}

function createVideoThumbnailProm(future, asyncReader, fileSize, fileName, mimeType) {
    let bytes = peergos.shared.util.Serialize.newByteArray(fileSize);
    asyncReader.readIntoArray(bytes, 0, fileSize).thenApply(function(bytesRead) {
        var increment = 0;
        var currentIncrement = 0;                                                   
        let size = 400;   
        let video = document.createElement('video');
        video.onloadedmetadata = function(){
            let thumbnailGenerator = () => {
                let duration = video.duration;
                if(increment == 0) {
                    increment = duration / 10;
                    currentIncrement = increment; //skip over intro                                          
                }
                currentIncrement = currentIncrement + increment;
                if(currentIncrement < duration){
                    let vHeight = video.videoHeight;
                    let vWidth = video.videoWidth;
                    if (vHeight == 0) {
                        future.complete("");
                        return;
                    }
                    let tall = vHeight > vWidth;
                    let width = tall ? vWidth*size/vHeight : size;
                    let height = tall ? size : vHeight*size/vWidth;
                    captureThumbnail(width, height, currentIncrement, video).thenApply((thumbnail)=>{
                        if (thumbnail == null) {
                            future.complete("");
                        } else if(thumbnail.length == 0){
                            setTimeout(function(){thumbnailGenerator();}, 1000);
                        } else {
                            future.complete(thumbnail);
                        }
                    })
                } else {
                    future.complete("");
                }
            };
            thumbnailGenerator();
       };
        video.onerror = function(e) {
            console.log(e);
            future.complete("");
        }
        let blob = new Blob([bytes], {type: mimeType});
        var url = (window.webkitURL || window.URL).createObjectURL(blob);
        future.thenApply(function() {
            releaseMedia(video, url);
        });
        video.src = url;
    }).exceptionally(function(t) {
        future.complete("");
    });
    return future;
}
function captureThumbnail(width, height, currentIncrement, video){
    let capturingFuture = peergos.shared.util.Futures.incomplete();   
    video.currentTime = currentIncrement;

    let canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    let blackWhiteThreshold = width * height / 10 * 8; //80%
    setTimeout(() => {
            let context = canvas.getContext('2d', { willReadFrequently: true });
            try {
                context.drawImage(video, 0, 0, width, height);
            } catch (ex) {
                console.log("Unable to capture thumbnail. Maybe blocked by browser addon?");
                capturingFuture.complete(null);
                return;
            }
            let imageData = context.getImageData(0, 0, width, height);
            if(isLikelyValidImage(imageData, blackWhiteThreshold)) {
                getThumbnailFromCanvas(canvas, null, width, height, Math.max(width, height), capturingFuture);
            } else {
                capturingFuture.complete("");
            }
    }, 1000);
    return capturingFuture;
}

//Make sure image is not all black or all white
function isLikelyValidImage(imageData, blackWhiteThreshold) {
    let pix = imageData.data;
    var blackCount = 0;
    var whiteCount = 0;
    var isValidImage = true;
    for (var i = 0, n = pix.length; i < n; i += 4) {
        let total = pix[i] + pix[i+1] + pix[i+2];
        if(total < 20) {
            if(++blackCount > blackWhiteThreshold) {
                isValidImage = false;
                break;
            }
        }else if(total > 760) {
            if(++whiteCount > blackWhiteThreshold) {
                isValidImage = false;
                break;
            }
        }
    }
    return isValidImage;
}
function buildHeader(uuid) {
    let encoder = new TextEncoder();
    let uuidBytes = encoder.encode(uuid);
    let uuidSize = uuidBytes.byteLength;
    let headerSize = 1 + uuidSize;
    var data = new Uint8Array(headerSize);
    var offset = 0;
    data.set([uuidSize], offset);
    offset = offset + 1;
    data.set(uuidBytes, offset);
    return data;
}
function createVideoThumbnailStreamingProm(future, asyncReader, size, filename, mimeType) {
    let maxBlockSize = 1024 * 1024 * 5;
    var result = { done: false};
    function Context(asyncReader, sizeHigh, sizeLow) {
        this.maxBlockSize = 1024 * 1024 * 5;
        this.writer = null;
        this.asyncReader = asyncReader;
        this.sizeHigh = sizeHigh,
        this.sizeLow = sizeLow;
        this.stream = function(seekHi, seekLo, length, uuid) {
            var work = function(thatRef, header) {
                var currentSize = length;
                var blockSize = currentSize > this.maxBlockSize ? this.maxBlockSize : currentSize;
                var pump = function(reader) {
                    if(blockSize > 0) {
                        var bytes = new Uint8Array(blockSize + header.byteLength);
                        for(var i=0;i < header.byteLength;i++){
                            bytes[i] = header[i];
                        }
                        var data = convertToByteArray(bytes);
                        reader.readIntoArray(data, header.byteLength, blockSize).thenApply(function(read){
                               currentSize = currentSize - read.value_0;
                               blockSize = currentSize > thatRef.maxBlockSize ? thatRef.maxBlockSize : currentSize;
                               thatRef.writer.write(data);
                               pump(reader);
                        }).exceptionally(function (throwable) {
                            console.log('createVideoThumbnailStreamingProm readIntoArray failed: ' + throwable);
                            future.complete("");
                        });
                    }
                }
                asyncReader.seekJS(seekHi, seekLo).thenApply(function(seekReader){
                    pump(seekReader);
                }).exceptionally(function (throwable) {
                    console.log('createVideoThumbnailStreamingProm seekJS failed: ' + throwable);
                    future.complete("");
                })
            }
            work(this, buildHeader(uuid));
        }
    }
    const context = new Context(asyncReader, 0, size);
    let fileStream = streamSaver.createWriteStream("media/" + filename, mimeType, function(url){
        let width = 400, height = 400;
        let video = document.createElement('video');
        let canvas = document.createElement('canvas');
        canvas.width = width;
        canvas.height = height;
        let blackWhiteThreshold = width * height / 10 * 8; //80%
        video.muted = true;

        video.onerror = function(e) {
            console.log("unable to create video thumbnail onerror: " + e);
            if(! result.done) {
                result.done = true;
                video.pause();
                future.complete("");
            }
        }

        video.onloadedmetadata = function(){
            video.currentTime = 10;
        }
        video.oncanplay = function(){
            let thumbnailGenerator = () => {
                try {
                    //console.log("in oncanplay time= " + video.currentTime);
                    if (! result.done) {
                        if (video.currentTime >= 10) {
                            if (video.currentTime >= video.duration || video.currentTime > 30) {
                                console.log("unable to create video thumbnail within time");
                                result.done = true;
                                video.pause();
                                future.complete("");
                                return;
                            }
                            let context = canvas.getContext('2d', { willReadFrequently: true });
                            try {
                                context.drawImage(video, 0, 0, width, height);
                            } catch (ex) {
                                console.log("Unable to capture thumbnail. Maybe blocked by browser addon?");
                                future.complete("");
                                return;
                            }
                            let imageData = context.getImageData(0, 0, width, height);
                            if (isLikelyValidImage(imageData, blackWhiteThreshold)) {
                                result.done = true;
                                video.pause();
                                getThumbnailFromCanvas(canvas, null, width, height, width, future);
                            } else {
                                if (! result.done) {
                                    setTimeout(function(){thumbnailGenerator();}, 1000);
                                }
                            }
                        } else {
                            setTimeout(function(){thumbnailGenerator();}, 1000);
                        }
                    }
                }catch(e) {
                    console.log("unable to create video thumbnail: " + e);
                    result.done = true;
                    video.pause();
                    future.complete("");
                }
            };
            if(! result.done) {
                setTimeout(function(){thumbnailGenerator();}, 1000);
            }
        }
        future.thenApply(function() {
            releaseMedia(video, null);
        });
        video.src = url;
        video.play();
    }, function(seekHi, seekLo, seekLength, uuid){
        context.stream(seekHi, seekLo, seekLength, uuid);
    }, undefined, size);
    context.writer = fileStream.getWriter();
    return future;
}
