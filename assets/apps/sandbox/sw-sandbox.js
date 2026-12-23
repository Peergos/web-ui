let APP_FILE_MODE = 0;
let STREAMING_MODE = 1;
var streamingMap

// One entry per running sandbox (a full app or a feed tile), keyed by the id sandbox.js
// generates and puts in the app document's url as ?pgi=. Every sandbox of an app shares this
// origin and so this worker, and each request has to reach the host of the document that made it.
let instances = new Map();
// Which instance each app document belongs to, learned from its navigation.
let clientInstances = new Map();
// workers mapped as their script was fetched, by when, as they aren't listed as clients until they run
let startingWorkers = new Map();
const WORKER_START_MS = 60 * 1000;
let latestInstanceId = null;
let downloadUrls = new Set();
let INSTANCE_PARAM = 'pgi';

function newInstance(id, port, appName, tile, sourceId) {
    return {id: id, port: port, appName: appName, tile: tile, sourceId: sourceId,
        appData: new AppData(), streamingFilePath: "", streamingAppEntry: new StreamingEntry(-1)};
}
let apiRequest = "/peergos-api/v0";
let dataRequest = apiRequest + "/data/";
let formRequest = apiRequest + "/form/";
let chatRequest = apiRequest + "/chat/";
let chatRequestV1 = "/peergos-api/v1" + "/chat/";
let mailboxRequest = apiRequest + "/mailbox/";
let contactsRequest = apiRequest + "/contacts/";
let saveRequest = apiRequest + "/save/";
let filePickerRequest = apiRequest + "/file-picker/";
let foldersRequest = apiRequest + "/folders/";
let grantsRequest = apiRequest + "/grants/";
let folderRequest = apiRequest + "/folder/";
let printRequest = apiRequest + "/print/";
let profileRequest = apiRequest + "/profile/";
let installAppRequest = apiRequest + "/install-app/";

var host = null;
self.onmessage = event => {
  if (event.data === 'ping') {
    return
  }

  let downloadUrl = self.registration.scope + 'intercept-me-nr' + Math.random()
  downloadUrls.add(downloadUrl)
  const data = event.data
  const port = event.ports[0]

  const metadata = new Array(3) // [stream, data, port]
  metadata[1] = data
  metadata[2] = port

  let headers = new Headers(data.headers || {})

  let size = Number(headers.get('Content-Length'));
  let disposition = headers.get('Content-Disposition');
  let startIndex = disposition.indexOf("''");
  let appName = decodeURIComponent(disposition.substring(startIndex+2, disposition.length))
                        .replaceAll(':','/');
  // A sandbox.js from before instances registers without one; it gets a fresh id and is only
  // ever reached through the fallback, as every sandbox was before.
  let instance = data.instance || {};
  let id = typeof instance.id === 'string' && instance.id.length > 0 ? instance.id : 'legacy-' + Math.random();
  let sourceId = event.source ? event.source.id : null;
  setupNewApp(newInstance(id, port, appName, instance.tile === true, sourceId));
  port.postMessage({ download: downloadUrl})

}

function StreamingEntry(fileSize) {
    this.fileSize = fileSize;
    this.mimeType = '';
    this.etag = null;
    this.bytes = new Uint8Array(0);
    this.skip = false;
    this.firstRun = true;
    this.setFileSize = function(fileSize) {
        this.fileSize = fileSize;
    }
    this.setMimeType = function(mimeType) {
        this.mimeType = mimeType;
    }
    this.getFileSize = function() {
        return this.fileSize;
    }
    this.getMimeType = function() {
        return this.mimeType;
    }
    this.getEtag = function() {
        return this.etag;
    }
    this.setSkip = function() {
        if(this.firstRun) {
            this.firstRun = false;
        } else {
            this.skip = true;
        }
    }
    this.getSkip = function() {
        return this.skip;
    }
    this.reset = function() {
        this.bytes = new Uint8Array(0);
        this.skip = false;
    }
    this.enqueue = function(data) {

        this.reset();
        var offset = 1;
        let filePathSize = data[offset];
        offset = offset + 1;
        let filePathBytes = data.subarray(offset, filePathSize + offset);
        offset =  offset + filePathSize;
        let mimeTypeSize = data[offset];
        offset = offset + 1;
        let mimeTypeBytes = data.subarray(offset, mimeTypeSize + offset);
        let mimeType = new TextDecoder().decode(mimeTypeBytes);
        offset =  offset + mimeTypeSize;
        let seEtagSize = data[offset];
        offset = offset + 1;
        let seEtag = seEtagSize > 0 ? new TextDecoder().decode(data.subarray(offset, offset + seEtagSize)) : null;
        offset = offset + seEtagSize;

        let sizeHigh = readUnsignedLeb128(data.subarray(offset, offset + 4));
        offset += unsignedLeb128Size(sizeHigh);
        let sizeLow = readUnsignedLeb128(data.subarray(offset, offset + 4));
        offset += unsignedLeb128Size(sizeLow);
        var low = sizeLow;
        if (low < 0) low = low + Math.pow(2, 32);
        let fileSize = low + (sizeHigh * Math.pow(2, 32));
        this.setFileSize(fileSize);
        this.setMimeType(mimeType);
        // the tag of the bytes this chunk holds, as the response is built from them: none if it has none
        this.etag = seEtag;

        let moreData = data.subarray(offset)
        const currentBytes = this.bytes;
        const combinedSize = currentBytes.byteLength + moreData.byteLength;
        var newStore = new Uint8Array(combinedSize);
        newStore.set(currentBytes);
        newStore.set(moreData, currentBytes.byteLength);
        this.bytes = newStore;
    }
}

