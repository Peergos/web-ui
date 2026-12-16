// What signing in reads, up to the first listing of the drive, kept by the local server so the
// next sign in is fast and works offline.
const loopback = require("../loopback/index.js");
const localServer = require("../localserver/index.js");
// what waits for those reads to be kept, so that its own reads are not kept with them
let afterFinish = [];

module.exports = {
    start() {
        if (loopback.isLoopbackHost(window.location.hostname))
            peergos.shared.user.fs.OfflineCaps.startRecording();
    },
    cancel() {
        afterFinish = [];
        peergos.shared.user.fs.OfflineCaps.cancelRecording();
    },
    finish(context) {
        if (! peergos.shared.user.fs.OfflineCaps.isRecording())
            return;
        let read = peergos.shared.user.fs.OfflineCaps.stopRecording(context);
        let groups = Array.from(read.groups)
            .map(g => ({owner: g.owner, writer: g.writer, caps: Array.from(g.caps)}));
        let body = {owner: read.owner, groups: groups, fragments: Array.from(read.fragments)};
        localServer.methods.localPost("/peergos/v0/offline/login", JSON.stringify(body))
            .catch(e => console.log("Couldn't keep what signing in read offline: " + e));
        afterFinish.splice(0).forEach(f => f());
    },
    // runs f once what signing in reads has been kept, or now if nothing is being kept
    whenFinished(f) {
        if (peergos.shared.user.fs.OfflineCaps.isRecording())
            afterFinish.push(f);
        else
            f();
    }
}
