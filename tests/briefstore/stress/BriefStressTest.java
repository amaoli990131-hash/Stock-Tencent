package cn.investdesk.mobile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

// D4 uses a separate JVM and class path. These artificial sessions exercise
// archive volume only. They do not model exchange holidays or device storage.
final class BriefCalendar {
    static final LocalTime END = LocalTime.of(14,10);
    static boolean trading(LocalDate date) {
        return date.getDayOfWeek().getValue() <= 5 && date.getDayOfMonth() > 2;
    }
}

public final class BriefStressTest {
    private static final int SIZE = 1250;
    private static final String[] STATUS = {"published", "published", "published", "published",
            "published", "published", "empty", "missed", "timeout", "insufficient"};

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static JSONObject issue(LocalDate date, int age, LocalDate through) throws Exception {
        String status = STATUS[age % STATUS.length];
        JSONArray picks = new JSONArray();
        if ("published".equals(status)) {
            List<String> sessions = BriefReview.dates(date);
            for (int j = 0; j < 2; j++) {
                JSONObject bars = new JSONObject();
                for (int t = 0; t <= Math.min(age, 7); t++) {
                    if (age % 50 == 10 && t == 3) continue; // Missing T+3 in 25 issues.
                    double close = t < 7 ? 10 : j == 0 ? 10.30 : 9.90;
                    bars.put(sessions.get(t), new JSONArray().put(close).put(10.4).put(9.4).put(10));
                }
                picks.put(new JSONObject("{name:'合成样本',board:'沪市主板',price:10,quoteTime:'14:00:15',"
                        + "score:80,reason:'示例理由',risk:'示例风险',low:8,high:12,"
                        + "sources:[{title:'示例来源',url:'https://example.com/'}]}")
                        .put("id", j == 0 ? "sh600000" : "sh600001").put("quoteDate", date.toString())
                        .put("review", BriefReview.calculate(10, sessions, through, bars)));
            }
        }
        JSONObject issue = new JSONObject("{mode:'trial',rule:'v1',total:5000,valid:4900,excluded:1,reason:'模拟记录'}")
                .put("date", date.toString()).put("status", status).put("eligible", picks.length())
                .put("completed", age % 10 < 7 ? "14:00:30" : "14:10:00").put("picks", picks);
        if (age % 10 == 0) {
            for (int i=0; i<picks.length(); i++) picks.getJSONObject(i).put("quoteTime","15:00:00");
            issue.put("supplement",true).put("started","15:03:00").put("newsThrough","15:04:00")
                    .put("quoteRequested","15:04:30").put("quoteReceived","15:04:50")
                    .put("quoteBasis","close").put("completed","15:05:00")
                    .put("original",BriefStoreTest.failed(date,"missed"));
        }
        return issue;
    }

    private static JSONObject verifySummary(JSONArray issues) throws Exception {
        JSONObject s = BriefReview.summary(issues);
        // 750 published pairs, including six recent pairs and 25 incomplete pairs.
        check(s.getInt("validDays") == 875 && s.getInt("emptyDays") == 125
                && s.getInt("failedDays") == 375 && s.getInt("supplements") == 125, "issue totals " + s);
        check(s.getInt("count") == 1500 && s.getInt("tracking") == 12 && s.getInt("pending") == 50
                && s.getInt("done") == 1438, "review totals " + s);
        check(s.getInt("up") == 719 && s.getInt("hit") == 1438
                && s.getDouble("avg") == 1 && s.getDouble("worst") == -6, "performance " + s);
        return s;
    }

    public static void main(String[] args) throws Exception {
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = LocalDate.of(2020, 1, 3); dates.size() < SIZE && d.getYear() < 2026; d = d.plusDays(1))
            if (BriefCalendar.trading(d)) dates.add(d);
        check(dates.size() == SIZE, "D4 requires the isolated synthetic calendar");
        LocalDate first = dates.get(0), last = dates.get(SIZE - 1);
        check(last.isAfter(first.plusYears(5)), "expected over five synthetic years");
        LocalDateTime now = last.atTime(15, 5);
        JSONArray original = new JSONArray();
        for (int i = 0; i < SIZE; i++) original.put(issue(dates.get(SIZE - i - 1), i, last));
        verifySummary(original);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String digest = BriefArchive.write(out, original, now);
        BriefArchive restored = BriefArchive.read(new ByteArrayInputStream(out.toByteArray()), now);
        check(digest.equals(restored.digest) && restored.entries.size() == SIZE, "checksum or size");
        check(first.toString().equals(restored.from) && last.toString().equals(restored.to), "date range");
        for (int i = 0; i < SIZE; i++) {
            JSONObject entry = restored.entries.get(i);
            check(dates.get(SIZE - 1 - i).toString().equals(entry.getString("date"))
                    && STATUS[i % STATUS.length].equals(entry.getString("status")), "row " + i);
            check(!BriefReview.merge(entry, original.getJSONObject(i), last), "duplicate merge " + i);
        }
        JSONArray rows = new JSONArray(restored.entries);
        JSONObject summary = verifySummary(rows);
        out.reset();
        check(digest.equals(BriefArchive.write(out, rows, now)), "re-export changed the archive");
        System.out.println("D4 simulated JVM calendar only: " + SIZE + " issues, " + first + " to "
                + last + ", " + out.size() + " bytes, round trip OK " + summary);
    }
}
