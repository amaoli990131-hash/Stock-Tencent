package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Exchange-wide reports for the screener. Blocking, run away from the UI thread. */
public final class Factors {
    private Factors() {}
    private static final String HOST = "https://datacenter-web.eastmoney.com/api/data/v1/get";
    private static final String A_SHARES = "(SECURITY_TYPE_CODE=\"058001001\")";
    private static final Pattern CODE = Pattern.compile("(?:60[0135]|688|00[0123]|30[012])[0-9]{3}");
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final int PAGE_SIZE = 500;

    // Use a single common fiscal period after its regular filing window.
    // Q1 and the previous annual report have the same deadline.
    static LocalDate period(LocalDate today) {
        int year = today.getYear();
        if (today.getMonthValue() >= 11) return LocalDate.of(year, 9, 30);
        if (today.getMonthValue() >= 9) return LocalDate.of(year, 6, 30);
        if (today.getMonthValue() >= 5) return LocalDate.of(year, 3, 31);
        return LocalDate.of(year - 1, 9, 30);
    }

    /** Empty object on an incomplete transfer. Consumers keep the last complete snapshot. */
    public static String load() {
        if (!BUSY.compareAndSet(false, true)) return "{}";
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            LocalDate today = LocalDate.now(ZoneOffset.ofHours(8));
            LocalDate end = period(today);
            LocalDate priorYear = LocalDate.of(end.getYear() - 1, 12, 31);
            LocalDate next = end.plusDays(1).plusMonths(3).minusDays(1);
            List<Callable<Map<String, JSONObject>>> jobs = new ArrayList<>();
            for (LocalDate date : new LocalDate[]{end, priorYear, end.minusYears(1)}) {
                boolean latest = date.equals(end);
                jobs.add(() -> table("RPT_LICO_FN_CPD", "TOTAL_OPERATE_INCOME"
                                + (latest ? ",NOTICE_DATE,WEIGHTAVG_ROE,XSMLL,MGJYXJJE,BASIC_EPS,"
                                + "YSTZ,SJLTZ,PUBLISHNAME" : ""),
                        "(REPORTDATE='" + date + "')" + A_SHARES, ""));
                jobs.add(() -> table("RPT_DMSK_FN_CASHFLOW", "NETCASH_OPERATE",
                        "(REPORT_DATE='" + date + "')" + A_SHARES, ""));
            }
            jobs.add(() -> table("RPT_SHAREBONUS_DET", "EX_DIVIDEND_DATE,PRETAX_BONUS_RMB",
                    "(EX_DIVIDEND_DATE>'" + today.minusYears(1) + "')(EX_DIVIDEND_DATE<='" + today
                    + "')(PRETAX_BONUS_RMB>0)", "EX_DIVIDEND_DATE"));
            // 004 = profit attributable to shareholders, comparable to PARENT_NETPROFIT.
            jobs.add(() -> table("RPT_PUBLIC_OP_NEWPREDICT", "NOTICE_DATE,ADD_AMP_LOWER,ADD_AMP_UPPER",
                    "(REPORT_DATE='" + next + "')(PREDICT_FINANCE_CODE=\"004\")"
                    + "(NOTICE_DATE<='" + today + "')", "NOTICE_DATE"));
            List<Future<Map<String, JSONObject>>> results = workers.invokeAll(jobs, 100, TimeUnit.SECONDS);
            List<Map<String, JSONObject>> tables = new ArrayList<>();
            for (Future<Map<String, JSONObject>> result : results) tables.add(result.get());
            // Missing pages must never silently remove one block of securities.
            for (int i = 0; i < 6; i++) {
                if (tables.get(i).size() < (i < 2 ? 4900 : 4300)) return "{}";
            }
            if (tables.get(6).size() < 1000) return "{}";
            JSONObject data = new JSONObject();
            Map<String, JSONObject> reports = tables.get(0);
            for (Map.Entry<String, JSONObject> item : reports.entrySet()) {
                String id = item.getKey();
                JSONObject report = item.getValue();
                String notice = report.optString("NOTICE_DATE", "");
                if (notice.length() < 10 || notice.substring(0, 10).compareTo(today.toString()) > 0) continue;
                JSONObject f = metrics(report);
                put(f, "salesTTM", rolling(tables, 0, id, "TOTAL_OPERATE_INCOME"));
                put(f, "flowTTM", rolling(tables, 1, id, "NETCASH_OPERATE"));
                JSONObject bonus = tables.get(6).get(id);
                if (bonus != null) {
                    put(f, "dividend", bonus.optDouble("dividend"));
                    put(f, "dividendTTM", bonus.optDouble("dividendTTM"));
                    f.put("dividendDate", bonus.getString("dividendDate"));
                }
                JSONObject forecast = tables.get(7).get(id);
                if (forecast != null) {
                    double lo = forecast.optDouble("ADD_AMP_LOWER");
                    double hi = forecast.optDouble("ADD_AMP_UPPER");
                    put(f, "forecast", lo > hi ? hi : lo);
                    put(f, "forecastHigh", lo > hi ? lo : hi);
                }
                data.put(id, f);
            }
            if (data.length() < 4900) return "{}";
            return new JSONObject().put("date", end.toString()).put("fetched", today.toString())
                    .put("forecastDate", next.toString()).put("source", "东方财富").put("data", data).toString();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "{}";
        } catch (Exception unavailable) {
            return "{}";
        } finally {
            workers.shutdownNow();
            BUSY.set(false);
        }
    }

    static JSONObject metrics(JSONObject report) throws JSONException {
        JSONObject f = new JSONObject();
        put(f, "roe", report.optDouble("WEIGHTAVG_ROE"));
        put(f, "gross", report.optDouble("XSMLL"));
        double eps = report.optDouble("BASIC_EPS");
        if (eps != 0) put(f, "cash", report.optDouble("MGJYXJJE") / eps);
        put(f, "rev", report.optDouble("YSTZ"));
        put(f, "profit", report.optDouble("SJLTZ"));
        if (!report.isNull("PUBLISHNAME")) f.put("industry", report.optString("PUBLISHNAME"));
        return f;
    }

    static double rolling(List<Map<String, JSONObject>> tables, int offset, String id, String field) {
        JSONObject current = tables.get(offset).get(id);
        JSONObject annual = tables.get(offset + 2).get(id);
        JSONObject previous = tables.get(offset + 4).get(id);
        if (current == null || annual == null || previous == null) return Double.NaN;
        return current.optDouble(field) + annual.optDouble(field) - previous.optDouble(field);
    }

    private static void put(JSONObject result, String key, double value) throws JSONException {
        if (Double.isFinite(value)) result.put(key, value);
    }

    static void dividend(JSONObject output, JSONObject row) throws JSONException {
        // The provider quotes cash before tax for ten shares, not one.
        double perShare = row.optDouble("PRETAX_BONUS_RMB") / 10;
        String ex = row.optString("EX_DIVIDEND_DATE", "");
        if (ex.length() < 10 || !Double.isFinite(perShare) || perShare <= 0) return;
        ex = ex.substring(0, 10);
        if (ex.compareTo(output.optString("dividendDate", "")) > 0) {
            output.put("dividendDate", ex).put("dividend", perShare);
        }
        output.put("dividendTTM", output.optDouble("dividendTTM", 0) + perShare);
    }

    private static Map<String, JSONObject> table(String report, String fields, String filter, String secondSort)
            throws Exception {
        boolean multiple = !secondSort.isEmpty();
        boolean dividends = report.equals("RPT_SHAREBONUS_DET");
        String query = HOST + "?reportName=" + report
                + "&columns=" + URLEncoder.encode("SECURITY_CODE," + fields, "UTF-8")
                + "&filter=" + URLEncoder.encode(filter, "UTF-8")
                + "&sortColumns=SECURITY_CODE" + (multiple ? "%2C" + secondSort : "")
                + "&sortTypes=" + (multiple ? "1%2C-1" : "1")
                + "&source=WEB&client=WEB&pageSize=" + PAGE_SIZE + "&pageNumber=";
        Map<String, JSONObject> result = new TreeMap<>();
        int pages = 1, count = -1, read = 0;
        for (int page = 1; page <= pages; page++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            JSONObject raw;
            try {
                raw = request(query + page);
            } catch (IOException | JSONException first) {
                Thread.sleep(450);
                raw = request(query + page);
            }
            if (raw.isNull("result") && page == 1 && report.equals("RPT_PUBLIC_OP_NEWPREDICT")
                    && (raw.optString("message").contains("暂无数据")
                    || raw.optString("message").contains("返回数据为空"))) break;
            JSONObject response = raw.getJSONObject("result");
            if (page == 1) {
                pages = response.getInt("pages");
                count = response.getInt("count");
            }
            if (pages > 32 || response.getInt("pages") != pages || response.getInt("count") != count)
                throw new IOException("Changed report while downloading");
            JSONArray rows = response.getJSONArray("data");
            read += rows.length();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String code = row.optString("SECURITY_CODE");
                if (!CODE.matcher(code).matches()) continue;
                String id = (code.startsWith("6") ? "sh" : "sz") + code;
                if (dividends) {
                    JSONObject state = result.get(id);
                    if (state == null) state = new JSONObject();
                    dividend(state, row);
                    if (state.has("dividend")) result.put(id, state);
                } else if (!result.containsKey(id)) {
                    // Forecast table is ordered newest notice first per security.
                    result.put(id, row);
                }
            }
        }
        if (count >= 0 && read != count) throw new IOException("Incomplete report");
        return result;
    }

    private static JSONObject request(String url) throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(4500);
            c.setReadTimeout(6500);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "InvestDesk/1.0 (Android)");
            if (c.getResponseCode() != 200) throw new IOException("Report response " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (data.size() + n > 768 * 1024) throw new IOException("Report too large");
                    data.write(buf, 0, n);
                }
                return new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }
}
