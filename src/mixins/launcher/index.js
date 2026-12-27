module.exports = {
    methods: {
        loadShortcutsFile: function(launcherApp) {
            return this.loadJsonMapFile(launcherApp, 'shortcuts.json');
        },
        updateShortcutsFile: function(launcherApp, shortcutsMap) {
            return this.updateJsonMapFile(launcherApp, 'shortcuts.json', shortcutsMap);
        },
        loadJsonMapFile: function(launcherApp, filename) {
            let that = this;
            let filePath = peergos.client.PathUtils.directoryToPath([filename]);
            let future = peergos.shared.util.Futures.incomplete();

            launcherApp.existsInternal(filePath).thenApply(status => {
                if (status.value_0 != 0) {
                    future.complete(new Map());
                } else {
                    launcherApp.readInternal(filePath).thenApply(data => {
                        let obj;
                        try {
                            obj = JSON.parse(new TextDecoder().decode(data));
                            if (obj == null || typeof obj != "object" || Array.isArray(obj))
                                obj = {};
                        } catch (unreadable) {
                            // nothing in it can be kept, so it is written afresh
                            obj = {};
                        }
                        future.complete(new Map(Object.entries(obj)));
                    }).exceptionally(function(throwable) {//File not found
                        that.showSpinner = false;
                        if (String(throwable.detailMessage).startsWith("File not found")) {
                            future.complete(new Map());
                        } else {
                            // not "no shortcuts": the caller would write back a map holding
                            // only its own change, and every other shortcut would be lost
                            console.log('Unable to load file: ' + filename);
                            future.completeExceptionally(throwable);
                        }
                    });
                }
            }).exceptionally(t => future.completeExceptionally(t));
            return future;
        },
        updateJsonMapFile: function(launcherApp, filename, map) {
            let obj = Object.fromEntries(map);
            let filePath = peergos.client.PathUtils.directoryToPath([filename]);
            let encoder = new TextEncoder();
            let uint8Array = encoder.encode(JSON.stringify(obj));
            let bytes = convertToByteArray(uint8Array);
            return launcherApp.writeInternal(filePath, bytes);
        },
	}
}
