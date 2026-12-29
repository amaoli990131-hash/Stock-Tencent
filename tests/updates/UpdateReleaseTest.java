package cn.investdesk.mobile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

/** Standalone JVM only. All HTTP requests, including redirects, go to in-memory fixtures. */
public final class UpdateReleaseTest {
    private static final String REPO = "amaoli990131-hash/Stock-Tencent";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases";
    private static final String DIRECT = "https://github.com/" + REPO + "/releases/download/v1.2.0/InvestDesk-1.2.0.apk";
    private static final String ASSET = API + "/assets/12345678901";
    private static final String CDN = "https://release-assets.githubusercontent.com/assets/abc?test=1";
    private static final String APK = "abcdefghij";
    private static final String SHA = "72399361da6a7754fec986dca5b7cbaf1c810a28ded4abaf56b2106d06cb78b0";
    private static final String METADATA = "{\"tag_name\":\"v1.2.0\",\"draft\":false,\"prerelease\":false,"
        + "\"assets\":[{\"id\":12345678901,\"name\":\"InvestDesk-1.2.0.apk\",\"state\":\"uploaded\","
        + "\"size\":10,\"digest\":\"sha256:" + SHA + "\"}]}";
    private static final UpdateRelease.Progress NOOP = (attempt, received) -> {};
    private static int calls;
    private static Responder handler;

    private interface Responder { void respond(Fake c) throws IOException; }

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private static void serve(Responder responder) {
        calls = 0;
        handler = responder;
    }

