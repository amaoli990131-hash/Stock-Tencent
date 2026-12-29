package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Only stable GitHub releases of this project, with an exact versioned asset name. */
final class UpdateRelease {
    private static final String REPO = "amaoli990131-hash/Stock-Tencent";
    static final String RELEASES = "https://github.com/" + REPO + "/releases";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases";
    private static final int MAX_APK = 128 * 1024 * 1024;
    final String version, url, digest;
    private final String apiAsset;
    final long size;

    interface Progress {
        void update(int attempt, long received) throws InterruptedIOException;
    }

    static final class InvalidDownload extends IOException {
        InvalidDownload(String message) { super(message); }
    }

    static final class HttpError extends IOException {
        final int code;
        final String host;
        HttpError(int code, String host) {
            super("HTTP " + code);
            this.code = code;
            this.host = host;
        }
    }

    private UpdateRelease(String version, String url, JSONObject asset) throws Exception {
        this.version = version;
        this.url = url;
        long id = asset.getLong("id");
        if (id <= 0) throw new IOException("Invalid asset ID");
        apiAsset = API + "/assets/" + id;
        size = asset.getLong("size");
        digest = asset.getString("digest");
        if (size <= 0 || size > MAX_APK || !digest.matches("sha256:[a-f0-9]{64}"))
            throw new IOException("Invalid asset metadata");
    }

    static boolean newer(String candidate, String current) {
        String pattern = "[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}";
        if (!candidate.matches(pattern) || !current.matches(pattern))
            throw new IllegalArgumentException("Expected x.y.z");
        String[] a = candidate.split("\\."), b = current.split("\\.");
        for (int i = 0; i < 3; i++) {
            int diff = Integer.parseInt(a[i]) - Integer.parseInt(b[i]);
            if (diff != 0) return diff > 0;
        }
        return false;
    }

    static UpdateRelease latest(String current) throws Exception {
        String data = read(API + "/latest");
        if (data == null) {
            // GitHub also returns 404 if a repository is no longer public.
            JSONArray recent = new JSONArray(read(API + "?per_page=1"));
            if (recent.length() == 0 || recent.getJSONObject(0).optBoolean("prerelease")) return null;
            throw new IOException("No latest release");
        }
        JSONObject release = new JSONObject(data);
        if (release.getBoolean("draft") || release.getBoolean("prerelease")) return null;
        String tag = release.getString("tag_name");
        String version = tag.startsWith("v") ? tag.substring(1) : tag;
        if (!newer(version, current)) return null;
        String name = "InvestDesk-" + version + ".apk";
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (name.equals(asset.getString("name")) && "uploaded".equals(asset.getString("state"))) {
                String url = RELEASES + "/download/" + tag + "/" + name;
                return new UpdateRelease(version, url, asset);
            }
        }
        throw new IOException("Missing APK");
    }

    private static HttpURLConnection open(String address, boolean binary, long offset) throws IOException {
        URL url = new URL(address);
        for (int i = 0; i < 5; i++) {
            String host = url.getHost();
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null ||
                (url.getPort() != -1 && url.getPort() != 443) ||
                !(host.equals("github.com") || host.equals("api.github.com") || host.endsWith(".githubusercontent.com")))
                throw new InvalidDownload("Unexpected download source");
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(binary ? 45000 : 15000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "InvestDesk-Android");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (binary) {
                c.setRequestProperty("Accept", "application/octet-stream");
                if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
            }
            try {
                int status = c.getResponseCode();
                if (status == 200 || (binary ? status == 206 : status == 404)) return c;
                String next = c.getHeaderField("Location");
                if (status < 300 || status >= 400 || next == null) throw new HttpError(status, host);
                url = new URL(url, next);
            } catch (IOException e) {
                c.disconnect();
                throw e;
            }
            c.disconnect();
        }
        throw new IOException("Too many redirects");
    }

    private static String read(String url) throws IOException {
        HttpURLConnection c = open(url, false, 0);
        try {
            if (c.getResponseCode() == 404) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try (InputStream in = c.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > 1024 * 1024) throw new IOException("Oversized metadata");
                    out.write(buf, 0, n);
                }
            }
            return out.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    static final class StorageError extends IOException {
        StorageError() { super("Cannot write APK cache"); }
    }

    // A partial file belongs to exactly one expected SHA-256. Never install it
    // or expose it via the provider before checking the entire file again.
    void download(File file, Progress progress) throws IOException {
        if (file.length() > size && !file.delete()) throw new StorageError();
        for (int attempt = 1; attempt <= 3; attempt++) {
            long offset = file.length();
            progress.update(attempt, offset);
            if (offset == size) break;
            try {
                fetch(attempt == 2 ? apiAsset : url, file, offset, attempt, progress);
                break;
            } catch (InvalidDownload | StorageError e) {
                throw e;
            } catch (IOException e) {
                if (attempt == 3 || Thread.currentThread().isInterrupted() ||
                    (e instanceof InterruptedIOException && !(e instanceof SocketTimeoutException))) throw e;
                if (e instanceof HttpError && ((HttpError)e).code == 416 && file.exists()
                        && !file.delete()) throw new StorageError();
                try { Thread.sleep(500L * attempt); }
                catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException();
                }
            }
        }
        if (file.length() != size) throw new IOException("Incomplete APK");
        if (!digest.equals(sha256(file))) {
            if (!file.delete()) throw new StorageError();
            throw new InvalidDownload("Wrong APK digest");
        }
    }

    private void fetch(String address, File file, long offset, int attempt, Progress progress) throws IOException {
        HttpURLConnection c = open(address, true, offset);
        try {
            boolean resume = c.getResponseCode() == 206;
            if (resume) {
                String expected = "bytes " + offset + "-" + (size - 1) + "/" + size;
                if (!expected.equals(c.getHeaderField("Content-Range")))
                    throw new InvalidDownload("Invalid Content-Range");
            } else {
                // A full response to a Range request must replace, never extend, the prefix.
                offset = 0;
            }
            String type = c.getContentType();
            long length = c.getContentLengthLong();
            if (length > size - offset || (type != null && (type.startsWith("text/") || type.contains("json"))))
                throw new IOException("Unexpected asset response");
            if (file.getParentFile().getUsableSpace() < size - file.length()) throw new StorageError();
            // A pause while connecting should not truncate an existing prefix.
            progress.update(attempt, offset);
            try (InputStream in = c.getInputStream(); FileOutputStream out = openFile(file, resume)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    if (offset + n > size) throw new InvalidDownload("Oversized APK");
                    try { out.write(buf, 0, n); }
                    catch (IOException failed) { throw new StorageError(); }
                    offset += n;
                    progress.update(attempt, offset);
                }
            }
            if (offset != size) throw new IOException("Incomplete APK");
        } finally { c.disconnect(); }
    }

    private static FileOutputStream openFile(File file, boolean append) throws StorageError {
        try { return new FileOutputStream(file, append); }
        catch (IOException failed) { throw new StorageError(); }
    }

    private static String sha256(File file) throws IOException {
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        byte[] buf = new byte[65536];
        try (InputStream input = new FileInputStream(file)) {
            int n;
            while ((n = input.read(buf)) != -1) hash.update(buf, 0, n);
        }
        StringBuilder hex = new StringBuilder("sha256:");
        for (byte b : hash.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }
}
