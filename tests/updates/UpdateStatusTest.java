package cn.investdesk.mobile;

import java.io.IOException;
import java.net.SocketTimeoutException;

public final class UpdateStatusTest {
    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    public static void main(String[] args) {
        UpdateStatus check = new UpdateStatus("1.3.0", null, 0);
        IOException raw = new IOException("https://github.com/a?sig=SECRET /data/user/0/priv");
        String metadata = check.details(raw, 28);
        check(metadata.contains("检查更新") && !metadata.contains("%"), "check has no progress");
        check(!metadata.contains("SECRET") && !check.reason(raw).contains("/data/"), "no raw error text");

        UpdateStatus s = new UpdateStatus("1.3.0", "1.3.1", 20 * 1048576);
        check(s.percent() == 0, "initial");
        s.transfer(1, 5 * 1048576);
        check(s.percent() == 25 && s.volume().equals("5.0 / 20.0 MB"), "partial progress");
        s.transfer(2, s.received);
        UpdateRelease.HttpError http = new UpdateRelease.HttpError(503, "github.com");
        String report = s.details(http, 36);
        check(report.contains("1.3.0 → 1.3.1") && report.contains("第 2 次尝试")
            && report.contains("25%") && report.contains("HTTP 503") && report.contains("github.com"),
            "resumed download diagnostics");
        SocketTimeoutException timeout = new SocketTimeoutException("SECRET");
        check(s.reason(timeout).contains("超时") && !s.reason(timeout).contains("SECRET"), "timeout");
        s.transfer(2, s.size - 1);
        check(s.percent() == 99, "must not round up to 100");
        s.transfer(2, s.size);
        check(s.percent() == 100 && s.stage.contains("完整性"), "verification");
        s.transfer(4, 0);
        check(s.percent() == 0 && s.stage.contains("下载"), "restart resets the bar");
        s.stage = "校验应用信息";
        check(s.reason(new UpdateStatus.PackageError("签名不一致。")).equals("签名不一致。"), "signature issue");
        System.out.println("Update progress and safe diagnostics checks passed.");
    }
}