    private static final class Fake extends HttpURLConnection {
        private String body = "", location, range;
        private int length;
        Fake(URL url) { super(url); }
        void reply(int code, String content) { responseCode = code; body = content; length = content.length(); }
        void redirect(String target) { reply(302, ""); location = target; }
        void partial(String header) { reply(206, APK.substring(4)); range = header; }
        void expect(String address) { check(address.equals(url.toString()), "unexpected URL " + url); }
        void expectResume() { check("bytes=4-".equals(getRequestProperty("Range")), "lost partial data"); }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() throws IOException {
            if (responseCode == -1) {
                check(!getInstanceFollowRedirects(), "redirects must be checked before following");
                ++calls;
                handler.respond(this);
            }
            return responseCode;
        }
        @Override public String getHeaderField(String key) {
            if ("Location".equalsIgnoreCase(key)) return location;
            if ("Content-Range".equalsIgnoreCase(key)) return range;
            if ("Content-Length".equalsIgnoreCase(key)) return String.valueOf(length);
            if ("Content-Type".equalsIgnoreCase(key)) return url.getPath().endsWith("/latest")
                ? "application/json" : "application/octet-stream";
            return null;
        }
        @Override public InputStream getInputStream() throws IOException {
            if (getResponseCode() >= 400) throw new IOException("HTTP " + responseCode);
            return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static UpdateRelease metadata() throws Exception {
        check(UpdateRelease.newer("1.10.0", "1.2.9"), "version components must be numeric");
        check(!UpdateRelease.newer("1.1.9", "1.2.0"), "no downgrade");
        serve(c -> { c.expect(API + "/latest"); c.reply(200, METADATA); });
        check(UpdateRelease.latest("1.2.0") == null, "ignore installed release");
        UpdateRelease result = UpdateRelease.latest("1.1.1");
        check(result != null && "1.2.0".equals(result.version), "release not found");
        serve(c -> c.reply(200, METADATA.replace("\"prerelease\":false", "\"prerelease\":true")));
        check(UpdateRelease.latest("1.1.1") == null, "reject preview release");
        return result;
    }

    private static void expectFailure(UpdateRelease release, File file, String reason) throws Exception {
        try {
            release.download(file, NOOP);
            throw new AssertionError(reason);
        } catch (IOException expected) {
            check(calls > 0 && calls <= 3, "unexpected retry count " + calls);
        }
    }

    private static void verifyFile(File file) throws IOException {
        check(Arrays.equals(Files.readAllBytes(file.toPath()), APK.getBytes(StandardCharsets.US_ASCII)),
            "wrong bytes after recovery");
    }

    private static void recover(UpdateRelease release, File file) throws Exception {
        serve(c -> {
            if (calls == 1) {
                c.expect(DIRECT);
                c.reply(200, APK.substring(0, 4));
                c.length = APK.length(); // Premature end of a full 200 response.
            } else if (calls == 2) {
                c.expect(ASSET);
                check("application/octet-stream".equals(c.getRequestProperty("Accept")), "API needs binary Accept");
                c.expectResume();
                c.redirect(CDN);
            } else {
                c.expect(CDN);
                c.expectResume();
                c.partial("bytes 4-9/10");
            }
        });
        release.download(file, NOOP);
        check(calls == 3, "expected direct, fallback and redirected requests");
        verifyFile(file);

        // Start a new call with a partial on disk. Some hosts ignore Range.
        Files.write(file.toPath(), APK.substring(0, 4).getBytes(StandardCharsets.US_ASCII));
        serve(c -> { c.expectResume(); c.reply(200, APK); });
        release.download(file, NOOP);
        check(calls == 1, "200 must replace the partial file, not append to it");
        verifyFile(file);

        Files.write(file.toPath(), APK.substring(0, 4).getBytes(StandardCharsets.US_ASCII));
        serve(c -> { c.expectResume(); c.reply(503, ""); });
        expectFailure(release, file, "persistent outage accepted");
        check(calls == 3 && file.length() == 4, "outage must preserve progress after retries");
        serve(c -> { c.expectResume(); c.partial("bytes 4-9/10"); });
        release.download(file, NOOP);
        verifyFile(file);
    }

    private static void cancelAndResume(UpdateRelease release, File file) throws Exception {
        Files.deleteIfExists(file.toPath());
        serve(c -> {
            c.reply(200, APK.substring(0, 4));
            c.length = APK.length();
        });
        try {
            release.download(file, (attempt, received) -> {
                if (received == 4) throw new InterruptedIOException("paused");
            });
            throw new AssertionError("user cancellation ignored");
        } catch (InterruptedIOException expected) {
            check(calls == 1 && file.length() == 4, "pause must preserve progress and suppress retries");
        }
        serve(c -> {
            c.expectResume();
            if (calls == 1) throw new SocketTimeoutException("timeout");
            c.expect(ASSET);
            c.partial("bytes 4-9/10");
        });
        release.download(file, NOOP);
        check(calls == 2, "a timeout should trigger fallback, unlike user cancellation");
        verifyFile(file);
    }

    private static void rejectInvalid(UpdateRelease release, File file) throws Exception {
        Files.write(file.toPath(), APK.substring(0, 4).getBytes(StandardCharsets.US_ASCII));
        // Body would match the expected digest, but the announced offset is wrong.
        serve(c -> c.partial("bytes 3-9/10"));
        expectFailure(release, file, "accepted an inconsistent Content-Range");
        Files.deleteIfExists(file.toPath());
        serve(c -> {
            check(!"github.com.invalid".equals(c.getURL().getHost()), "redirect escaped GitHub");
            c.redirect("https://github.com.invalid/file.apk");
        });
        expectFailure(release, file, "accepted an untrusted redirect");
        serve(c -> c.reply(200, "abcdefghix"));
        expectFailure(release, file, "accepted a same-size file with an incorrect digest");
        check(file.length() == 0, "retained a corrupt file");
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> !protocol.startsWith("http") ? null : new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL u) {
                check("https".equals(u.getProtocol()), "unexpected protocol");
                return new Fake(u);
            }
        });
        File file = Files.createTempFile(Paths.get(args[0]), "update-", ".part").toFile();
        try {
            UpdateRelease release = metadata();
            recover(release, file);
            cancelAndResume(release, file);
            rejectInvalid(release, file);
            System.out.println("Update release checks passed.");
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
