package cn.investdesk.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import static cn.investdesk.mobile.UpdateStatus.PackageError;
import static cn.investdesk.mobile.UpdateStatus.mb;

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
                UpdateRelease release = UpdateRelease.latest(installed.versionName, code(installed),
                        activity.getString(R.string.update_storage_base));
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
        if (failure != null) {
            UpdateStatus status = new UpdateStatus(installed.versionName, null, 0);
            dialog = failureDialog("无法检查更新", status, failure, "请稍后重试，也可打开 GitHub 发布页。")
                .setNeutralButton("发布页", (d,w) -> openBrowser(UpdateRelease.RELEASES))
                .setPositiveButton("重试", (d,w) -> check(false)).show();
            return;
        }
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
        if (release == null) {
            builder.setTitle("暂无新版本").setMessage(current + " · 已检查更新")
                .setPositiveButton("完成", null);
        } else {
            long saved = partial(release).length();
            builder.setTitle("发现新版本 " + release.version)
                .setMessage(current + " · " + (release.fromStorage() ? "自建更新源" : "GitHub")
                    + " · " + mb(release.size) + " MB\n"
                    + (saved > 0 ? "已缓存 " + mb(saved) + " MB。\n" : "")
                    + "应用内下载会核对文件和签名，再由系统确认安装。请勿卸载旧版。")
                .setNeutralButton("浏览器下载", (d,w) -> openBrowser(release.url))
                .setNegativeButton("稍后", null)
                .setPositiveButton(saved > 0 ? "继续更新" : "下载更新", (d, w) -> download(release));
        }
        dialog = builder.show();
    }

    private File partial(UpdateRelease release) {
        // Some package parsers require an APK suffix. Only UpdateProvider.apk() is shared.
        return new File(activity.getCacheDir(), "update-" + release.digest.substring(7) + ".part.apk");
    }

    private void openBrowser(String address) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address))
                .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (RuntimeException unavailable) {
            UpdateStatus status = new UpdateStatus(installed.versionName, null, 0);
            status.stage = "打开浏览器";
            dialog = failureDialog("无法打开浏览器", status, unavailable,
                "可在电脑上从 GitHub 发布页下载 APK，传到手机覆盖安装。\n" + UpdateRelease.RELEASES).show();
        }
    }

    private AlertDialog.Builder failureDialog(String title, UpdateStatus status, Exception error, String hint) {
        View view = activity.getLayoutInflater().inflate(R.layout.update_failure, null);
        TextView explanation = view.findViewById(R.id.update_explanation);
        TextView details = view.findViewById(R.id.update_details);
        String reason = status.reason(error);
        String report = status.details(error, Build.VERSION.SDK_INT);
        explanation.setText(reason + "\n" + hint);
        details.setText(report);
        view.findViewById(R.id.copy_update_error).setOnClickListener(button -> {
            try {
                ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
                clipboard.setPrimaryClip(ClipData.newPlainText("投研台更新", reason + "\n" + report));
                if (Build.VERSION.SDK_INT < 33)
                    Toast.makeText(activity, "错误详情已复制", Toast.LENGTH_SHORT).show();
            } catch (RuntimeException blocked) {
                Toast.makeText(activity, "无法复制，可截屏保留详情。", Toast.LENGTH_SHORT).show();
            }
        });
        return new AlertDialog.Builder(activity).setTitle(title).setView(view).setNegativeButton("关闭", null);
    }

    private void download(UpdateRelease release) {
        busy = true;
        silent = false;
        pausedDownload = false;
        File temp = partial(release);
        UpdateStatus status = new UpdateStatus(installed.versionName, release.version, release.size);
        View view = activity.getLayoutInflater().inflate(R.layout.update_progress, null);
        ProgressBar bar = view.findViewById(R.id.update_bar);
        TextView percentLabel = view.findViewById(R.id.update_percent);
        TextView stageLabel = view.findViewById(R.id.update_stage);
        TextView bytesLabel = view.findViewById(R.id.update_bytes);
        status.received = Math.min(temp.length(), release.size);
        bar.setProgress(status.percent());
        percentLabel.setText(status.percent() + "%");
        String connectingSource = release.fromStorage() ? "正在连接自建更新源" : "正在连接 GitHub";
        stageLabel.setText(connectingSource);
        bytesLabel.setText(status.volume());
        AlertDialog progressDialog = new AlertDialog.Builder(activity).setTitle("更新至 " + release.version)
            .setView(view).setCancelable(false)
            .setNegativeButton("暂停", (d,w) -> pausedDownload = true).show();
        dialog = progressDialog;
        worker.execute(() -> {
            try {
                File[] old = activity.getCacheDir().listFiles((dir, name) -> name.matches("update-[0-9a-f]{64}\\.part(?:\\.apk)?"));
                if (old != null) for (File f : old) if (!f.equals(temp)) f.delete();
                release.download(temp, new UpdateRelease.Progress() {
                    private int last = -1;
                    @Override public void update(int attempt, long received) throws InterruptedIOException {
                        if (pausedDownload) throw new InterruptedIOException();
                        boolean connecting = status.attempt != attempt && received < release.size;
                        status.transfer(attempt, received);
                        if (connecting) status.stage = "连接下载地址";
                        int percent = status.percent();
                        int step = (attempt * 101 + percent) * 2 + (connecting ? 1 : 0);
                        if (last == step) return;
                        last = step;
                        String message = received == release.size ? "正在校验文件完整性"
                            : attempt == 4 ? "重新完整下载" : attempt == 3 ? "正在重试下载"
                            : attempt == 2 ? "使用 GitHub 备用地址"
                            : connecting ? connectingSource : "正在下载";
                        String volume = status.volume();
                        activity.runOnUiThread(() -> {
                            if (closed || pausedDownload || dialog != progressDialog) return;
                            bar.setProgress(percent);
                            percentLabel.setText(percent + "%");
                            stageLabel.setText(message);
                            bytesLabel.setText(volume);
                        });
                    }
                });
                if (!pausedDownload) {
                    status.stage = "校验应用信息";
                    activity.runOnUiThread(() -> {
                        if (closed || pausedDownload || dialog != progressDialog) return;
                        stageLabel.setText("正在校验版本和签名");
                        progressDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                    });
                    verify(temp, release);
                }
                finish(() -> {
                    if (pausedDownload) reportPause();
                    else if (!temp.renameTo(UpdateProvider.apk(activity))) {
                        status.stage = "保存安装包";
                        downloadError(release, temp, status, new UpdateRelease.StorageError());
                    } else install(status);
                });
            } catch (Exception e) {
                if ("校验应用信息".equals(status.stage) || e instanceof UpdateRelease.InvalidDownload) temp.delete();
                finish(() -> {
                    if (pausedDownload) reportPause();
                    else downloadError(release, temp, status, e);
                });
            }
        });
    }

    private void reportPause() {
        Toast.makeText(activity, "已暂停。点“检查更新”可继续下载。", Toast.LENGTH_SHORT).show();
    }

    private void downloadError(UpdateRelease release, File temp, UpdateStatus status, Exception e) {
        AlertDialog.Builder builder;
        if ("校验应用信息".equals(status.stage) || e instanceof UpdateRelease.InvalidDownload) {
            builder = failureDialog("已停止更新", status, e, "当前版本和记录已保留。请勿卸载旧版。")
                .setPositiveButton("重新检查", (d,w) -> check(false));
        } else if (e instanceof UpdateRelease.StorageError) {
            builder = failureDialog("无法保存安装包", status, e, "请检查手机剩余空间后重试。")
                .setPositiveButton("重试", (d,w) -> download(release));
        } else {
            long saved = temp.length();
            String hint = saved > 0 ? "已保留 " + mb(saved) + " MB，可稍后继续下载。"
                : "可更换网络重试，或用浏览器下载后覆盖安装。";
            builder = failureDialog("下载中断", status, e, hint)
                .setNeutralButton("浏览器下载", (d,w) -> openBrowser(release.url))
                .setPositiveButton(saved > 0 ? "继续下载" : "重试", (d,w) -> download(release));
        }
        dialog = builder.show();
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
    private static long code(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    @SuppressWarnings("deprecation")
    private void verify(File file, UpdateRelease release) throws IOException {
        // Older Android archive parsers only collect certificates when GET_SIGNATURES
        // is also set. Still require and compare the current signers on API 28+.
        PackageInfo apk = packages.getPackageArchiveInfo(file.getPath(), signatureFlags() | PackageManager.GET_SIGNATURES);
        if (apk == null) throw new PackageError("系统无法解析安装包。");
        UpdateStatus.verifyTarget(release, installed.packageName, code(installed),
                apk.packageName, apk.versionName, code(apk));
        Signature[] local = signers(installed), remote = signers(apk);
        if (local == null || local.length == 0) throw new PackageError("无法读取已安装应用的签名。");
        if (remote == null || remote.length == 0) throw new PackageError("无法读取新版安装包的签名。");
        if (!Arrays.equals(local, remote)) throw new PackageError("新版安装包与当前应用签名不一致。");
    }

    private void install(UpdateStatus status) {
        // Android handles source approval and the final user confirmation.
        Intent intent = new Intent(Intent.ACTION_VIEW)
            .setDataAndType(UpdateProvider.uri(activity), UpdateProvider.MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(intent);
        } catch (RuntimeException e) {
            status.stage = "打开系统安装器";
            dialog = failureDialog("无法打开系统安装器", status, e, "请检查设备是否允许投研台安装应用。").show();
        }
    }
}
