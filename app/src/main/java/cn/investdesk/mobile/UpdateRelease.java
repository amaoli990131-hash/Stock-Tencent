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
import java.net.ConnectException;
import java.net.MalformedURLException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import javax.net.ssl.SSLException;

/** Only this project's fixed public storage bucket and stable GitHub releases. */
final class UpdateRelease {
    private static final String REPO = "amaoli990131-hash/Stock-Tencent";
    static final String RELEASES = "https://github.com/" + REPO + "/releases";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases";
    private static final int MAX_APK = 128 * 1024 * 1024;
    private static final String BUCKET = "/storage/v1/object/public/investdesk-updates";
    private static final String PACKAGE = "cn.investdesk.mobile";
    final String version, url, digest;
    private final String alternate;
    final long size, versionCode;
    boolean fromStorage() { return versionCode > 0; }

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

    private static boolean trusted(String host) {
        return "github.com".equals(host) || "api.github.com".equals(host)
            || "release-assets.githubusercontent.com".equals(host)
            || "objects.githubusercontent.com".equals(host)
            || "github-releases.githubusercontent.com".equals(host);
    }

    // Retain the original exception class for pause handling and diagnostics.
    // Never extract hostnames or text from raw exceptions (signed URLs, paths).
    private static final class Endpoint extends Exception {
        final String name;
        Endpoint(String host) { name = host; }
    }

    private static IOException at(IOException e, String host) {
        if (trusted(host) && !(e instanceof HttpError || e instanceof StorageError))
            e.addSuppressed(new Endpoint(host));
        return e;
    }

    static String host(Throwable e) {
        if (e == null) return null;
        if (e instanceof HttpError) {
            String host = ((HttpError)e).host;
            return trusted(host) ? host : null;
        }
        for (Throwable note : e.getSuppressed())
            if (note instanceof Endpoint) return ((Endpoint)note).name;
        return null;
    }

    static String reason(Throwable e) {
        if (e instanceof StorageError) return "无法读写安装包缓存";
        if (e instanceof HttpError) {
            int status = ((HttpError)e).code;
            String source = ((HttpError)e).host == null ? "更新服务" : "GitHub";
            return status >= 100 && status < 600 ? source + " 返回 HTTP " + status : source + "响应无效";
        }
        if (e instanceof InvalidDownload) {
            if ("Wrong APK digest".equals(e.getMessage())) return "安装包 SHA-256 校验失败";
            if ("Invalid Content-Range".equals(e.getMessage())) return "服务器返回的下载区间不匹配";
            if ("Oversized APK".equals(e.getMessage())) return "安装包超出发布大小";
            if ("Unexpected download source".equals(e.getMessage())) return "下载地址未通过安全检查";
            if ("Unexpected asset response".equals(e.getMessage())) return "下载地址返回了网页或文本，未收到 APK 文件";
            if ("Too many redirects".equals(e.getMessage())) return "GitHub 下载链接重定向次数过多";
            if ("Missing APK".equals(e.getMessage())) return "正式版缺少对应的 APK 附件";
            if ("No latest release".equals(e.getMessage())) return "未找到最新正式版";
            if ("Oversized metadata".equals(e.getMessage())) return "版本信息超过大小限制";
            if ("Invalid asset ID".equals(e.getMessage())) return "GitHub 附件编号无效";
            if ("Invalid asset metadata".equals(e.getMessage())) return "安装包大小或 SHA-256 信息无效";
            return "更新数据不符合预期";
        }
        if (e instanceof SocketTimeoutException) return "连接超时";
        if (e instanceof UnknownHostException) return "无法解析更新地址";
        if (e instanceof SSLException) return "无法建立安全连接";
        if (e instanceof ConnectException) return "无法连接更新服务";
        if (e instanceof SocketException) return "网络连接中断";
        if (e instanceof org.json.JSONException) return "版本信息格式无效";
        if (e instanceof IOException && host(e) != null) return "未收到完整数据";
        return null;
    }

    private UpdateRelease(String version, String url, JSONObject asset) throws Exception {
        this.version = version;
        versionCode = 0; // GitHub release metadata has no Android build number.
        this.url = url;
        long id = asset.getLong("id");
        if (id <= 0) throw new InvalidDownload("Invalid asset ID");
        alternate = API + "/assets/" + id;
        size = asset.getLong("size");
        digest = asset.getString("digest");
        if (size <= 0 || size > MAX_APK || !digest.matches("sha256:[a-f0-9]{64}"))
            throw new InvalidDownload("Invalid asset metadata");
    }

