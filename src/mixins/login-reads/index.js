// What signing in reads, up to the first listing of the drive, kept by the local server so the
// next sign in is fast and works offline.
const loopback = require("../loopback/index.js");
const localServer = require("../localserver/index.js");

module.exports = {
    start() {
        if (loopback.isLoopbackHost(window.location.hostname))
            peergos.shared.user.fs.OfflineCaps.startRecording();
    },
    cancel() {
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
    }
}