function AppData() {
    this.resultMap = new Map();
    this.fileMap = new Map();
    this.mimeTypeMap = new Map();
    this.etagMap = new Map();
    this.sizeMap = new Map();
    this.fileStatusMap = new Map();
    this.isReady = function(fullPath) {
        var status = this.fileStatusMap.get(fullPath)
        return status == true;
    }
    this.getAndRemoveFile = function(fullPath) {
        let fileData = this.fileMap.get(fullPath);
        let mimeType = this.mimeTypeMap.get(fullPath);
        let result = this.resultMap.get(fullPath);
        let etag = this.etagMap.get(fullPath);
        let size = this.sizeMap.get(fullPath);

        this.resultMap.delete(fullPath);
        this.fileMap.delete(fullPath);
        this.mimeTypeMap.delete(fullPath);
        this.etagMap.delete(fullPath);
        this.sizeMap.delete(fullPath);
        this.fileStatusMap.delete(fullPath);
        return {file: fileData, mimeType: mimeType, statusCode: result, etag: etag, size: size};
    }
    this.convertStatusCode = function(code) {
        if (code == '0') {        //              APP_FILE_MODE = 0
            return 200;
        } else if (code == '11') {     //              APP_STREAMING_MODE = 11
            return 200;
        } else if (code == '12') {     //              APP_HEAD_MODE = 12
            return 200;
        } else if (code == '2') { //            FILE_NOT_FOUND: 2,
            return 404;
        } else if (code == '3') { //            ACTION_FAILED: 3,
            return 400;
        } else if (code == '4') { //            DELETE_SUCCESS: 4,
            return 204;
        } else if (code == '5') { //            DIRECTORY_NOT_FOUND: 5,
            return 404;
        } else if (code == '6') { //            CREATE_SUCCESS: 6,
            return 201;
        } else if (code == '7') { //            UPDATE_SUCCESS: 7,
            return 200;
        } else if (code == '8') { //            GET_SUCCESS: 8,
            return 200;
        } else if (code == '9') { //            PATCH_SUCCESS: 9,
            return 204;
        } else if (code == '10') { //            NAVIGATE_TO: 10,
            return 404;
        } else if (code == '13') { //            FORBIDDEN: 13,
            return 403;
        } else if (code == '14') { //            PRECONDITION_FAILED: 14,
            return 412;
        } else {
            return 400;
        }
    }
    this.enqueue = function(moreData) {
    	let mode = moreData[0];
        var offset = 1;
        let filePathSize = moreData[offset];
        var offset = offset + 1;
        let filePathBytes = moreData.subarray(offset, filePathSize + offset);
        let filePath = new TextDecoder().decode(filePathBytes);

        offset =  offset + filePathSize;
        let mimeTypeSize = moreData[offset];
        offset = offset + 1;
        let mimeTypeBytes = moreData.subarray(offset, mimeTypeSize + offset);
        let mimeType = new TextDecoder().decode(mimeTypeBytes);
        offset =  offset + mimeTypeSize;
        let etagSize = moreData[offset];
        offset = offset + 1;
        let etag = etagSize > 0 ? new TextDecoder().decode(moreData.subarray(offset, offset + etagSize)) : null;
        offset = offset + etagSize;
        var fileSize = -1;
        if (mode == 11 || mode == 12) {
            let sizeHigh = readUnsignedLeb128(moreData.subarray(offset, offset + 4));
            offset += unsignedLeb128Size(sizeHigh);
            let sizeLow = readUnsignedLeb128(moreData.subarray(offset, offset + 4));
            offset += unsignedLeb128Size(sizeLow);
            var low = sizeLow;
            if (low < 0) low = low + Math.pow(2, 32);
            fileSize = low + (sizeHigh * Math.pow(2, 32));
        }

        this.mimeTypeMap.set(filePath, mimeType);
        this.resultMap.set(filePath, this.convertStatusCode(mode));
        if (etag) this.etagMap.set(filePath, etag);

        var file = this.fileMap.get(filePath)
        if(file == null) {
            file = new Uint8Array(0);
        }
        const combinedSize = file.byteLength + moreData.byteLength - offset;
        var newFile = new Uint8Array(combinedSize);
        newFile.set(file);
        newFile.set(moreData.subarray(offset), file.byteLength);
        this.fileMap.set(filePath, newFile);

        if (mode == 12) {
            // HEAD: header only, carrying the size of the file
            this.sizeMap.set(filePath, fileSize);
            this.fileStatusMap.set(filePath, true);
        } else if (mode == 11) {
            if (combinedSize == fileSize) {
                this.fileStatusMap.set(filePath, true);
            }
        } else {
            this.fileStatusMap.set(filePath, true);
        }
    }
}
function setupNewApp(inst) {
    instances.set(inst.id, inst);
    latestInstanceId = inst.id;
    inst.port.onmessage = ({ data }) => {
        if (data != 'end' && data != 'abort') {
            if (data[0] == STREAMING_MODE) {
                inst.streamingAppEntry.enqueue(data);
            } else {
                inst.appData.enqueue(data);
            }
        }
    }
    pruneInstances();
}

