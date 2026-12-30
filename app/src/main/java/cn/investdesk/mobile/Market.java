package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.FutureTask;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Blocking market data calls. All network destinations and encodings are fixed here. */
public final class Market {
    private Market() {}

    private static final Pattern ID = Pattern.compile("(?:sh|sz)[0-9]{6}");
    private static final Pattern STOCK = Pattern.compile("(?:sh(?:60|68)|sz(?:00|30))[0-9]{4}");
    private static final Pattern ROW = Pattern.compile("(?m)^v_((?:sh|sz)[0-9]{6})=\"([^\"\\r\\n]+)\";");
    private static final DateTimeFormatter TIME = DateTimeFormatter
            .ofPattern("uuuuMMddHHmmss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneOffset CHINA = ZoneOffset.ofHours(8);
    private static final int MAX_QUOTES = 180;
    private static final int MAX_BARS = 120;
    private static final int BATCH_SIZE = 400;
    private static final int MAX_SCAN = 7000;
    private static final Object SCAN_LOCK = new Object();
    private static FutureTask<String> inFlight;
    private static Set<String> inFlightIds = Collections.emptySet();

    public static String scan(String ids) {
        String error = "{\"quotes\":[],\"source\":\"腾讯行情\",\"received\":0,\"total\":0,"
                + "\"error\":\"全市场行情暂不可用\"}";
        if (ids == null || ids.isEmpty() || ids.length() > MAX_SCAN * 9 - 1) return error;
        Set<String> requested = new LinkedHashSet<>();
        for (String id : ids.split(",", -1)) {
            if (!STOCK.matcher(id).matches() || !requested.add(id)) return error;
        }
        // Share only an identical in-flight snapshot. Do not reuse completed
        // snapshots: the briefing has its own quote time and coverage checks.
        FutureTask<String> task;
        boolean owner = false;
        synchronized (SCAN_LOCK) {
            if (inFlight == null || inFlight.isDone()) {
                inFlight = new FutureTask<>(() -> scanBatch(requested, error));
                inFlightIds = requested;
                owner = true;
            } else if (!inFlightIds.equals(requested)) return error;
            task = inFlight;
        }
        try {
            if (owner) task.run();
            return task.get(32, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return error;
        } catch (java.util.concurrent.TimeoutException | ExecutionException | CancellationException ex) {
            return error;
        } finally {
            synchronized (SCAN_LOCK) {
                if (inFlight == task && task.isDone()) {
                    inFlight = null;
                    inFlightIds = Collections.emptySet();
                }
            }
        }
    }

    private static String scanBatch(Set<String> requested, String error) {
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            List<Callable<Map<String, JSONObject>>> tasks = new ArrayList<>();
            List<String> list = new ArrayList<>(requested);
            for (int i = 0; i < list.size(); i += BATCH_SIZE) {
                Set<String> idsInBatch = new LinkedHashSet<>(list.subList(i, Math.min(i + BATCH_SIZE, list.size())));
                tasks.add(() -> batch(idsInBatch));
            }
            JSONArray quotes = new JSONArray();
            int received = 0;
            for (Future<Map<String, JSONObject>> work : workers.invokeAll(tasks, 30, TimeUnit.SECONDS)) {
                try {
                    Map<String, JSONObject> part = work.get();
                    received += part.size();
                    for (JSONObject q : part.values()) {
                        if (q != null) quotes.put(q);
                    }
                } catch (ExecutionException | CancellationException ignored) {
                    // Incomplete snapshots deliberately have received < total, so the UI refuses to rank.
                }
            }
            return new JSONObject().put("source", "腾讯行情").put("quotes", quotes)
                    .put("received", received).put("total", requested.size()).toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error;
        } catch (JSONException e) {
            return error;
        } finally {
            workers.shutdownNow();
        }
    }

    private static Map<String, JSONObject> batch(Set<String> pending) {
        Map<String, JSONObject> received = new LinkedHashMap<>();
        for (int attempt = 0; attempt < 2 && !pending.isEmpty() && !Thread.currentThread().isInterrupted(); attempt++) {
            try {
                String body = get("https://qt.gtimg.cn/q=" + String.join(",", pending), "GBK");
                received.putAll(tencentRows(body, pending));
                pending.removeAll(received.keySet());
            } catch (IOException | JSONException | RuntimeException ignored) {
                // Retry only missing symbols, at most once and within the common deadline.
            }
        }
        return received;
    }

    public static String fetch(String ids) {
        String error = "{\"quotes\":[],\"source\":\"\",\"error\":\"未获取到有效行情\"}";
        if (ids == null || ids.isEmpty() || ids.length() > MAX_QUOTES * 9 - 1) return error;
        Set<String> requested = new LinkedHashSet<>();
        for (String id : ids.split(",", -1)) {
            if (!ID.matcher(id).matches()) return error;
            requested.add(id);
        }
        try {
            String body = get("https://qt.gtimg.cn/q=" + String.join(",", requested), "GBK");
            JSONArray quotes = parseTencent(body, requested);
            if (quotes.length() > 0) return result("quotes", quotes, "腾讯行情");
        } catch (IOException | JSONException | RuntimeException ignored) {
            // Switch providers for the whole snapshot, never merge timestamps from two feeds.
        }
        try {
            StringBuilder secids = new StringBuilder();
            for (String id : requested) {
                if (secids.length() > 0) secids.append(',');
                secids.append(eastId(id));
            }
            String body = get("https://push2.eastmoney.com/api/qt/ulist.np/get?fltt=2"
                    + "&fields=f2,f3,f6,f8,f12,f13,f14,f15,f16,f17,f18,f20,f23,f115,f124&secids="
                    + secids, "UTF-8");
            JSONArray quotes = parseEast(body, requested);
            if (quotes.length() > 0) return result("quotes", quotes, "东方财富");
        } catch (IOException | JSONException | RuntimeException ignored) {
            // An empty snapshot signals the UI to show an explicit unavailable/stale state.
        }
        return error;
    }

    public static String financial(String id) {
        String error = "{\"reports\":[],\"source\":\"\",\"error\":\"财报暂不可用\"}";
        if (id == null || !STOCK.matcher(id).matches()) return error;
        String code = id.substring(2);
        try {
            String body = get("https://datacenter-web.eastmoney.com/api/data/v1/get?"
                    + "reportName=RPT_LICO_FN_CPD&columns=SECURITY_CODE%2CREPORTDATE%2CNOTICE_DATE"
                    + "%2CTOTAL_OPERATE_INCOME%2CPARENT_NETPROFIT%2CWEIGHTAVG_ROE%2CBASIC_EPS%2CYSTZ%2CSJLTZ"
                    + "&filter=%28SECURITY_CODE%3D%22" + code + "%22%29&sortColumns=REPORTDATE"
                    + "&sortTypes=-1&pageSize=5&source=WEB&client=WEB", "UTF-8");
            JSONArray reports = new JSONObject(body).getJSONObject("result").getJSONArray("data");
            if (reports.length() > 5) return error;
            for (int i = 0; i < reports.length(); i++) {
                if (!code.equals(reports.getJSONObject(i).optString("SECURITY_CODE"))) return error;
            }
            return result("reports", reports, "东方财富");
        } catch (IOException | JSONException | RuntimeException ignored) {
            return error;
        }
    }

    public static String history(String id) {
        String error = "{\"bars\":[],\"source\":\"\",\"error\":\"日线暂不可用\"}";
        if (id == null || !ID.matcher(id).matches()) return error;
        try {
            String body = get("https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param="
                    + id + ",day,,," + MAX_BARS + ",qfq", "UTF-8");
            JSONArray bars = parseTencentBars(body, id);
            if (bars.length() > 0) return result("bars", bars, "腾讯行情");
        } catch (IOException | JSONException | RuntimeException ignored) {
            // Fallback requests the same adjustment type and the same interval.
        }
        try {
            String body = get("https://push2his.eastmoney.com/api/qt/stock/kline/get?secid="
                    + eastId(id) + "&fields1=f1,f2,f3,f4,f5,f6&fields2=f51,f52,f53,f54,f55,f56"
                    + "&klt=101&fqt=1&end=20500101&lmt=" + MAX_BARS, "UTF-8");
            JSONArray bars = parseEastBars(body, id);
            if (bars.length() > 0) return result("bars", bars, "东方财富");
        } catch (IOException | JSONException | RuntimeException ignored) {
            // Never fabricate a chart.
        }
        return error;
    }

    private static String result(String key, JSONArray data, String source) throws JSONException {
        return new JSONObject().put(key, data).put("source", source).toString();
    }

    private static String get(String address, String charset) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(3500);
        c.setReadTimeout(4500);
        c.setRequestProperty("User-Agent", "InvestDesk/1.0 (Android)");
        try {
            if (c.getResponseCode() != 200) throw new IOException("行情接口响应异常");
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (data.size() + n > 512 * 1024) throw new IOException("响应过大");
                    data.write(buf, 0, n);
                }
                return data.toString(charset);
            }
        } finally {
            c.disconnect();
        }
    }

    private static String eastId(String id) {
        return (id.startsWith("sh") ? "1." : "0.") + id.substring(2);
    }

    private static double number(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static Object optional(double value) {
        return Double.isFinite(value) ? value : JSONObject.NULL;
    }

    private static boolean validPrices(double open, double last, double high, double low) {
        return Double.isFinite(high) && low > 0 && low <= open && low <= last
                && high >= open && high >= last;
    }

    private static JSONObject quote(String id, String name, String time, double price, double prev,
                                    double open, double high, double low, double pct, double amount,
                                    double turnover, double pe, double pb, double cap) throws JSONException {
        // Suspended and delisted securities can have today's timestamp but zero open/volume.
        if (name.trim().isEmpty() || name.length() > 48 || !validPrices(open, price, high, low)
                || !Double.isFinite(prev) || prev <= 0 || !Double.isFinite(amount) || amount <= 0
                || time.length() != 14) return null;
        try {
            LocalDateTime.parse(time, TIME);
        } catch (DateTimeParseException e) {
            return null;
        }
        double calculated = (price - prev) * 100 / prev;
        if (!Double.isFinite(calculated)) return null;
        if (!Double.isFinite(pct)) pct = Math.round(calculated * 100) / 100.0;
        if (Math.abs(pct - calculated) > 0.05) return null;
        return new JSONObject().put("id", id).put("name", name.trim()).put("time", time)
                .put("price", price).put("prev", prev).put("open", open).put("high", high)
                .put("low", low).put("pct", pct).put("amount", amount)
                .put("turnover", turnover >= 0 ? optional(turnover) : JSONObject.NULL)
                .put("pe", pe != 0 ? optional(pe) : JSONObject.NULL)
                .put("pb", pb != 0 ? optional(pb) : JSONObject.NULL)
                .put("cap", cap > 0 ? optional(cap) : JSONObject.NULL);
    }

    static JSONArray parseTencent(String body, Set<String> requested) throws JSONException {
        JSONArray rows = new JSONArray();
        for (JSONObject q : tencentRows(body, requested).values()) {
            if (q != null) rows.put(q);
        }
        return rows;
    }

    // A null value marks a real response with no trades, counted for coverage but never ranked.
    static Map<String, JSONObject> tencentRows(String body, Set<String> requested) throws JSONException {
        Map<String, JSONObject> rows = new LinkedHashMap<>();
        Matcher m = ROW.matcher(body);
        while (m.find()) {
            String id = m.group(1);
            if (!requested.contains(id) || rows.get(id) != null) continue;
            String[] f = m.group(2).split("~", -1);
            if (f.length <= 46 || !id.substring(2).equals(f[2]) || f[1].trim().isEmpty()) continue;
            // Both fields are in 10,000 CNY. Index 57 has more precision than 37.
            double amount = f.length > 57 ? number(f[57]) : Double.NaN;
            if (!(amount > 0)) amount = number(f[37]);
            if (amount == 0 && number(f[6]) == 0 && number(f[5]) == 0 && number(f[4]) > 0) {
                rows.put(id, null);
                continue;
            }
            JSONObject item = quote(id, f[1], f[30], number(f[3]), number(f[4]), number(f[5]),
                    number(f[33]), number(f[34]), number(f[32]), amount * 10000,
                    number(f[38]), number(f[39]), number(f[46]), number(f[45]));
            if (item != null) {
                double volume = number(f[6]) / (id.startsWith("sh688") ? 100.0 : 1.0);
                if (volume > 0 && Double.isFinite(volume)) item.put("volume", volume);
                rows.put(id, item);
            }
        }
        return rows;
    }

    static JSONArray parseEast(String body, Set<String> requested) throws JSONException {
        JSONArray raw = new JSONObject(body).getJSONObject("data").getJSONArray("diff");
        JSONArray rows = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject q = raw.optJSONObject(i);
            if (q == null) continue;
            String code = q.optString("f12");
            int market = q.optInt("f13", -1);
            if (market != 0 && market != 1) continue;
            String id = (market == 1 ? "sh" : "sz") + code;
            if (!requested.contains(id) || seen.contains(id) || !q.has("f14") || q.isNull("f14")) continue;
            long epoch = q.optLong("f124", 0);
            if (epoch < 1000000000L || epoch > 9999999999L) continue;
            String time = Instant.ofEpochSecond(epoch).atOffset(CHINA).format(TIME);
            JSONObject item = quote(id, q.optString("f14"), time, q.optDouble("f2"), q.optDouble("f18"),
                    q.optDouble("f17"), q.optDouble("f15"), q.optDouble("f16"), q.optDouble("f3"),
                    q.optDouble("f6"), q.optDouble("f8"), q.optDouble("f115"),
                    q.optDouble("f23"), q.optDouble("f20") / 100000000);
            if (item != null) {
                rows.put(item);
                seen.add(id);
            }
        }
        return rows;
    }

    static JSONArray parseTencentBars(String body, String id) throws JSONException {
        JSONObject data = new JSONObject(body).getJSONObject("data").getJSONObject(id);
        JSONArray raw = data.optJSONArray("qfqday");
        if (raw == null) raw = data.getJSONArray("day"); // Indices have no corporate actions.
        JSONObject quotes = data.optJSONObject("qt");
        JSONArray latest = quotes == null ? null : quotes.optJSONArray(id);
        JSONArray bars = new JSONArray();
        for (int i = Math.max(0, raw.length() - MAX_BARS); i < raw.length(); i++) {
            JSONArray row = raw.optJSONArray(i);
            if (row == null || row.length() < 6) continue;
            String day = row.optString(0);
            // Some ETFs have a two-decimal intraday candle but three-decimal quote fields.
            if (i == raw.length() - 1 && latest != null && latest.length() > 34
                    && latest.optString(2).equals(id.substring(2))
                    && latest.optString(30).startsWith(day.replace("-", ""))
                    && validPrices(latest.optDouble(5), latest.optDouble(3),
                                   latest.optDouble(33), latest.optDouble(34))) {
                addBar(bars, day, latest.optDouble(5), latest.optDouble(3),
                        latest.optDouble(33), latest.optDouble(34), row.optDouble(5));
            } else {
                addBar(bars, day, row.optDouble(1), row.optDouble(2), row.optDouble(3),
                        row.optDouble(4), row.optDouble(5));
            }
        }
        return bars;
    }

    static JSONArray parseEastBars(String body, String id) throws JSONException {
        JSONObject data = new JSONObject(body).getJSONObject("data");
        JSONArray bars = new JSONArray();
        if (!eastId(id).equals(data.optString("market") + "." + data.optString("code"))) return bars;
        JSONArray raw = data.getJSONArray("klines");
        for (int i = Math.max(0, raw.length() - MAX_BARS); i < raw.length(); i++) {
            String[] row = raw.optString(i).split(",", -1);
            if (row.length < 6) continue;
            addBar(bars, row[0], number(row[1]), number(row[2]), number(row[3]),
                    number(row[4]), number(row[5]));
        }
        return bars;
    }

    private static void addBar(JSONArray bars, String day, double open, double close,
                               double high, double low, double volume) throws JSONException {
        if (day.length() != 10 || !validPrices(open, close, high, low)
                || !Double.isFinite(volume) || volume <= 0) return;
        if (bars.length() > 0 && day.compareTo(bars.getJSONArray(bars.length() - 1).getString(0)) <= 0) return;
        try {
            LocalDate.parse(day);
        } catch (DateTimeParseException e) {
            return;
        }
        bars.put(new JSONArray().put(day).put(open).put(close).put(high).put(low).put(volume));
    }
}