    private static long integer(JSONObject info, String key, long limit) throws InvalidDownload {
        Object value = info.opt(key);
        if (!(value instanceof Integer || value instanceof Long))
            throw new InvalidDownload("Invalid asset metadata");
        long n = ((Number)value).longValue();
        if (n < 1 || n > limit) throw new InvalidDownload("Invalid asset metadata");
        return n;
    }

    private UpdateRelease(String base, JSONObject info) throws Exception {
        version = info.getString("version");
        versionCode = integer(info, "versionCode", Integer.MAX_VALUE);
        size = integer(info, "size", MAX_APK);
        if (!PACKAGE.equals(info.opt("packageName")) || !(info.opt("version") instanceof String)
                || !version.matches("[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}")
                || !(info.opt("sha256") instanceof String) || !info.getString("sha256").matches("[a-f0-9]{64}"))
            throw new InvalidDownload("Invalid asset metadata");
        digest = "sha256:" + info.getString("sha256");
        // Never consume a download URL from the manifest. Both endpoints
        // must supply identical bytes, even when resuming across origins.
        String name = "InvestDesk-" + version + ".apk";
        url = base + "/" + name;
        alternate = RELEASES + "/download/v" + version + "/" + name;
    }

    static UpdateRelease latest(String current, long installedCode, String base) throws Exception {
        if (base != null && !base.isEmpty()) {
            try {
                URI u = URI.create(base);
                int port = u.getPort();
                if (u.getHost() == null || port == 0 || port > 65535 ||
                        !base.equals("https://" + u.getHost() + (port < 0 ? "" : ":" + port) + BUCKET))
                    throw new InvalidDownload("Unexpected download source");
                String body = readOnce(base + "/latest.json", true);
                if (body != null) {
                    UpdateRelease release = new UpdateRelease(base, new JSONObject(body));
                    if (release.versionCode > installedCode && newer(release.version, current)) return release;
                    if (release.versionCode == installedCode && release.version.equals(current)) return null;
                }
            } catch (IOException | IllegalArgumentException | org.json.JSONException unavailable) {
                checkInterrupted(); // Never convert cancellation into a second request.
            }
        }
        return latest(current);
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
            String list = read(API + "?per_page=1");
            if (list == null) throw new HttpError(404, "api.github.com");
            JSONArray recent = new JSONArray(list);
            if (recent.length() == 0 || recent.getJSONObject(0).optBoolean("prerelease")) return null;
            throw new InvalidDownload("No latest release");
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
        throw new InvalidDownload("Missing APK");
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private static void backoff(int attempt) throws InterruptedIOException {
        try { Thread.sleep(400L * attempt); }
        catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    private static boolean transientFailure(IOException e) {
        if (Thread.currentThread().isInterrupted() || e instanceof InvalidDownload || e instanceof StorageError)
            return false;
        if (e instanceof HttpError) return ((HttpError)e).code >= 500;
        return !(e instanceof InterruptedIOException) || e instanceof SocketTimeoutException;
    }

    private static HttpURLConnection open(String address, boolean binary, long offset, boolean storage) throws IOException {
        URL url = new URL(address);
        for (int i = 0; i < 5; i++) {
            checkInterrupted();
            String host = storage ? null : url.getHost();
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null ||
                (!storage && ((url.getPort() != -1 && url.getPort() != 443) || !trusted(host))))
                throw new InvalidDownload("Unexpected download source");
            HttpURLConnection c;
            try { c = (HttpURLConnection) url.openConnection(); }
            catch (IOException e) { throw at(e, host); }
            c.setConnectTimeout(storage ? 5000 : binary ? 15000 : 10000);
            c.setReadTimeout(binary ? 45000 : storage ? 7000 : 15000);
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
                // Public storage addresses are composed from a build-time base and a
                // fixed filename. Do not follow redirects, even to another HTTPS host.
                if (storage) throw new HttpError(status, null);
                String next = c.getHeaderField("Location");
                if ((status != 301 && status != 302 && status != 303 && status != 307 && status != 308)
                        || next == null) throw new HttpError(status, host);
                try { url = new URL(url, next); }
                catch (MalformedURLException malformed) { throw new InvalidDownload("Unexpected download source"); }
            } catch (IOException e) {
                c.disconnect();
                throw at(e, host);
            }
            c.disconnect();
        }
        throw new InvalidDownload("Too many redirects");
    }

    private static String read(String url) throws IOException {
        try { return readOnce(url, false); }
        catch (IOException e) {
            if (!transientFailure(e)) throw e;
            backoff(1);
            return readOnce(url, false);
        }
    }

