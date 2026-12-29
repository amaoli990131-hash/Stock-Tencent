package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Same-session Eastmoney main-order net flow in yuan, for a shortlist of A shares. */
public final class FundFlow {
    private FundFlow() {}
    private static final ZoneOffset CHINA = ZoneOffset.ofHours(8);
    private static final Pattern ID = Pattern.compile("(?:sh(?:60|68)|sz(?:00|30))[0-9]{4}");
    private static final int MAX_BYTES = 64 * 1024;
    private static final int LIMIT = 50;

    public static String load(String ids, String date) {
        try {
            if (ids == null || ids.isEmpty() || ids.length() > LIMIT * 9 - 1 ||
                date == null || !date.matches("20[0-9]{2}-[0-9]{2}-[0-9]{2}")) return "{}";
            LocalDate day = LocalDate.parse(date);
            if (day.isAfter(LocalDate.now(CHINA)) || day.getDayOfWeek().getValue() > 5) return "{}";
            Set<String> pending = new LinkedHashSet<>();
            for (String id : ids.split(",", -1)) {
                if (!ID.matcher(id).matches() || !pending.add(id)) return "{}";
            }
            JSONObject data = new JSONObject();
            for (int attempt = 0; attempt < 2 && !pending.isEmpty(); attempt++) {
                if (Thread.currentThread().isInterrupted()) break;
                try {
                    JSONObject part = parse(get(pending), pending, day);
                    for (String id : pending) if (part.has(id)) data.put(id, part.getDouble(id));
                    pending.removeIf(data::has);
                } catch (IOException | JSONException | RuntimeException unavailable) {
                    // Retry missing rows only. A missing value must never become a zero flow.
                }
            }
            return new JSONObject().put("date", date).put("source", "东方财富").put("data", data).toString();
        } catch (RuntimeException | JSONException invalid) {
            return "{}";
        }
    }

    private static String get(Set<String> ids) throws IOException {
        StringBuilder codes = new StringBuilder();
        for (String id : ids) {
            if (codes.length() > 0) codes.append(',');
            codes.append(id.startsWith("sh") ? "1." : "0.").append(id.substring(2));
        }
        String url = "https://push2.eastmoney.com/api/qt/ulist.np/get?fltt=2&secids=" + codes
            + "&fields=f12,f13,f62,f124,f6,f184";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(4000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) InvestDesk/1.3");
            c.setRequestProperty("Referer", "https://data.eastmoney.com/");
            if (c.getResponseCode() != 200 || c.getContentLengthLong() > MAX_BYTES)
                throw new IOException("Unavailable flow data");
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > MAX_BYTES) throw new IOException("Oversized flow data");
                    out.write(buf, 0, n);
                }
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    static JSONObject parse(String raw, Set<String> requested, LocalDate day) throws JSONException {
        JSONObject root = new JSONObject(raw), result = new JSONObject();
        if (root.optInt("rc", -1) != 0) return result;
        JSONArray rows = root.getJSONObject("data").getJSONArray("diff");
        Set<String> seen = new HashSet<>();
        long start = day.atTime(9, 30).toEpochSecond(CHINA);
        long end = day.plusDays(1).atStartOfDay().toEpochSecond(CHINA);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String market = row.optString("f13"), code = row.optString("f12");
            String id = ("1".equals(market) ? "sh" : "0".equals(market) ? "sz" : "") + code;
            if (code.length() != 6 || !requested.contains(id)) continue;
            if (!seen.add(id)) {
                result.remove(id);
                continue;
            }
            double stamp = row.optDouble("f124");
            if (!(stamp >= start && stamp < end) || stamp != Math.rint(stamp)) continue;
            // f62 is the reported 主力净流入 in yuan. Validate units and sign against
            // turnover f6 and the published percentage f184; never derive a missing f62.
            double net = row.optDouble("f62"), turnover = row.optDouble("f6"), ratio = row.optDouble("f184");
            if (!Double.isFinite(net) || !Double.isFinite(turnover) || !Double.isFinite(ratio)
                || turnover <= 0 || Math.abs(net) > turnover || Math.abs(net / turnover * 100 - ratio) > .02) continue;
            result.put(id, net);
        }
        return result;
    }
}
