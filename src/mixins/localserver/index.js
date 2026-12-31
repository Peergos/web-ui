// POST to the peergos server running on this machine. Errors come back as the message the
// server put in the Trailer header, so a caller can show what actually went wrong.
module.exports = {
    methods: {
        // timeoutMillis, if given, is how long the server has to answer once the request, which needs a body, is on its way
        localPost(url, body, responseType, timeoutMillis) {
            // a secret link's page doesn't have it
            const auth = window.peergosLocalAuth;
            return (auth ? auth.headers() : Promise.resolve({})).then(headers => new Promise(function(resolve, reject) {
                var req = new XMLHttpRequest();
                req.open('POST', url);
                for (const name in headers)
                    req.setRequestHeader(name, headers[name]);
                req.responseType = responseType != null ? responseType : 'json';

                req.onload = function() {
                    // This is called even on 404 etc so check the status
                    if (req.status == 200) {
                        resolve(req.response);
                    } else {
                        try {
                            let trailer = req.getResponseHeader("Trailer");
                            if (trailer == null) {
                                reject('Unexpected error from server. Status code: ' + req.status);
                            } else {
                                // the server form encodes the message, so spaces arrive as +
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

                if (timeoutMillis != null) {
                    // while uploads, say, use all the connections there are, the browser holds a request back.
                    // Firefox only calls a body loaded once the answer comes, but its progress in time
                    const start = Date.now();
                    req.upload.onprogress = () => { req.timeout = Date.now() - start + timeoutMillis; };
                }
                req.send(body != null ? body : new Int8Array(0));
            }))
        }
    }
}
