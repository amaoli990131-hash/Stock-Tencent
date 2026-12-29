package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/** Only stable GitHub releases of this project, with an exact versioned asset name. */
final class UpdateRelease {
    private static final String REPO = "amaoli990131-hash/Stock-Tencent";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases";
    private static final int MAX_APK = 128 * 1024 * 1024;
    final String version, url, digest;
    final long size;

    private UpdateRelease(String version, String url, JSONObject asset) throws Exception {
        this.version = version;
        this.url = url;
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
                String url = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + name;
                return new UpdateRelease(version, url, asset);
            }
        }
        throw new IOException("Missing APK");
    }

    private static HttpURLConnection open(String address) throws IOException {
        URL url = new URL(address);
        for (int i = 0; i < 5; i++) {
            String host = url.getHost();
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null ||
                !(host.equals("github.com") || host.equals("api.github.com") || host.endsWith(".githubusercontent.com")))
                throw new IOException("Unexpected download source");
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "InvestDesk-Android");
            c.setRequestProperty("Accept-Encoding", "identity");
            try {
                int status = c.getResponseCode();
                if (status == 200 || status == 404) return c;
                String next = c.getHeaderField("Location");
                if (status < 300 || status >= 400 || next == null) throw new IOException("HTTP " + status);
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
        HttpURLConnection c = open(url);
        try {
            if (c.getResponseCode() == 404) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(c, out, 1024 * 1024, null);
            return out.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    void download(File file) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        HttpURLConnection c = open(url);
        try (OutputStream out = new FileOutputStream(file)) {
            if (copy(c, out, size, hash) != size) throw new IOException("Incomplete APK");
        } finally { c.disconnect(); }
        StringBuilder hex = new StringBuilder("sha256:");
        for (byte b : hash.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        if (!digest.contentEquals(hex)) throw new IOException("Wrong APK digest");
    }

    private static long copy(HttpURLConnection c, OutputStream out, long limit, MessageDigest hash) throws IOException {
        long count = 0;
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) != -1) {
                count += n;
                if (count > limit || Thread.currentThread().isInterrupted()) throw new IOException("Stopped");
                if (hash != null) hash.update(buf, 0, n);
                out.write(buf, 0, n);
            }
        }
        return count;
    }
}