// A sandbox registers from its worker-sandbox.html frame, which lives exactly as long as the
// sandbox does: an instance whose frame has gone is a closed tile or app.
function pruneInstances() {
    // only what was mapped before asking: a client mapped meanwhile may not be listed yet
    let known = new Set(clientInstances.keys());
    // workers too: a sandbox's worker keeps its place while it runs
    return self.clients.matchAll({includeUncontrolled: true, type: 'all'}).then(all => {
        let alive = new Set(all.map(c => c.id));
        instances.forEach((inst, id) => {
            if (inst.sourceId != null && ! alive.has(inst.sourceId))
                instances.delete(id);
        });
        let now = Date.now();
        clientInstances.forEach((id, clientId) => {
            if (alive.has(clientId)) {
                startingWorkers.delete(clientId);
                return;
            }
            // a worker isn't listed until its script, and the importScripts in it, have been answered
            if (! known.has(clientId) || now - (startingWorkers.get(clientId) || 0) < WORKER_START_MS)
                return;
            clientInstances.delete(clientId);
            startingWorkers.delete(clientId);
        });
    });
}

function instanceIdFromUrl(url) {
    try {
        return new URL(url).searchParams.get(INSTANCE_PARAM);
    } catch (e) {
        return null;
    }
}

// The id of the sandbox that made this request. A dedicated worker a sandbox starts is that
// sandbox's: its own requests, such as importScripts, are answered by the same host.
async function instanceIdFor(event) {
    let id = await requesterInstanceId(event);
    if (id != null && event.request.destination == 'worker' && event.resultingClientId) {
        clientInstances.set(event.resultingClientId, id);
        startingWorkers.set(event.resultingClientId, Date.now());
    }
    return id;
}

// Only a navigation is taken at its word, and only for the document it creates: a sub-resource
// naming an id in its own url would otherwise pick which host answers it.
async function requesterInstanceId(event) {
    if (event.clientId && clientInstances.has(event.clientId))
        return clientInstances.get(event.clientId);
    if (event.request.mode === 'navigate') {
        let id = instanceIdFromUrl(event.request.url);
        if (id != null && event.resultingClientId)
            clientInstances.set(event.resultingClientId, id);
        return id;
    }
    if (event.clientId) {
        let client = await self.clients.get(event.clientId);
        let id = client ? instanceIdFromUrl(client.url) : null;
        if (id != null)
            clientInstances.set(event.clientId, id);
        return id;
    }
    return null;
}

