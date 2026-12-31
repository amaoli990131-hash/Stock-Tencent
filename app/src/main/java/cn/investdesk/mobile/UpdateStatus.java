package cn.investdesk.mobile;

import java.io.IOException;
import java.util.Locale;

/** Report only known fields. Raw exception messages can contain signed URLs or file paths. */
final class UpdateStatus {
    static final class PackageError extends IOException {
        PackageError(String reason) { super(reason); }
    }

    static void verifyTarget(UpdateRelease release, String installedPackage, long installedCode,
                             String apkPackage, String apkVersion, long apkCode) throws PackageError {
        if (!installedPackage.equals(apkPackage)) throw new PackageError("安装包的应用标识与投研台不一致。");
        if (!release.version.equals(apkVersion)) throw new PackageError("安装包版本与发布版本不符。");
        if (apkCode <= installedCode) throw new PackageError("安装包的版本号未高于当前版本。");
        if (release.fromStorage() && release.versionCode != apkCode)
            throw new PackageError("安装包的版本号与更新清单不一致。");
    }

    private final String current, target;
    final long size;
    String stage;
    int attempt;
    long received;

    UpdateStatus(String current, String target, long size) {
        this.current = current;
        this.target = target;
        this.size = size;
        stage = target == null ? "检查更新" : "连接下载地址";
    }

    static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / 1048576.0);
    }

    int percent() {
        return size > 0 ? (int)(Math.min(size, Math.max(0, received)) * 100 / size) : 0;
    }

    String volume() {
        return mb(received) + " / " + mb(size) + " MB";
    }

    void transfer(int attempt, long bytes) {
        this.attempt = attempt;
        received = bytes;
        stage = bytes == size ? "校验文件完整性" : "下载安装包";
    }

    String reason(Throwable e) {
        if (e instanceof PackageError) return e.getMessage();
        if ("打开系统安装器".equals(stage)) return "系统未能打开安装界面。";
        if ("打开浏览器".equals(stage)) return "系统未能打开浏览器。";
        if ("校验应用信息".equals(stage)) return "系统未能读取应用信息。";
        String reason = UpdateRelease.reason(e);
        if (reason != null) return reason + "。";
        return stage + "时发生异常。";
    }

    String details(Throwable e, int sdk) {
        StringBuilder result = new StringBuilder("投研台 ").append(current);
        if (target != null) result.append(" → ").append(target);
        result.append(" · Android API ").append(sdk).append("\n阶段　").append(stage);
        if (attempt == 4) result.append(" · 重新完整下载");
        else if (attempt > 0) result.append(" · 第 ").append(attempt).append(" 次尝试");
        if (size > 0) result.append("\n进度　").append(percent()).append("% · ").append(volume());
        String host = UpdateRelease.host(e);
        if (host != null && !host.isEmpty()) result.append("\n地址　").append(host);
        result.append("\n错误　").append(e.getClass().getSimpleName());
        if (e instanceof UpdateRelease.HttpError)
            result.append(" · HTTP ").append(((UpdateRelease.HttpError)e).code);
        return result.toString();
    }
}
