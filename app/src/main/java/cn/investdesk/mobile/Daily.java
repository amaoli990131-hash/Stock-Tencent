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
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Raw, completed daily sessions from Sohu. Call on a worker thread only. */
public final class Daily {
    private Daily() {}

    private static final Pattern ID = Pattern.compile("(?:sh(?:60[0135]|688)|sz(?:00[0123]|30[012]))[0-9]{3}");
    private static final String EMPTY = "{\"data\":{},\"received\":0}";
    private static final int MAX_BYTES = 1024 * 1024;
    private static long nextRequest;

    /** Interval is (from, to]. The current Beijing session is supplied by the quote feed. */
    public static String fill(String ids, String from, String to) {
        if (ids == null || ids.isEmpty() || ids.length() > 539 || from == null || to == null
                || from.length() != 10 || to.length() != 10) return EMPTY;
        try {
            LocalDate base = LocalDate.parse(from), target = LocalDate.parse(to);
            long days = ChronoUnit.DAYS.between(base, target);
            if (days < 1 || days > 366 || !target.isBefore(LocalDate.now(ZoneOffset.ofHours(8)))) return EMPTY;
            Map<String, String> symbols = new LinkedHashMap<>();
            for (String id : ids.split(",", -1)) {
                if (!ID.matcher(id).matches() || symbols.put("cn_" + id.substring(2), id) != null) return EMPTY;
            }
            if (symbols.size() * (days + 5) > 3600) return EMPTY;
            String query = String.join("%2C", symbols.keySet());
            // A short anchor distinguishes a suspension from a missing symbol.
            // Sohu sometimes replies 500 or {} when one member has no bars at
            // all. Request a longer anchor once, still discarding older rows.
            String raw = read(query, base.minusDays(5), target);
            if (raw == null || raw.trim().equals("{}")) {
                raw = read(query, base.minusDays(45), target);
            }
            return raw == null ? EMPTY : parse(raw, symbols, base, target);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return EMPTY;
        } catch (IOException | JSONException | RuntimeException unavailable) {
            return EMPTY;
        }
    }

    private static synchronized void pace() throws InterruptedException {
        long remaining = nextRequest - System.nanoTime();
        if (remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining);
        nextRequest = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
    }

    private static String read(String query, LocalDate start, LocalDate end)
            throws IOException, InterruptedException {
        String url = "https://q.stock.sohu.com/hisHq?code=" + query
                + "&start=" + start.format(DateTimeFormatter.BASIC_ISO_DATE)
                + "&end=" + end.format(DateTimeFormatter.BASIC_ISO_DATE)
                + "&order=A&period=d&rt=json&stat=0";
        pace();
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(7000);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) InvestDesk/1.0");
            int status = conn.getResponseCode();
            if (status == 500) return null;
            if (status != 200 || conn.getContentLengthLong() > MAX_BYTES)
                throw new IOException("Unexpected history response");
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > MAX_BYTES) throw new IOException("Oversized history");
                    out.write(buf, 0, n);
                }
                return out.toString("GB18030");
            }
        } finally {
            conn.disconnect();
        }
    }

    // Missing member, failed status, corrupt rows or a duplicate => omit the
    // symbol. A confirmed no-trade interval instead returns a present [].
    static String parse(String raw, Map<String, String> symbols, LocalDate base, LocalDate target)
            throws JSONException {
        JSONArray source = new JSONArray(raw);
        JSONObject data = new JSONObject();
        List<String> seen = new ArrayList<>();
        for (int i = 0; i < source.length(); i++) {
            JSONObject item = source.optJSONObject(i);
            if (item == null) continue;
            String id = symbols.get(item.optString("code"));
            if (id == null) continue;
            if (seen.contains(id)) {
                data.remove(id);
                continue;
            }
            seen.add(id);
            if (item.optInt("status", -1) != 0) continue;
            JSONArray rows = item.optJSONArray("hq");
            if (rows == null) continue;
            try {
                data.put(id, bars(rows, base, target));
            } catch (JSONException | RuntimeException badRow) {
                // Never advance this symbol's cursor past an invalid day.
            }
        }
        return new JSONObject().put("data", data).put("received", data.length()).toString();
    }

    private static JSONArray bars(JSONArray rows, LocalDate base, LocalDate target) throws JSONException {
        JSONArray out = new JSONArray();
        LocalDate last = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONArray r = rows.getJSONArray(i);
            LocalDate day = LocalDate.parse(r.getString(0));
            if ((last != null && !day.isAfter(last)) || day.isAfter(target))
                throw new IllegalArgumentException("Unexpected order");
            last = day;
            if (!day.isAfter(base)) continue;
            double lots = r.getDouble(7);
            if (lots == 0) continue;
            double open = r.getDouble(1), close = r.getDouble(2);
            double low = r.getDouble(5), high = r.getDouble(6);
            // Previous close on the exchange's reference basis. On an ex-date
            // this is deliberately not the previous session's unadjusted price.
            double previous = Math.round((close - r.getDouble(3)) * 100.0) / 100.0;
            if (!(lots > 0 && previous > 0 && low > 0 && low <= Math.min(open, close)
                    && high >= Math.max(open, close) && Double.isFinite(high)
                    && Double.isFinite(lots) && Double.isFinite(r.getDouble(3))))
                throw new IllegalArgumentException("Invalid OHLC");
            out.put(new JSONArray().put(day.toString()).put(open).put(close)
                    .put(high).put(low).put(lots).put(previous));
        }
        return out;
    }
}
