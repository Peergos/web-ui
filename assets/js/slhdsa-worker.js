// Web worker for SLH-DSA-SHA2-128f signing, which takes a few hundred ms in JS.
importScripts('/js/slhdsa.js');

self.onmessage = function(e) {
    try {
        var slh = self.slh_dsa_sha2_128f;
        var keys = slh.keygen(e.data.seed);
        // hedged signing, as FIPS 205 recommends
        var sig = slh.sign(keys.secretKey, e.data.message, e.data.context, self.crypto.getRandomValues(new Uint8Array(slh.signRandBytes)));
        self.postMessage({id: e.data.id, result: sig}, [sig.buffer]);
    } catch (err) {
        self.postMessage({id: e.data.id, error: err.toString()});
    }
};