// Resolves to {inst} or to {response} when there is no host to ask. A request no instance
// claims - an app navigating within itself, which drops the id from its url - goes to the
// most recent full app, and is refused outright while any tile of this app is running: a tile
// shares this origin, and must never be able to reach a full app's host that way.
async function resolveInstance(event) {
    let id = await instanceIdFor(event);
    if (id != null) {
        let inst = instances.get(id);
        if (inst != null)
            return {inst: inst};
        // The worker restarted and lost its instances: every sandbox registers again.
        self.clients.matchAll().then(clients => clients.forEach(c => c.postMessage({type: 'need-port'})));
        return {response: new Response('', {status: 503})};
    }
    await pruneInstances();
    if (instances.size == 0) {
        self.clients.matchAll().then(clients => clients.forEach(c => c.postMessage({type: 'need-port'})));
        return {response: new Response('', {status: 503})};
    }
    let all = Array.from(instances.values());
    if (all.some(inst => inst.tile))
        return {response: new Response('', {status: 403})};
    let latest = instances.get(latestInstanceId) || all[all.length - 1];
    return {inst: latest};
}

const cacheName = 'BrowserCache_v2';

const precachedAssets = [
    'sandbox.html',
    'sandbox.js',
    'print-preview.html',
    'print-preview.js',
    'purify.min.js',
    'purify.min.js.map',
    'StreamSaver-sandbox.js',
    'worker-sandbox.html',
    'init-sw-sandbox.js',
];

self.addEventListener('install', event =>  {
      event.waitUntil(caches.open(cacheName).then((cache) => {
        return cache.addAll(precachedAssets);
      }));
    self.skipWaiting();
});
self.addEventListener('activate', event => {
    clients.claim();
});

const maxBlockSize = 1024 * 1024 * 5;
const oneMegBlockSize = 1024 * 1024 * 1;

let defaultSrcCSP = "default-src 'self'; ";
let scriptSrcCSP = "script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'; ";
let scriptSrcWithUnsafeCSP = "script-src 'self' 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' data: blob:; ";

