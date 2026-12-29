package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Once-daily public event screens. Missing tables have no date and no matches. */
public final class Events {
    private Events() {}
    private static final String BUY = "increase_holding";
    private static final String VISIT = "investor_investigation";
    private static final String FUND = "major_force";
    private static final String ORG = "institution_chasing";
    private static final String LATE = "abnormal_trade_at_dayend";
    private static final String MARGIN = "margin_trade";
    private static final ZoneOffset CHINA = ZoneOffset.ofHours(8);
    private static final Pattern STOCK = Pattern.compile("(?:60[0135]|688|00[0123]|30[012])[0-9]{3}");
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    public static String load() {
        if (!BUSY.compareAndSet(false, true)) return "{}";
        try {
            return snapshot(LocalDate.now(CHINA));
        } catch (Exception unavailable) {
            return "{}";
        } finally {
            BUSY.set(false);
        }
    }

    static String snapshot(LocalDate today) throws Exception {
        JSONObject rules = new JSONObject(), units = new JSONObject(), dates = new JSONObject();
        JSONObject data = new JSONObject(), errors = new JSONObject();
        Map<String, Double> dayChanges = new TreeMap<>();
        rules.put(BUY, "近30个自然日内董监高本人通过竞价交易或二级市场买入A股，按披露增持股数合计，不抵减减持。");
        rules.put(VISIT, "近30个自然日有机构调研公告，按单次公告中接待机构数的最大值排序，多次调研不累加。");
        rules.put(FUND, "东方财富沪深主力净流入榜前100名中的净流入股票，按快照时点的净额排序。资金分类为行情商估算。");
        rules.put(ORG, "最新已披露龙虎榜中，单日榜机构席位净买入额为正。剔除多日累计榜，同股多条取最大正值。");
        rules.put(LATE, "14:30至收盘，东方财富大笔买入异动金额减大笔卖出异动金额为正。仅统计盘口异动。日期通过收盘行情交叉核对。");
        rules.put(MARGIN, "最近披露的融资数据中，股价当日上涨且融资净买入额超过1000万元。");
        units.put(BUY, "股").put(VISIT, "家").put(FUND, "元").put(ORG, "元").put(LATE, "元").put(MARGIN, "元");
        for (String key : new String[]{BUY, VISIT, ORG, MARGIN, FUND, LATE}) {
            if (Thread.currentThread().isInterrupted()) break;
            Map<String, Double> values = new TreeMap<>();
            try {
                String date;
                if (FUND.equals(key)) date = fund(values);
                else if (LATE.equals(key)) date = late(values, dayChanges);
                else date = table(key, today, values);
                LocalDate when = LocalDate.parse(date);
                if (when.isAfter(today) || when.isBefore(today.minusDays(15)))
                    throw new IOException("日期异常");
                dates.put(key, date);
                for (Map.Entry<String, Double> item : values.entrySet()) {
                    if (!(item.getValue() > 0) || !Double.isFinite(item.getValue())) continue;
                    JSONObject f = data.optJSONObject(item.getKey());
                    if (f == null) data.put(item.getKey(), f = new JSONObject());
                    f.put(key, item.getValue());
                }
            } catch (Exception invalid) {
                errors.put(key, "数据源暂不可用或日期未核实");
            }
        }
        if (!dates.has(FUND) && dates.has(LATE) && !dayChanges.isEmpty()) {
            // Neither source identifies participants. Keep the event proxy explicitly labelled.
            java.util.List<String> ranked = new java.util.ArrayList<>(dayChanges.keySet());
            ranked.sort((a, b) -> Double.compare(dayChanges.get(b), dayChanges.get(a)));
            for (int i = 0; i < Math.min(100, ranked.size()); i++) {
                String id = ranked.get(i);
                double amount = dayChanges.get(id);
                if (amount <= 0) break;
                JSONObject f = data.optJSONObject(id);
                if (f == null) data.put(id, f = new JSONObject());
                f.put(FUND, amount);
            }
            rules.put(FUND, "主力榜暂不可用，改按全天大笔买入异动金额减大笔卖出异动金额，取正值前100。仅统计东方财富盘口异动，不能代表全日主力净流入。");
            dates.put(FUND, dates.getString(LATE));
            errors.remove(FUND);
        }
        if (dates.length() == 0) return "{}";
        return new JSONObject().put("fetched", today.toString()).put("dates", dates)
                .put("source", "东方财富").put("data", data).put("rules", rules)
                .put("units", units).put("errors", errors).toString();
    }

