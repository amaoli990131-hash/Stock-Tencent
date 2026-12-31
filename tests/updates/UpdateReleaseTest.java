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
    private static final String PACKAGE = "cn.investdesk.mobile";
    private static final String STORAGE = "https://storage.example.invalid:9443/storage/v1/object/public/investdesk-updates";
    private static final String MANIFEST = "{\"packageName\":\"" + PACKAGE + "\",\"version\":\"1.2.0\","
            + "\"versionCode\":8,\"size\":10,\"sha256\":\"" + SHA + "\",\"url\":\"https://other.invalid/?token=SECRET\"}";
    private static final String METADATA = "{\"tag_name\":\"v1.2.0\",\"body\":\"投研台\",\"draft\":false,\"prerelease\":false,"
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
        void reply(int code, String content) {
            responseCode = code;
            body = content;
            length = content.getBytes(StandardCharsets.UTF_8).length;
        }
        void redirect(String target) { reply(302, ""); location = target; }
        void partial(String header) { reply(206, APK.substring(4)); range = header; }
        void expect(String address) { check(address.equals(url.toString()), "unexpected URL " + url); }
        void expectResume() { check("bytes=4-".equals(getRequestProperty("Range")), "lost partial data"); }
        void expectFresh() { check(getRequestProperty("Range") == null, "clean retry sent a Range"); }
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

    private static void metadataRetries() throws Exception {
        serve(c -> {
            c.expect(API + "/latest");
            if (calls == 1) throw new SocketTimeoutException(CDN);
            c.reply(200, METADATA);
        });
        check(UpdateRelease.latest("1.1.1") != null && calls == 2, "retry metadata timeout once");
        serve(c -> {
            c.reply(200, METADATA);
            if (calls == 1) c.length++; // A parseable JSON body can still be truncated.
        });
        check(UpdateRelease.latest("1.1.1") != null && calls == 2, "check metadata length in UTF-8 bytes");
        for (int status : new int[]{503, 403, 429}) {
            serve(c -> { c.expect(API + "/latest"); c.reply(status, ""); });
            try {
                UpdateRelease.latest("1.1.1");
                throw new AssertionError("metadata HTTP " + status + " ignored");
            } catch (UpdateRelease.HttpError expected) {
                check(calls == (status == 503 ? 2 : 1), "metadata retry count for HTTP " + status);
                check(expected.code == status && "api.github.com".equals(UpdateRelease.host(expected)),
                    "missing metadata diagnostics");
            }
        }
        serve(c -> {
            if (calls == 1) { c.expect(API + "/latest"); c.reply(404, ""); }
            else { c.expect(API + "?per_page=1"); c.reply(200, "[]"); }
        });
        check(UpdateRelease.latest("1.1.1") == null && calls == 2, "404 should check the release list");
        serve(c -> c.reply(404, ""));
        try {
            UpdateRelease.latest("1.1.1");
            throw new AssertionError("an inaccessible release list must not mean up to date");
        } catch (UpdateRelease.HttpError expected) {
            check(calls == 2 && expected.code == 404, "report HTTP 404 when both endpoints fail");
        }
    }

    private static IOException expectFailure(UpdateRelease release, File file, String reason) throws Exception {
        try {
            release.download(file, NOOP);
            throw new AssertionError(reason);
        } catch (IOException expected) {
            check(calls > 0 && calls <= 3, "unexpected retry count " + calls);
            return expected;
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

    private static void cleanRetry(UpdateRelease release, File file, String cached, Responder resume) throws Exception {
        Files.write(file.toPath(), cached.getBytes(StandardCharsets.US_ASCII));
        boolean[] reset = {false};
        serve(c -> {
            if (calls == 1 && resume != null) {
                c.expect(DIRECT);
                c.expectResume();
                resume.respond(c);
            } else {
                check(reset[0] && file.length() == 0, "failed resume did not reset progress and cache");
                c.expect(ASSET);
                c.expectFresh();
                c.reply(200, APK);
            }
        });
        release.download(file, (attempt, received) -> {
            if (attempt == 4 && received == 0) reset[0] = true;
        });
        check(calls == (resume == null ? 1 : 2), "expected one clean request");
        verifyFile(file);
    }

    private static void corruptCache(UpdateRelease release, File file) throws Exception {
        cleanRetry(release, file, "xxxx", c -> c.partial("bytes 4-9/10"));
        cleanRetry(release, file, "xxxxefghij", null);
        // Even if appending would produce the expected digest, an ambiguous range must be discarded.
        String prefix = APK.substring(0, 4);
        cleanRetry(release, file, prefix, c -> c.partial(null));
        cleanRetry(release, file, prefix, c -> c.partial("bytes 3-9/10"));
        cleanRetry(release, file, prefix, c -> c.partial("bytes 4-9/11"));
        cleanRetry(release, file, prefix, c -> { c.partial("bytes 4-9/10"); c.length--; });
        cleanRetry(release, file, prefix, c -> c.reply(416, ""));

        Files.write(file.toPath(), "xxxx".getBytes(StandardCharsets.US_ASCII));
        serve(c -> {
            if (calls == 1) { c.expectResume(); c.partial("bytes 4-9/10"); }
            else { c.expectFresh(); c.reply(200, "abcdefghix"); }
        });
        IOException error = expectFailure(release, file, "accepted repeated digest mismatch");
        check(calls == 2 && file.length() == 0 && error instanceof UpdateRelease.InvalidDownload,
            "a second corrupt download must be rejected and cleared without another retry");
        check("安装包 SHA-256 校验失败".equals(UpdateRelease.reason(error))
            && "api.github.com".equals(UpdateRelease.host(error)), "missing digest diagnosis");
    }

    private static void clientErrors(UpdateRelease release, File file) throws Exception {
        Files.deleteIfExists(file.toPath());
        serve(c -> {
            if (calls == 1) { c.expect(DIRECT); c.reply(403, ""); }
            else if (calls == 2) { c.expect(ASSET); c.redirect(CDN); }
            else { c.expect(CDN); c.reply(403, ""); }
        });
        IOException denied = expectFailure(release, file, "accepted HTTP 403");
        check(calls == 3, "HTTP 403 should allow only one alternate source");
        check("GitHub 返回 HTTP 403".equals(UpdateRelease.reason(denied))
            && "release-assets.githubusercontent.com".equals(UpdateRelease.host(denied)),
            "diagnostics should report the failing CDN host without its signed URL");
        serve(c -> c.reply(429, ""));
        expectFailure(release, file, "accepted HTTP 429");
        check(calls == 1, "must not retry rate-limited requests");
        check(UpdateRelease.host(new UpdateRelease.HttpError(403, "token.githubusercontent.com")) == null,
            "unapproved host leaked");
        check("连接超时".equals(UpdateRelease.reason(new SocketTimeoutException(CDN))),
            "timeout should use a fixed diagnosis");
        IOException unknown = new IOException(CDN);
        check(UpdateRelease.reason(unknown) == null && UpdateRelease.host(unknown) == null,
            "untrusted exception text leaked");
    }

    private static void rejectInvalid(UpdateRelease release, File file) throws Exception {
        Files.deleteIfExists(file.toPath());
        serve(c -> { c.expectFresh(); c.reply(206, APK); c.range = "bytes 1-9/10"; });
        IOException invalid = expectFailure(release, file, "accepted invalid range at offset zero");
        check(calls == 1 && invalid instanceof UpdateRelease.InvalidDownload && file.length() == 0,
            "invalid range for a fresh request must be terminal");
        for (String host : new String[]{"github.com.invalid", "token.githubusercontent.com"}) {
            serve(c -> { c.expect(DIRECT); c.redirect("https://" + host + "/file.apk"); });
            IOException redirect = expectFailure(release, file, "accepted an untrusted redirect");
            check(calls == 1 && redirect instanceof UpdateRelease.InvalidDownload,
                "do not retry an untrusted redirect");
        }
        serve(c -> c.reply(200, "abcdefghix"));
        expectFailure(release, file, "accepted a same-size file with an incorrect digest");
        check(calls == 1 && file.length() == 0, "retried or retained a fresh corrupt file");
    }

    private static void storage(File file) throws Exception {
        String manifest = STORAGE + "/latest.json";
        String apk = STORAGE + "/InvestDesk-1.2.0.apk";
        serve(c -> { c.expect(manifest); c.reply(200, MANIFEST); });
        UpdateRelease primary = UpdateRelease.latest("1.1.1", 7, STORAGE);
        check(primary.fromStorage() && primary.versionCode == 8 && primary.url.equals(apk)
                && primary.digest.equals("sha256:" + SHA) && primary.size == 10, "storage metadata");
        check(UpdateRelease.latest("1.2.0", 8, STORAGE) == null && calls == 2, "up-to-date manifest");
        for (String base : new String[]{"", "http" + STORAGE.substring(5), STORAGE + "?token=SECRET", STORAGE + "#fragment",
                STORAGE.replace("https://","https://user:SECRET@"), STORAGE.replace("9443","65536"),
                STORAGE.replace("/storage","/other/../storage"), STORAGE + "/other"}) {
            serve(c -> { c.expect(API + "/latest"); c.reply(200, METADATA); });
            check(!UpdateRelease.latest("1.1.1",7,base).fromStorage() && calls == 1,"untrusted base contacted");
        }
        for (String content : new String[]{"", "{}", MANIFEST.replace(PACKAGE,"example.app"),
                MANIFEST.replace("1.2.0","1.1.0"), MANIFEST.replace("1.2.0","1.2.0/../a"),
                MANIFEST.replace(":8,",":7,"), MANIFEST.replace(":8,",":8.5,"),
                MANIFEST.replace(":10,",":0,"), MANIFEST.replace(":10,",":134217729,"),
                MANIFEST.replace(":10,",":\"10\","),MANIFEST.replace(SHA,"not-a-digest")}) {
            serve(c -> {
                if (calls == 1) { c.expect(manifest); c.reply(200,content); }
                else { c.expect(API + "/latest"); c.reply(200,METADATA); }
            });
            check(!UpdateRelease.latest("1.1.1",7,STORAGE).fromStorage() && calls == 2,"invalid metadata fallback");
        }
        serve(c -> {
            if (calls == 1) { c.expect(manifest); c.redirect(STORAGE + "/secret?token=SECRET"); }
            else { c.expect(API + "/latest"); c.reply(200,METADATA); }
        });
        check(!UpdateRelease.latest("1.1.1",7,STORAGE).fromStorage() && calls == 2,"reject storage redirect");
        serve(c -> {
            if (calls == 1) { c.expect(manifest); throw new SocketTimeoutException("SECRET"); }
            c.expect(API + "/latest"); c.reply(200,METADATA);
        });
        check(!UpdateRelease.latest("1.1.1",7,STORAGE).fromStorage() && calls == 2,"unreachable storage fallback");

        UpdateStatus.verifyTarget(primary, PACKAGE, 7, PACKAGE,"1.2.0",8);
        for (int i=0;i<4;i++) {
            try {
                UpdateStatus.verifyTarget(primary, PACKAGE, 7, i==0?"other.app":PACKAGE,
                    i==1?"1.3.0":"1.2.0", i==2?7:i==3?9:8);
                throw new AssertionError("wrong target metadata " + i);
            } catch (UpdateStatus.PackageError expected) { /* rejected */ }
        }
        Files.deleteIfExists(file.toPath());
        serve(c -> { c.expect(apk); c.reply(200,APK); });
        primary.download(file, NOOP);
        verifyFile(file);
        check(calls == 1, "storage-only download");
        Files.deleteIfExists(file.toPath());
        serve(c -> {
            if (calls == 1) { c.expect(apk); c.reply(200,APK.substring(0,4)); c.length=APK.length(); }
            else { c.expect(DIRECT); c.expectResume(); c.partial("bytes 4-9/10"); }
        });
        primary.download(file, NOOP);
        verifyFile(file);
        check(calls == 2, "resume across origins");
        Files.deleteIfExists(file.toPath());
        serve(c -> {
            if (calls == 1) { c.expect(apk); c.redirect("https://other.invalid/?token=SECRET"); }
            else { c.expect(DIRECT); c.reply(200,APK); }
        });
        primary.download(file, NOOP);
        verifyFile(file);
        check(calls == 2,"reject APK redirect without using its location");
        Files.deleteIfExists(file.toPath());
        serve(c -> {
            if (calls == 1) { c.expect(apk); c.reply(404,""); }
            else { c.expect(DIRECT); c.reply(200,"abcdefghix"); }
        });
        IOException mismatch = expectFailure(primary, file, "fallback accepted a different digest");
        check(calls == 2 && file.length() == 0 && mismatch instanceof UpdateRelease.InvalidDownload,
                "reject mismatched GitHub fallback");
        serve(c -> { c.expect(apk); c.reply(200,APK); });
        try {
            primary.download(file, (attempt,received) -> { if (received>0) throw new InterruptedIOException(); });
            throw new AssertionError("storage pause ignored");
        } catch (InterruptedIOException expected) { check(calls == 1, "no fallback after pause"); }
        UpdateStatus status = new UpdateStatus("1.1.1","1.2.0",10);
        IOException privateAddress = new IOException(STORAGE+"?token=SECRET");
        String details = status.reason(privateAddress)+status.details(privateAddress,36);
        check(!details.contains("storage.example") && !details.contains("SECRET"), "redact private host and token");
        System.out.println("Storage endpoint, metadata, fallback, integrity, pause and package checks passed.");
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
            metadataRetries();
            recover(release, file);
            cancelAndResume(release, file);
            corruptCache(release, file);
            clientErrors(release, file);
            rejectInvalid(release, file);
            storage(file);
            System.out.println("Update release checks passed.");
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
