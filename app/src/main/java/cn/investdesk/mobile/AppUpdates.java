package cn.investdesk.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import javax.net.ssl.SSLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AppUpdates {
    private final Activity activity;
    private final PackageManager packages;
    private final PackageInfo installed;
    private final SharedPreferences prefs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private boolean foreground, closed, busy, silent;
    private volatile boolean pausedDownload;
    private Runnable pending;

    AppUpdates(Activity activity) {
        this.activity = activity;
        packages = activity.getPackageManager();
        prefs = activity.getSharedPreferences("app_updates", Activity.MODE_PRIVATE);
        try {
            installed = packages.getPackageInfo(activity.getPackageName(), signatureFlags());
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    void resume() {
        foreground = true;
        if (pending != null) {
            Runnable result = pending;
            pending = null;
            result.run();
        } else if (prefs.getBoolean("daily", false) && (dialog == null || !dialog.isShowing())) {
            long elapsed = System.currentTimeMillis() - prefs.getLong("last", 0);
            if (elapsed < 0 || elapsed >= 86400000L) check(true);
        }
    }

    void pause() { foreground = false; }
    void close() {
        closed = true;
        pausedDownload = true;
        worker.shutdownNow();
        if (dialog != null) dialog.dismiss();
    }

    void check(boolean automatic) {
        if (busy) {
            if (!automatic && pausedDownload) {
                Toast.makeText(activity, "正在暂停下载，请稍后再试。", Toast.LENGTH_SHORT).show();
            } else if (!automatic && silent) {
                silent = false;
                progress("正在检查更新…");
            }
            return;
        }
        busy = true;
        pausedDownload = false;
        silent = automatic;
        prefs.edit().putLong("last", System.currentTimeMillis()).apply();
        if (!automatic) progress("正在检查更新…");
        worker.execute(() -> {
            try {
                UpdateRelease release = UpdateRelease.latest(installed.versionName);
                finish(() -> {
                    if (release != null || !silent) showResult(release, null);
                });
            } catch (Exception e) {
                finish(() -> { if (!silent) showResult(null, e); });
            }
        });
    }

    private void progress(String message) {
        dialog = new AlertDialog.Builder(activity).setMessage(message).setCancelable(false).show();
    }

    private void finish(Runnable result) {
        activity.runOnUiThread(() -> {
            if (closed || activity.isFinishing() || activity.isDestroyed()) return;
            busy = false;
            if (dialog != null) dialog.dismiss();
            if (foreground) result.run();
            else pending = result;
        });
    }

    private void showResult(UpdateRelease release, Exception failure) {
        CheckBox daily = new CheckBox(activity);
        daily.setText("打开应用时自动检查更新（每 24 小时一次）");
        daily.setChecked(prefs.getBoolean("daily", false));
        daily.setOnCheckedChangeListener((button, enabled) ->
            prefs.edit().putBoolean("daily", enabled).apply());
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        FrameLayout options = new FrameLayout(activity);
        options.setPadding(pad, pad / 2, pad, 0);
        options.addView(daily);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setView(options);
        String current = "当前版本 " + installed.versionName;
        if (failure != null) {
            builder.setTitle("暂时无法检查更新")
                .setMessage(current + "\n" + networkMessage(failure))
                .setNeutralButton("发布页", (d,w) -> openBrowser(UpdateRelease.RELEASES))
                .setNegativeButton("关闭", null).setPositiveButton("重试", (d, w) -> check(false));
        } else if (release == null) {
            builder.setTitle("暂无新版本").setMessage(current + " · 已检查 GitHub 正式版")
                .setPositiveButton("完成", null);
        } else {
            long saved = partial(release).length();
            builder.setTitle("发现新版本 " + release.version)
                .setMessage(current + " · 安装包 " + mb(release.size) + " MB\n"
                    + (saved > 0 ? "已缓存 " + mb(saved) + " MB。\n" : "")
                    + "应用内下载会核对文件和签名，再由系统确认安装。请勿卸载旧版。")
                .setNeutralButton("浏览器下载", (d,w) -> openBrowser(release.url))
                .setNegativeButton("稍后", null)
                .setPositiveButton(saved > 0 ? "继续更新" : "下载更新", (d, w) -> download(release));
        }
        dialog = builder.show();
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / 1048576.0);
    }

    private File partial(UpdateRelease release) {
        return new File(activity.getCacheDir(), "update-" + release.digest.substring(7) + ".part");
    }

    private void openBrowser(String address) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address))
                .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (RuntimeException unavailable) {
            dialog = new AlertDialog.Builder(activity).setTitle("无法打开浏览器")
                .setMessage("请在电脑上从 GitHub 发布页下载 APK，传到手机覆盖安装。\n" + UpdateRelease.RELEASES)
                .setPositiveButton("关闭", null).show();
        }
    }

    private static String networkMessage(Exception error) {
        if (error instanceof SocketTimeoutException) return "连接 GitHub 超时，请换个网络再试。";
        if (error instanceof UnknownHostException) return "无法解析 GitHub 下载地址，请检查网络。";
        if (error instanceof SSLException) return "无法建立安全连接，请检查系统时间和网络。";
        if (error instanceof UpdateRelease.HttpError) {
            UpdateRelease.HttpError http = (UpdateRelease.HttpError) error;
            return http.host + " 返回 HTTP " + http.code + "，请稍后重试。";
        }
        return "无法从 GitHub 获取完整数据，请更换网络或稍后重试。";
    }

    private void download(UpdateRelease release) {
        busy = true;
        silent = false;
        pausedDownload = false;
        File temp = partial(release);
        dialog = new AlertDialog.Builder(activity).setTitle("更新至 " + release.version)
            .setMessage("正在连接 GitHub…").setCancelable(false)
            .setNegativeButton("暂停", (d,w) -> pausedDownload = true).show();
        worker.execute(() -> {
            try {
                File[] old = activity.getCacheDir().listFiles((dir, name) -> name.matches("update-[0-9a-f]{64}\\.part"));
                if (old != null) for (File f : old) if (!f.equals(temp)) f.delete();
                release.download(temp, new UpdateRelease.Progress() {
                    private int last = -1;
                    @Override public void update(int attempt, long received) throws InterruptedIOException {
                        if (pausedDownload) throw new InterruptedIOException();
                        int percent = (int)(received * 100 / release.size);
                        int step = attempt * 101 + percent;
                        if (last == step) return;
                        last = step;
                        String stage = attempt == 2 ? "正在使用 GitHub 备用地址" : attempt == 3 ? "正在重试" : "正在下载";
                        String message = received == release.size ? "正在校验安装包和签名…"
                            : stage + " · " + percent + "%\n" + mb(received) + " / " + mb(release.size) + " MB";
                        activity.runOnUiThread(() -> {
                            if (!closed && !pausedDownload && dialog != null) dialog.setMessage(message);
                        });
                    }
                });
                if (!pausedDownload) verify(temp, release.version);
                finish(() -> {
                    if (pausedDownload) reportPause();
                    else if (!temp.renameTo(UpdateProvider.apk(activity)))
                        downloadError(release, temp, new UpdateRelease.StorageError());
                    else install();
                });
            } catch (Exception e) {
                if (e instanceof PackageError || e instanceof UpdateRelease.InvalidDownload) temp.delete();
                finish(() -> {
                    if (pausedDownload) reportPause();
                    else downloadError(release, temp, e);
                });
            }
        });
    }

    private void reportPause() {
        Toast.makeText(activity, "已暂停。点“检查更新”可继续下载。", Toast.LENGTH_SHORT).show();
    }

    private void downloadError(UpdateRelease release, File temp, Exception e) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setNegativeButton("关闭", null);
        if (e instanceof PackageError || e instanceof UpdateRelease.InvalidDownload) {
            builder.setTitle("已停止更新")
                .setMessage((e instanceof PackageError ? e.getMessage() : "下载来源或文件完整性校验未通过。")
                    + "\n当前版本和记录已保留，请勿卸载。")
                .setPositiveButton("重新检查", (d,w) -> check(false));
        } else if (e instanceof UpdateRelease.StorageError) {
            builder.setTitle("无法保存安装包").setMessage("请检查手机剩余空间，保留原应用和数据后重试。")
                .setPositiveButton("重试", (d,w) -> download(release));
        } else {
            long saved = temp.length();
            builder.setTitle("下载中断").setMessage(networkMessage(e) + (saved > 0
                ? "\n已保留 " + mb(saved) + " / " + mb(release.size) + " MB，可继续下载。" : ""))
                .setNeutralButton("浏览器下载", (d,w) -> openBrowser(release.url))
                .setPositiveButton(saved > 0 ? "继续下载" : "重试", (d,w) -> download(release));
        }
        dialog = builder.show();
    }

    private static final class PackageError extends IOException {
        PackageError(String message) { super(message); }
    }

    @SuppressWarnings("deprecation")
    private static int signatureFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT < 28) return info.signatures;
        return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    @SuppressWarnings("deprecation")
    private void verify(File file, String version) throws IOException {
        PackageInfo apk = packages.getPackageArchiveInfo(file.getPath(), signatureFlags());
        if (apk == null) throw new PackageError("系统无法解析安装包。");
        if (!installed.packageName.equals(apk.packageName) || !version.equals(apk.versionName)
            || (Build.VERSION.SDK_INT >= 28 ? apk.getLongVersionCode() <= installed.getLongVersionCode()
                                          : apk.versionCode <= installed.versionCode))
            throw new PackageError("应用包名或版本号不匹配。");
        Signature[] local = signers(installed), remote = signers(apk);
        if (local == null || local.length == 0 || !Arrays.equals(local, remote))
            throw new PackageError("无法确认安装包与当前应用的签名一致。");
    }

    private void install() {
        // Android handles source approval and the final user confirmation.
        Intent intent = new Intent(Intent.ACTION_VIEW)
            .setDataAndType(UpdateProvider.uri(activity), UpdateProvider.MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(intent);
        } catch (RuntimeException e) {
            dialog = new AlertDialog.Builder(activity).setTitle("无法打开系统安装器")
                .setMessage("请检查设备是否允许投研台安装应用。").setPositiveButton("关闭", null).show();
        }
    }
}