let remainderCSP = "style-src 'self' 'unsafe-inline'; style-src-elem 'self' 'unsafe-inline' data:; font-src 'self' data:;img-src 'self' data: blob:;connect-src 'self' data:; media-src 'self' data: blob:; form-action 'self';";
let defaultCSP = defaultSrcCSP + scriptSrcCSP + remainderCSP;
let cspWithUnsafeEval = defaultSrcCSP + scriptSrcWithUnsafeCSP + remainderCSP;
self.onfetch = event => {
    const url = event.request.url;
    let requestURL = new URL(url);
    let cacheKey = requestURL.pathname.substring(1);
    let isInCache = precachedAssets.indexOf(cacheKey) > -1;
    if (isInCache) {
        return cacheFetch(event);
    } else {
        return appFetch(event);
    }
};
function cacheFetch(event) {
    event.respondWith(caches.open(cacheName).then((cache) => {
        return fetch(event.request.url).then((fetchedResponse) => {
            cache.put(event.request, fetchedResponse.clone());
            return fetchedResponse;
        }).catch(() => {
            return cache.match(event.request.url);
        });
    }));
}
// Every response, as a same-origin page without it would let an app reach WebRTC
function withConnectionAllowlist(response) {
    if (response.type == 'error' || response.type == 'opaqueredirect')
        return response;
    const headers = new Headers(response.headers);
    headers.set('Connection-Allowlist', '(response-origin)');
    return new Response(response.body, {status: response.status, statusText: response.statusText, headers: headers});
}
function appFetch(event) {
    event.respondWith(Promise.resolve(appFetchResponse(event)).then(withConnectionAllowlist));
}
function appFetchResponse(event) {
    const url = event.request.url;
    if (url.endsWith('/ping')) {
      return new Response('pong', {
        headers: { 'Access-Control-Allow-Origin': '*' }
      });
    }
    if (downloadUrls.has(url)) {
        downloadUrls.delete(url);
        return new Response('', {
            headers: [['Content-type', 'text/html']].concat(SANDBOX_HEADERS)
        });
    }
    return resolveInstance(event).then(found =>
        found.response != null ? found.response : appResponse(event, found.inst));
}
let SANDBOX_HEADERS = [
    ['Cross-Origin-Embedder-Policy', 'credentialless'],
    ['Cross-Origin-Opener-Policy', 'same-origin'],
    ['Cross-Origin-Resource-Policy', 'same-origin'],
    ['Origin-Agent-Cluster', '?1'],
    ['x-xss-protection', '1; mode=block'],
    ['x-dns-prefetch-control', 'off'],
    ['x-content-type-options', 'nosniff'],
    ['permissions-policy', 'interest-cohort=(), geolocation=(), gyroscope=(), magnetometer=(), accelerometer=(), microphone=(), camera=(self), fullscreen=(self)']
];
function appResponse(event, inst) {
    const url = event.request.url;
    let appName = inst.appName;
    let csp = appName.includes('@CSP_UNSAFE_EVAL') ? cspWithUnsafeEval : defaultCSP;
    let respHeaders = [
        //['Content-type', 'text/html'],
        //['content-security-policy', csp],
        ['Cross-Origin-Embedder-Policy', 'credentialless'],
        ['Cross-Origin-Opener-Policy', 'same-origin'],
        ['Cross-Origin-Resource-Policy', 'same-origin'],
        ['Origin-Agent-Cluster', '?1'],
        ['x-xss-protection', '1; mode=block'],
        ['x-dns-prefetch-control', 'off'],
        ['x-content-type-options', 'nosniff'],
        ['permissions-policy', 'interest-cohort=(), geolocation=(), gyroscope=(), magnetometer=(), accelerometer=(), microphone=(), camera=(self), fullscreen=(self)']
    ];

    const requestedResource = new URL(url);
    if (host == null) {
        host = requestedResource.host;
    }
    if (requestedResource.host != host) {
        return new Response('', {
            status: 404
        });
    }
    let filePath = decodeLoosely(requestedResource.pathname);
    if (event.request.mode === 'navigate' && event.request.method == 'GET' && filePath.startsWith('/peergos/') && !filePath.startsWith('/peergos/recommended-apps/')) {
        respHeaders.push(['Content-type', 'text/html']);
        respHeaders.push(['content-security-policy', csp]);
        let redirectHTML= '<html><body><script>'
        + 'let loc = window.location;'
        + 'let index = loc.pathname.indexOf("/", 1);'
        + 'let pathname = loc.pathname.substring(index);'
        + 'let addr = loc.origin + pathname + loc.search;'
        + 'console.log("addr=" + addr);'
        + 'window.location.replace(addr);'
        + '</script></body></html>';
        return new Response(redirectHTML,
            { headers: respHeaders });
    }
    var method = event.request.method;
    if (event.request.headers.get('range')) {
        if (filePath != inst.streamingFilePath) {
            inst.streamingFilePath = filePath;
            inst.streamingAppEntry = new StreamingEntry(-1);
        }
        let streamingEntry = inst.streamingAppEntry;
        let port = inst.port;

        const bytes = /^bytes\=(\d+)\-(\d+)?$/g.exec(
            event.request.headers.get('range')
        );
        const start = Number(bytes[1]);
        const desiredEnd = Number(bytes[2]);
        var firstBlockSize = oneMegBlockSize - 1;
        if (desiredEnd == 1 || bytes[2] == null) {
            firstBlockSize = 1;
        }
        var end = streamingEntry.firstRun ? firstBlockSize : alignToChunkBoundary(start, Number(bytes[2]));
        if(streamingEntry.fileSize >0 && end > streamingEntry.fileSize - 1) {
            end = streamingEntry.fileSize - 1;
        }
        const seekHi = (start - (start % Math.pow(2, 32)))/Math.pow(2, 32);
        const seekLength = end-start + 1;
        streamingEntry.setSkip();
        port.postMessage({ seekHi: seekHi, seekLo: start, seekLength: seekLength, streamFilePath: filePath })
        return returnRangeRequest(start, end, streamingEntry, appName)
    } else {
        let params = new Map();
        requestedResource.searchParams.forEach( (value, key) => {
            params.set(key, decodeLoosely(value));
        });

        var ignoreBody = false;
        if (method == 'OPTIONS') { //FIXME do not currently support http://www.webdav.org/specs/rfc2518.html
              return new Response('', {
                headers: { 'DAV': '0' }
              })
        } else {
            if (method == 'HEAD') { //https://datatracker.ietf.org/doc/html/rfc2068#page-50 The HEAD method is identical to GET except that the server MUST NOT return a message-body in the response.
                method = 'GET';
                ignoreBody = true;
            }
            var restFilePath = filePath;
            restFilePath = restFilePath.endsWith('/') ? restFilePath.substring(0, restFilePath.length - 1) : restFilePath;
            var isFromRedirect = false;
            var api = "";
            if (filePath.startsWith(dataRequest)) {
                restFilePath = restFilePath.substring(dataRequest.length);
                api = dataRequest;
            } else if (filePath.startsWith(formRequest)) {
                if (method != 'POST') {
                    return new Response('Unknown form action!', {status: 400})
                }
                restFilePath = restFilePath.substring(formRequest.length);
                api = formRequest;
            } else if (filePath.startsWith(chatRequest)) {
                restFilePath = restFilePath.substring(chatRequest.length);
                api = chatRequest;
            } else if (filePath.startsWith(chatRequestV1)) {
                restFilePath = restFilePath.substring(chatRequestV1.length);
                api = chatRequestV1;
            } else if (filePath.startsWith(mailboxRequest)) {
                restFilePath = restFilePath.substring(mailboxRequest.length);
                api = mailboxRequest;
            } else if (filePath.startsWith(contactsRequest) || filePath + '/' == contactsRequest) {
                if (!(method == 'GET' || method == 'PUT' || method == 'POST' || method == 'DELETE')) {
                    return new Response('Unknown contacts action!', {status: 400})
                }
                restFilePath = filePath.length > contactsRequest.length ? restFilePath.substring(contactsRequest.length) : '';
                api = contactsRequest;
            } else if (filePath.startsWith(installAppRequest)) {
                restFilePath = restFilePath.substring(installAppRequest.length);
                api = installAppRequest;
            } else if (filePath.startsWith(saveRequest)) {
                if (!(method == 'POST' || method == 'PUT')) {
                    return new Response('Unknown save action!', {status: 400})
                }
                restFilePath = restFilePath.substring(saveRequest.length);
                api = saveRequest;
            } else if (filePath.startsWith(filePickerRequest)) {
                if (method != 'GET') {
                    return new Response('Unknown file-picker action!', {status: 400})
                }
                restFilePath = restFilePath.substring(filePickerRequest.length);
                api = filePickerRequest;
            } else if (filePath.startsWith(foldersRequest)) {
                if (method != 'GET') {
                    return new Response('Unknown folders action!', {status: 400})
                }
                restFilePath = restFilePath.substring(foldersRequest.length);
                api = foldersRequest;
            } else if (filePath.startsWith(grantsRequest) || filePath + '/' == grantsRequest) {
                if (!(method == 'GET' || method == 'DELETE')) {
                    return new Response('Unknown grants action!', {status: 400})
                }
                restFilePath = filePath.length > grantsRequest.length ? restFilePath.substring(grantsRequest.length) : '';
                api = grantsRequest;
            } else if (filePath.startsWith(folderRequest)) {
                // decodeURI leaves %23 and %3F as they are, so a name in a granted folder that holds # or ? could
                // not be reached: what follows the prefix is decoded segment by segment, in full, instead
                let relative = decodeSegments(requestedResource.pathname.substring(folderRequest.length).replace(/\/$/, ''));
                if (relative == null) {
                    return new Response('Bad path', {status: 400})
                }
                restFilePath = relative;
                api = folderRequest;
            } else if (filePath.startsWith(profileRequest)) {
                if (method != 'GET') {
                    return new Response('Unknown profile action!', {status: 400})
                }
                restFilePath = restFilePath.substring(profileRequest.length);
                api = profileRequest;
            } else if (filePath.startsWith(printRequest)) {
                if (!(method == 'POST')) {
                    return new Response('Unknown print action!', {status: 400})
                }
                restFilePath = restFilePath.substring(printRequest.length);
                api = printRequest;
            } else {
                if (event.request.referrer.length > 0) {
                    let fromUrl = new URL(event.request.referrer);
                    if (fromUrl.pathname.startsWith('/peergos/')) {
                        isFromRedirect = true;
                    }
                }
            }
            var uniqueId = uuid();
            if (method == 'GET' && restFilePath ==  filePath) {
                if (ignoreBody){
                    uniqueId = "HEAD-" + uniqueId;
                } else {
                    uniqueId = "GET-" + uniqueId;
                }
            }

            if (uniqueId == '' && method != 'GET') {
                return new Response('Unexpected url', {status: 400})
            }
            if (method == 'PATCH' && "append" != event.request.headers.get('X-Update-Range').toLowerCase()) {
                return new Response('X-Update-Range:append header expected', {status: 400})
            }
            if (method == 'GET' && appName.includes('@APP_DEV_MODE')) {
                return (
                    (async function() {
                        const responseFromNetwork = await fetch(filePath, { method: 'GET' });
                        let clonedResponse = responseFromNetwork.clone();
                        if (clonedResponse.status == 200) {
                            return clonedResponse.arrayBuffer().then(data => {
                                respHeaders.push(['content-security-policy', csp]);
                                respHeaders.push(['content-type', clonedResponse.headers.get('content-type')]);
                                respHeaders.push(['content-length', clonedResponse.headers.get('content-length')]);
                                return new Response(data, {
                                  status: 200,
                                  headers: respHeaders
                                });
                            });
                        } else {
                            return responseFromNetwork;
                        }
                    })()
                )
            } else {
                return (
                    (async function() {
                        var formData = null;
                        var buffer = null;
                        if (method == 'POST' || method == 'PUT') {
                            formData = await event.request.clone().formData().catch(err => null);
                            if (formData != null) {
                                let encoder = new TextEncoder();
                                buffer = encoder.encode(formToJSON(formData));
                            }
                        }
                        if (formData == null) {
                            buffer = await event.request.clone().arrayBuffer().catch(err => err)
                            if (buffer instanceof Error) {
                                return new Response('Unexpected error!', {status: 400})
                            }
                        }
                        inst.port.postMessage({ filePath: restFilePath, requestId: uniqueId, api: api, apiMethod: method, bytes: buffer,
                            hasFormData: formData != null, params: params, isFromRedirect: isFromRedirect, isNavigate: event.request.mode == 'navigate',
                            ifMatch: event.request.headers.get('If-Match')});
                        return returnAppData(inst, method, restFilePath, uniqueId, ignoreBody);
                    })()
                )
            }
        }
    }
}
//https://stackoverflow.com/questions/105034/how-to-create-guid-uuid
function uuid() {
  return '-' + ([1e7]+-1e3+-4e3+-8e3+-1e11).replace(/[018]/g, c =>
    (c ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> c / 4).toString(16)
  );
}
function returnAppData(inst, method, filePath, uniqueId, ignoreBody) {
    let appData = inst.appData;
    let appName = inst.appName;
    return new Promise(function(resolve, reject) {
        let key = filePath + uniqueId;
        let pump = () => {
            if (!appData.isReady(key)) {
                setTimeout(pump, 100)
            } else {
                let fileData = appData.getAndRemoveFile(key)
                resolve(fileData);
            }
        }
        pump()
    }).then(function(fileData, err) {
        let csp = appName.includes('@CSP_UNSAFE_EVAL') ? cspWithUnsafeEval : defaultCSP;
        let respHeaders = [
            ['content-security-policy', csp],
            ['Cross-Origin-Embedder-Policy', 'credentialless'],
            ['Cross-Origin-Opener-Policy', 'same-origin'],
            ['Cross-Origin-Resource-Policy', 'same-origin'],
            ['Origin-Agent-Cluster', '?1'],
            ['x-xss-protection', '1; mode=block'],
            ['x-dns-prefetch-control', 'off'],
            ['x-content-type-options', 'nosniff'],
            ['referrer-policy', 'no-referrer'],
            ['permissions-policy', 'interest-cohort=(), geolocation=(), gyroscope=(), magnetometer=(), accelerometer=(), microphone=(), camera=(self), fullscreen=(self)']
        ];
        if (fileData.statusCode == 201) {
            //https://developer.mozilla.org/en-US/docs/Web/HTTP/Status/201
            let location = new TextDecoder().decode(fileData.file);
            respHeaders.push(['location', location]);
            return new Response(null, {
                status: fileData.statusCode,
                headers: respHeaders
            });
        } else if (method == 'PATCH' && fileData.statusCode == 204) {
            //https://developer.mozilla.org/en-US/docs/Web/HTTP/Methods/PATCH
            let location = new TextDecoder().decode(fileData.file);
            respHeaders.push(['Content-Location', location]);
            return new Response(null, {
                status: fileData.statusCode,
                headers: respHeaders
            });
        } else {
            respHeaders.push(['Content-Type', fileData.mimeType]);
            respHeaders.push(['Content-Length', fileData.size != null ? fileData.size : fileData.file.byteLength]);
            if (fileData.etag) respHeaders.push(['ETag', fileData.etag]);
            return new Response(fileData.file.byteLength == 0 || ignoreBody ? null : fileData.file, {
                status: fileData.statusCode,
                headers: respHeaders
            });
        }
    });
}
// decodeURI, where a % that is no escape, as in a folder named "100% done", stands for itself rather than failing the request
function decodeLoosely(text) {
    try {
        return decodeURI(text.replace(/%(?![0-9a-f]{2})/gi, '%25'));
    } catch (e) {
        return text;
    }
}
// A segment that decodes to hold a slash would read as two, so it is refused, as is a malformed escape.
function decodeSegments(path) {
    try {
        let segments = path.split('/').map(decodeURIComponent);
        return segments.some(s => s.includes('/')) ? null : segments.join('/');
    } catch (e) {
        return null;
    }
}
function alignToChunkBoundary(start, end) {
    if (end) {
        let modifiedEnd = end - start > maxBlockSize ?
            alignToChunkBoundary(start) : end;
        return modifiedEnd;
    } else {
        let endOfRange = ((Math.floor(start / maxBlockSize) + 1) * maxBlockSize) - 1;
        let len = endOfRange - start;
        if(len < oneMegBlockSize) {
            endOfRange = endOfRange + maxBlockSize;
        }
        return endOfRange;
    }
}
//https://stackoverflow.com/questions/41431322/how-to-convert-formdata-html5-object-to-json
function formToJSON( formData ) {
  let output = {};
  formData.forEach(
    ( value, key ) => {
      // Check if property already exist
      if ( Object.prototype.hasOwnProperty.call( output, key ) ) {
        let current = output[ key ];
        if ( !Array.isArray( current ) ) {
          // If it's not an array, convert it to an array.
          current = output[ key ] = [ current ];
        }
        current.push( value ); // Add the new value to the array.
      } else {
        output[ key ] = value;
      }
    }
  );
  return JSON.stringify( output );
}
function returnRangeRequest(start, end, streamingEntry, appName) {
    return new Promise(function(resolve, reject) {
        let pump = (currentCount) => {
            const store = streamingEntry.bytes;
            if (streamingEntry.getSkip() || (end > 0 && store.byteLength != end-start + 1) || store.byteLength == 0) {
                if(currentCount > 30) {
                    resolve(null);
                } else {
                    setTimeout(function(){pump(++currentCount);}, 1000);
                }
            } else {
                resolve(store);
            }
        }
        pump(0);
    }).then(function(arrayBuffer, err) {
        const fileSize = streamingEntry.getFileSize();
        const mimeType = streamingEntry.getMimeType();
        let csp = appName.includes('@CSP_UNSAFE_EVAL') ? cspWithUnsafeEval : defaultCSP;

        let respHeaders = [
            ['content-security-policy', csp],
            ['Cross-Origin-Embedder-Policy', 'credentialless'],
            ['Cross-Origin-Opener-Policy', 'same-origin'],
            ['Cross-Origin-Resource-Policy', 'same-origin'],
            ['Origin-Agent-Cluster', '?1'],
            ['x-xss-protection', '1; mode=block'],
            ['x-dns-prefetch-control', 'off'],
            ['x-content-type-options', 'nosniff'],
            ['referrer-policy', 'no-referrer'],
            ['permissions-policy', 'interest-cohort=(), geolocation=(), gyroscope=(), magnetometer=(), accelerometer=(), microphone=(), camera=(self), fullscreen=(self)']
        ];
        if (arrayBuffer == null) {
            respHeaders.push(['Content-Range', `*/${fileSize}`]);
            return new Response(null, {
              status: 416,
              statusText: 'Range Not Satisfiable',
              headers: respHeaders
            });
        } else {
            const bytesProvided = start +  arrayBuffer.byteLength - 1;
            respHeaders.push(['content-type', mimeType]);
            respHeaders.push(['accept-ranges', 'bytes']);
            respHeaders.push(['Content-Range', `bytes ${start}-${bytesProvided}/${fileSize}`]);
            respHeaders.push(['content-length', arrayBuffer.byteLength]);
            let streamEtag = streamingEntry.getEtag();
            if (streamEtag) respHeaders.push(['ETag', streamEtag]);

            return new Response(arrayBuffer, {
              status: 206,
              statusText: 'Partial Content',
              headers: respHeaders
            });
        }
    });
}
function unsignedLeb128Size(value) {
    var remaining = value >> 7;
    var count = 0;
    while (remaining != 0) {
        remaining >>= 7;
        count++;
    }
    return count + 1;
}
function readUnsignedLeb128(value) {
    var result = 0;
    var cur;
    var count = 0;
    do {
        cur = value[count];
        result |= (cur & 0x7f) << (count * 7);
        count++;
    } while (((cur & 0x80) == 0x80) && count < 5);
    if ((cur & 0x80) == 0x80) {
        throw new Error("invalid LEB128 sequence");
    }
    return result;
}