    static String stock(String code) {
        return STOCK.matcher(code).matches() ? (code.startsWith("6") ? "sh" : "sz") + code : null;
    }

    private static void merge(Map<String, Double> map, String id, double value, boolean sum) {
        if (id == null || !Double.isFinite(value)) return;
        double before = map.containsKey(id) ? map.get(id) : 0;
        map.put(id, sum ? before + value : Math.max(before, value));
    }

    private static String table(String key, LocalDate today, Map<String, Double> values) throws Exception {
        String report, columns, sort, field, filter;
        boolean rolling = key.equals(BUY) || key.equals(VISIT);
        if (key.equals(BUY)) {
            report = "RPT_EXECUTIVE_HOLD_DETAILS";
            field = "CHANGE_DATE";
            columns = "SECURITY_CODE,CHANGE_DATE,CHANGE_SHARES,CHANGE_REASON,HOLD_TYPE";
            sort = "CHANGE_DATE,GGEID";
            filter = "(CHANGE_SHARES>0)(PERSON_DSE_RELATION=\"本人\")";
        } else if (key.equals(VISIT)) {
            report = "RPT_ORG_SURVEYNEW";
            field = "NOTICE_DATE";
            columns = "SECURITY_CODE,NOTICE_DATE,SUM,RECEIVE_START_DATE";
            sort = "NOTICE_DATE,SECURITY_CODE,RECEIVE_START_DATE";
            filter = "(NUMBERNEW=\"1\")(IS_SOURCE=\"1\")";
        } else if (key.equals(ORG)) {
            report = "RPT_ORGANIZATION_TRADE_DETAILS";
            field = "TRADE_DATE";
            columns = "SECURITY_CODE,TRADE_DATE,NET_BUY_AMT,EXPLANATION";
            sort = "TRADE_DATE,NET_BUY_AMT";
            filter = "";
        } else {
            report = "RPTA_WEB_RZRQ_GGMX";
            field = "DATE";
            columns = "SCODE,DATE,RZJME,ZDF";
            sort = "DATE,RZJME";
            filter = "";
        }
        filter += "(" + field + ">='" + today.minusDays(rolling ? 29 : 14)
                + "')(" + field + "<='" + today + "')";
        String query = "https://datacenter-web.eastmoney.com/api/data/v1/get?source=WEB&client=WEB"
                + "&reportName=" + report + "&columns=" + encode(columns)
                + "&filter=" + encode(filter) + "&sortColumns=" + encode(sort)
                + "&sortTypes=" + encode(key.equals(VISIT) ? "-1,-1,-1" : "-1,-1")
                + "&pageSize=500&pageNumber=";
        int pages = 1, count = -1, seen = 0;
        String date = rolling ? today.toString() : null;
        for (int page = 1; page <= pages; page++) {
            if (page > 16) throw new IOException("数据页数异常");
            JSONObject response = get(query + page).getJSONObject("result");
            if (page == 1) {
                pages = response.getInt("pages");
                count = response.getInt("count");
            } else if (count != response.getInt("count")) {
                throw new IOException("下载期间名单变化");
            }
            JSONArray rows = response.getJSONArray("data");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String when = row.getString(field).substring(0, 10);
                if (date == null) date = when;
                if (!rolling && !date.equals(when)) return date;
                // Query is sorted descending by financing balance change within a day.
                if (key.equals(MARGIN) && row.optDouble("RZJME") <= 10000000) return date;
                event(key, row, values);
                seen++;
            }
        }
        if (seen != count || seen == 0) throw new IOException("未能验证完整性");
        return date;
    }

    static void event(String key, JSONObject row, Map<String, Double> values) {
        String id = stock(row.optString(key.equals(MARGIN) ? "SCODE" : "SECURITY_CODE"));
        if (key.equals(BUY)) {
            String reason = row.optString("CHANGE_REASON");
            if (row.optString("HOLD_TYPE").equals("A股") && (reason.contains("竞价")
                    || reason.equals("二级市场买卖")) && row.optDouble("CHANGE_SHARES") > 0)
                merge(values, id, row.optDouble("CHANGE_SHARES"), true);
        } else if (key.equals(VISIT)) {
            merge(values, id, row.optDouble("SUM"), false);
        } else if (key.equals(ORG)) {
            String explanation = row.optString("EXPLANATION");
            if (!explanation.isEmpty() && !explanation.contains("连续") && !explanation.contains("累计")
                    && !explanation.contains("期间") && !explanation.contains("三个交易日"))
                merge(values, id, row.optDouble("NET_BUY_AMT"), false);
        } else if (key.equals(MARGIN) && row.optDouble("ZDF") > 0 && row.optDouble("RZJME") > 10000000) {
            merge(values, id, row.optDouble("RZJME"), false);
        }
    }

    private static String fund(Map<String, Double> values) throws Exception {
        String url = "https://push2.eastmoney.com/api/qt/clist/get?pn=1&pz=100&po=1&np=1&fltt=2&fid=f62"
                + "&fs=m:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23&fields=f12,f14,f62,f124,f184";
        JSONArray rows = get(url).getJSONObject("data").getJSONArray("diff");
        if (rows.length() != 100) throw new IOException("榜单不完整");
        String date = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String day = Instant.ofEpochSecond(row.getLong("f124")).atOffset(CHINA).toLocalDate().toString();
            if (date == null) date = day;
            if (date.equals(day)) merge(values, stock(row.optString("f12")), row.optDouble("f62"), false);
        }
        return date;
    }

    private static String late(Map<String, Double> values, Map<String, Double> dayChanges) throws Exception {
        // The change feed only has times. Compare a sample of event prices
        // with the day's traded ranges before assigning a closing date.
        Map<String, Double> prices = new LinkedHashMap<>();
        for (int type : new int[]{8193, 8194}) {
            String url = "https://push2ex.eastmoney.com/getAllStockChanges?type=" + type
                    + "&pageindex=0&pagesize=5000&ut=7eea3edcaed734bea9cbfc24409ed989&dpt=wzchanges";
            JSONObject data = get(url).getJSONObject("data");
            JSONArray rows = data.getJSONArray("allstock");
            if (data.getInt("tc") != rows.length()) throw new IOException("异动列表不完整");
            for (int i = 0; i < rows.length(); i++)
                change(rows.getJSONObject(i), type, prices, values, dayChanges);
        }
        if (prices.size() < 8) throw new IOException("无法核对异动日期");
        JSONObject market = new JSONObject(Market.fetch(String.join(",", prices.keySet())));
        JSONArray quotes = market.getJSONArray("quotes");
        String day = null;
        int verified = 0;
        for (int i = 0; i < quotes.length(); i++) {
            JSONObject q = quotes.getJSONObject(i);
            String time = q.getString("time");
            if (Integer.parseInt(time.substring(8)) < 150000) continue;
            Double price = prices.get(q.getString("id"));
            if (price == null || q.getDouble("low") > price || q.getDouble("high") < price) continue;
            if (day == null) day = time.substring(0, 8);
            if (time.startsWith(day)) verified++;
        }
        if (day == null || verified * 20 < prices.size() * 19) throw new IOException("未获得收盘数据");
        return day.substring(0, 4) + "-" + day.substring(4, 6) + "-" + day.substring(6);
    }

    static void change(JSONObject row, int type, Map<String, Double> prices, Map<String, Double> values,
                       Map<String, Double> dayChanges) {
        int time = row.optInt("tm");
        if (row.optInt("t") != type || time < 92500 || time > 150000) return;
        String id = stock(row.optString("c"));
        if (id == null) return;
        String[] fields = row.optString("i").split(",");
        if (fields.length != 4) throw new IllegalArgumentException("未知异动格式");
        double shares = Double.parseDouble(fields[0]);
        double price = Double.parseDouble(fields[1]);
        double amount = Double.parseDouble(fields[3]);
        // One event may aggregate several fills. Its last price need not equal its average.
        if (!(amount > 0) || !(price > 0) || !(shares > 0)
                || Math.abs(amount - price * shares) > amount * 0.05) throw new IllegalArgumentException("金额异常");
        merge(dayChanges, id, type == 8193 ? amount : -amount, true);
        if (time < 143000) return;
        if (prices.size() < 80) prices.put(id, price);
        merge(values, id, type == 8193 ? amount : -amount, true);
    }

    private static String encode(String text) throws IOException {
        return URLEncoder.encode(text, "UTF-8");
    }

    private static JSONObject get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(5000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "InvestDesk/1.0 (Android)");
            if (c.getResponseCode() != 200) throw new IOException("非正常响应");
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (body.size() + n > 1024 * 1024) throw new IOException("事件响应过大");
                    body.write(buffer, 0, n);
                }
                return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }
}
