package cn.investdesk.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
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
        worker.shutdownNow();
        if (dialog != null) dialog.dismiss();
    }

    void check(boolean automatic) {
        if (busy) {
            if (!automatic && silent) {
                silent = false;
                progress("正在检查更新…");
            }
            return;
        }
        busy = true;
        silent = automatic;
        prefs.edit().putLong("last", System.currentTimeMillis()).apply();
        if (!automatic) progress("正在检查更新…");
        worker.execute(() -> {
            try {
                UpdateRelease release = UpdateRelease.latest(installed.versionName);
                finish(() -> {
                    if (release != null || !silent) showResult(release, false);
                });
            } catch (Exception e) {
                finish(() -> { if (!silent) showResult(null, true); });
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

    private void showResult(UpdateRelease release, boolean failed) {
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
        if (failed) {
            builder.setTitle("暂时无法检查更新")
                .setMessage(current + "\n请检查网络，或稍后再试。更新来自 GitHub。")
                .setNegativeButton("关闭", null).setPositiveButton("重试", (d, w) -> check(false));
        } else if (release == null) {
            builder.setTitle("暂无新版本").setMessage(current + " · 已检查 GitHub 正式版")
                .setPositiveButton("完成", null);
        } else {
            builder.setTitle("发现新版本 " + release.version)
                .setMessage(current + "\n将从 GitHub 下载并校验安装包，确认安装后会保留本机数据。")
                .setNegativeButton("稍后", null).setPositiveButton("下载更新", (d, w) -> download(release));
        }
        dialog = builder.show();
    }

    private void download(UpdateRelease release) {
        busy = true;
        silent = false;
        progress("正在下载并校验 " + release.version + "…");
        worker.execute(() -> {
            try {
                File temp = File.createTempFile("download-", ".apk", activity.getCacheDir());
                try {
                    release.download(temp);
                    verify(temp, release.version);
                    if (!temp.renameTo(UpdateProvider.apk(activity))) throw new IOException("Cache unavailable");
                } finally { temp.delete(); }
                finish(this::install);
            } catch (Exception e) {
                finish(() -> dialog = new AlertDialog.Builder(activity)
                    .setTitle("无法更新").setMessage("下载或安装包校验失败，已保留当前版本。")
                    .setNegativeButton("关闭", null).setPositiveButton("重新检查", (d, w) -> check(false)).show());
            }
        });
    }

    @SuppressWarnings("deprecation")
    private static int signatureFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.signingInfo.getApkContentsSigners() : info.signatures;
    }

    @SuppressWarnings("deprecation")
    private void verify(File file, String version) throws IOException {
        PackageInfo apk = packages.getPackageArchiveInfo(file.getPath(), signatureFlags());
        if (apk == null || !installed.packageName.equals(apk.packageName) || !version.equals(apk.versionName)
            || (Build.VERSION.SDK_INT >= 28 ? apk.getLongVersionCode() <= installed.getLongVersionCode()
                                          : apk.versionCode <= installed.versionCode)
            || signers(installed) == null || signers(installed).length == 0
            || !Arrays.equals(signers(installed), signers(apk))) throw new IOException("Incompatible update");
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
