import peergos.shared.util.ArrayOps;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * The browser's SHA-256 of a stream, which a post or a chat message hashes its media with, must
 * finish whatever the stream does: thousands of reads, or a read that fails.
 *
 * Thousands of reads are what a file of some 20 GiB takes in 5 MiB reads. Here short reads get
 * there over a 23 MiB stream, so its hash can still be checked against Java's, answered both
 * later, as a file is read, and at once, as bytes already in memory are. It is also read whole
 * 5 MiB at a time, as files are, and its first 1 MiB as a stream read in one go.
 *
 * Usage: java -cp ../server/Peergos.jar StreamSha256Test.java [firefox|chromium|webkit] [url]
 */
public class StreamSha256Test {

    private static final int SIZE = 23 * 1024 * 1024 + 7;
    private static final int MAX_READ = 1000;
    private static final int SMALL = 1024 * 1024 + 3;

    public static void main(String[] args) throws Exception {
        run(args);
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));

        Server own = given == null ? Server.start(Paths.get("..", "server").toAbsolutePath().normalize()) : null;
        String url = own != null ? own.url() : given;
        Path downloads = Temp.directory("peergos-sha256-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url.endsWith("/") ? url : url + "/");
            d.waitForScript("app loaded", "document.querySelector('input[name=username]')", 60_000);

            String expected = ArrayOps.bytesToHex(MessageDigest.getInstance("SHA-256")
                    .digest(Blake3AgreementTest.deterministic(SIZE)));
            String expectedSmall = ArrayOps.bytesToHex(MessageDigest.getInstance("SHA-256")
                    .digest(Arrays.copyOf(Blake3AgreementTest.deterministic(SIZE), SMALL)));

            d.script(page());
            d.waitForScript("every stream hashed or failed", "window.__shaDone", 180_000);
            Object err = d.script("return window.__shaError");
            if (err != null)
                throw new IllegalStateException("browser reported: " + err);
            @SuppressWarnings("unchecked")
            Map<String, Object> got = (Map<String, Object>) d.script("return window.__sha");

            List<String> failures = new ArrayList<>();
            for (String key : new String[]{"later", "at once", "whole reads"})
                if (! expected.equals(got.get(key)))
                    failures.add(key + ": " + got.get(key) + ", not " + expected);
            if (! expectedSmall.equals(got.get("small")))
                failures.add("small: " + got.get("small") + ", not " + expectedSmall);
            String[][] fails = {{"read fails", "read 3 failed"}, {"small read fails", "read 0 failed"}};
            for (String[] f : fails)
                if (! String.valueOf(got.get(f[0])).startsWith("failed") || ! String.valueOf(got.get(f[0])).contains(f[1]))
                    failures.add(f[0] + ": " + got.get(f[0]) + ", not failed with \"" + f[1] + "\"");
            if (! failures.isEmpty())
                throw new AssertionError("streamSha256 over " + SIZE + " bytes in reads of at most "
                        + MAX_READ + ":\n  " + String.join("\n  ", failures));
            System.out.println("PASS: " + engine + " hashes " + SIZE + " bytes in "
                    + ((SIZE + MAX_READ - 1) / MAX_READ) + " reads as java does, and fails a failed read, in "
                    + d.script("return window.__shaMs") + " ms");
        } finally {
            if (own != null)
                own.close();
        }
    }

    private static String page() {
        return """
            window.__sha = {}; window.__shaDone = false; window.__shaError = null;
            (async function() {
              try {
                const size = %d, small = %d, shortRead = %d;
                // Blake3AgreementTest's bytes
                const data = new Uint8Array(size);
                let x = (size + 1) | 0;
                for (let i = 0; i < size; i++) {
                  x = (Math.imul(x, 1103515245) + 12345) | 0;
                  data[i] = (x >>> 16) & 0xff;
                }
                const channel = new MessageChannel();
                const queue = [];
                channel.port1.onmessage = () => queue.shift()();
                const inATask = f => { queue.push(f); channel.port2.postMessage(0); };

                function reader(answer, failAt, maxRead = shortRead) {
                  let pos = 0, reads = 0;
                  return {
                    readIntoArray: function(res, offset, length) {
                      const f = peergos.shared.util.Futures.incomplete();
                      const k = reads++;
                      answer(() => {
                        if (k == failAt)
                          return f.completeExceptionally(java.lang.Throwable.of(new Error('read ' + k + ' failed')));
                        const n = Math.min(length, maxRead, size - pos);
                        new Int8Array(res.buffer, (res.byteOffset || 0) + offset, n).set(data.subarray(pos, pos + n));
                        pos += n;
                        f.complete({value_0: n});
                      });
                      return f;
                    }
                  };
                }
                function hash(r, length = size) {
                  return new Promise(resolve => {
                    const t = setTimeout(() => resolve('never completed'), 30000);
                    const fut = new scryptJS.NativeScryptJS().streamSha256(r, length);
                    fut.thenApply(h => {
                      clearTimeout(t);
                      let s = '';
                      for (let i = 0; i < h.length; i++) s += ((h[i] & 0xff) + 256).toString(16).slice(1);
                      resolve(s);
                      return null;
                    }).exceptionally(e => { clearTimeout(t); resolve('failed: ' + e); return null; });
                  });
                }
                const t0 = performance.now();
                window.__sha['later'] = await hash(reader(inATask, -1));
                window.__sha['at once'] = await hash(reader(f => f(), -1));
                window.__sha['read fails'] = await hash(reader(inATask, 3));
                window.__sha['whole reads'] = await hash(reader(inATask, -1, size));
                window.__sha['small'] = await hash(reader(inATask, -1, size), small);
                window.__sha['small read fails'] = await hash(reader(inATask, 0, size), small);
                window.__shaMs = Math.round(performance.now() - t0);
              } catch (e) {
                window.__shaError = '' + (e && e.stack ? e.stack : e);
              }
              window.__shaDone = true;
            })();
            """.formatted(SIZE, SMALL, MAX_READ);
    }
}
