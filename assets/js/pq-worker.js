// Web worker for the post-quantum signatures: SLH-DSA-SHA2-128f signing takes a few hundred ms in JS, and verifying
// either kind takes long enough that a batch of them holds the page
// mldsa.js publishes itself on window
self.window = self;
importScripts('/js/mldsa.js', '/js/slhdsa.js');

self.onmessage = function(e) {
    var d = e.data;
    try {
        if (d.op === 'slhdsa-sign') {
            var slh = self.slh_dsa_sha2_128f;
            var keys = slh.keygen(d.seed);
            // hedged signing, as FIPS 205 recommends
            var sig = slh.sign(keys.secretKey, d.message, d.context, self.crypto.getRandomValues(new Uint8Array(slh.signRandBytes)));
            self.postMessage({id: d.id, result: sig}, [sig.buffer]);
        } else if (d.op === 'slhdsa-verify') {
            self.postMessage({id: d.id, result: self.slh_dsa_sha2_128f.verify(d.publicKey, d.message, d.signature, d.context)});
        } else if (d.op === 'mldsa-verify') {
            self.postMessage({id: d.id, result: self.ml_dsa44.verify(d.publicKey, d.message, d.signature)});
        } else
            throw new Error('Unknown op: ' + d.op);
    } catch (err) {
        self.postMessage({id: d.id, error: err.toString()});
    }
};