    private static String readOnce(String url, boolean storage) throws IOException {
        HttpURLConnection c = open(url, false, 0, storage);
        try {
            if (c.getResponseCode() == 404) return null;
            final int maxBytes = storage ? 16 * 1024 : 1024 * 1024;
            long size = c.getContentLengthLong();
            if (size > maxBytes) throw new InvalidDownload("Oversized metadata");
            long start = System.nanoTime();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            try (InputStream in = c.getInputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    checkInterrupted();
                    if (System.nanoTime() - start > 15000000000L) throw new SocketTimeoutException();
                    if (out.size() + n > maxBytes) throw new InvalidDownload("Oversized metadata");
                    out.write(buf, 0, n);
                }
            }
            if (size >= 0 && out.size() != size) throw new IOException("Incomplete metadata");
            return out.toString("UTF-8");
        } catch (IOException e) {
            throw at(e, storage ? null : c.getURL().getHost());
        } finally { c.disconnect(); }
    }

    static final class StorageError extends IOException {
        StorageError() { super("Cannot write APK cache"); }
    }

    /** The local prefix cannot be used safely. Only one fresh transfer may follow. */
    private static final class BadPrefix extends IOException {}

    private static void discard(File file) throws StorageError {
        if (file.exists() && !file.delete()) throw new StorageError();
    }

    // A partial file belongs to exactly one expected SHA-256. Never install it
    // or expose it via the provider before checking the entire file again.
    void download(File file, Progress progress) throws IOException {
        if (file.length() > size) discard(file);
        for (int attempt = 1; attempt <= 3; attempt++) {
            checkInterrupted();
            long offset = file.length();
            progress.update(attempt, offset);
            try {
                if (offset == size) verify(file, true);
                else fetch(attempt == 2 ? alternate : url, file, offset, attempt, progress);
                return;
            } catch (IOException e) {
                checkInterrupted();
                int code = e instanceof HttpError ? ((HttpError)e).code : 0;
                if (e instanceof BadPrefix || (code == 416 && offset > 0)) {
                    discard(file);
                    progress.update(4, 0);
                    fetch(fromStorage() ? url : alternate, file, 0, 4, progress);
                    return;
                }
                // A direct link may fail while the independent asset endpoint works.
                // Do not repeat a rejected client request or hammer a rate limit.
                boolean alternative = attempt == 1 && (fromStorage()
                    ? !(e instanceof StorageError || (e instanceof InterruptedIOException && !(e instanceof SocketTimeoutException)))
                    : code >= 400 && code < 500 && code != 429 && code != 416);
                if (attempt == 3 || !(alternative || transientFailure(e))) throw e;
                backoff(attempt);
            }
        }
    }

    private void verify(File file, boolean usedPrefix) throws IOException {
        if (file.length() != size) throw new IOException("Incomplete APK");
        if (!digest.equals(sha256(file))) {
            if (usedPrefix) throw new BadPrefix();
            discard(file);
            throw new InvalidDownload("Wrong APK digest");
        }
    }

    private void fetch(String address, File file, long offset, int attempt, Progress progress) throws IOException {
        boolean storage = fromStorage() && url.equals(address);
        HttpURLConnection c = open(address, true, offset, storage);
        try {
            boolean partial = c.getResponseCode() == 206;
            boolean resume = partial && offset > 0;
            if (partial) {
                String expected = "bytes " + offset + "-" + (size - 1) + "/" + size;
                if (!expected.equals(c.getHeaderField("Content-Range"))) {
                    if (resume) throw new BadPrefix();
                    throw new InvalidDownload("Invalid Content-Range");
                }
            } else {
                // A full response to a Range request must replace, never extend, the prefix.
                offset = 0;
            }
            String type = c.getContentType();
            long length = c.getContentLengthLong();
            if (partial && length >= 0 && length != size - offset) {
                if (resume) throw new BadPrefix();
                throw new InvalidDownload("Invalid Content-Range");
            }
            if (length > size - offset) throw new InvalidDownload("Oversized APK");
            if (type != null) {
                type = type.toLowerCase(Locale.ROOT);
                if (type.startsWith("text/") || type.contains("json")) throw new InvalidDownload("Unexpected asset response");
            }
            if (file.getAbsoluteFile().getParentFile().getUsableSpace() < size - file.length()) throw new StorageError();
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
            verify(file, resume);
        } catch (IOException e) {
            throw at(e, storage ? null : c.getURL().getHost());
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
            while ((n = input.read(buf)) != -1) {
                checkInterrupted();
                hash.update(buf, 0, n);
            }
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException failure) {
            throw new StorageError();
        }
        StringBuilder hex = new StringBuilder("sha256:");
        for (byte b : hash.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }
}
