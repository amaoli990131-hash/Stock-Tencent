package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Standalone JVM checks. Run tests/market/test.ps1, optionally passing -Live. */
public final class MarketTest {
    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static String tx(String[] fields) {
        return "v_sh600519=\"" + String.join("~", fields) + "\";\n";
    }

    private static void offline() throws Exception {
        Set<String> requested = Collections.singleton("sh600519");
        String[] f = new String[58];
        Arrays.fill(f, "");
        f[1] = "测试"; f[2] = "600519"; f[3] = "101.25"; f[4] = "100"; f[5] = "99";
        f[30] = "20261229100235"; f[32] = "1.25"; f[33] = "102"; f[34] = "98";
        f[37] = "1235"; f[38] = "1.2"; f[39] = "-"; f[45] = "123"; f[57] = "1234.5678";
        JSONArray quotes = Market.parseTencent(tx(f) + tx(f) + tx(f).replace("sh600519", "sz000001"), requested);
        check(quotes.length() == 1, "ignore unsolicited codes and duplicates");
        JSONObject q = quotes.getJSONObject(0);
        check(q.getDouble("amount") == 12345678 && q.getDouble("turnover") == 1.2, "amount and turnover units");
        check(q.getDouble("cap") == 123 && q.isNull("pe") && q.isNull("pb"), "missing valuation");
        f[30] = "20260230100300";
        check(Market.parseTencent(tx(f), requested).length() == 0, "reject invalid date");
        f[30] = "20260228100300"; f[5] = "0";
        check(Market.parseTencent(tx(f), requested).length() == 0, "reject suspension");
        f[5] = "99"; f[32] = "10";
        check(Market.parseTencent(tx(f), requested).length() == 0, "reject inconsistent change");
        f[32] = "1.25"; f[57] = "0"; f[37] = "0";
        check(Market.parseTencent(tx(f), requested).length() == 0, "reject zero trade");
        f[5] = "0"; f[6] = "0";
        check(Market.tencentRows(tx(f) + tx(f), requested).size() == 1, "count no-trade response once");
        check(Market.parseTencent(tx(f), requested).length() == 0, "keep no-trade response out of picks");
        check(new JSONObject(Market.scan("sh000001")).getInt("received") == 0, "no indices in market scan");
        check(new JSONObject(Market.scan("sh600519,sh600519")).getInt("received") == 0, "reject duplicate input");

        String east = "{'data':{'diff':[{'f12':'600519','f13':1,'f14':'测试','f2':101.25,"
                + "'f18':100,'f17':99,'f15':102,'f16':98,'f6':12345678,'f20':12300000000,"
                + "'f124':1798509316,'f115':11.5,'f23':2.5}]}}";
        q = Market.parseEast(east, requested).getJSONObject(0);
        check(q.getString("time").equals("20261229095516") && q.getDouble("pct") == 1.25, "CST and percentage");
        check(q.getDouble("amount") == 12345678 && q.getDouble("cap") == 123, "backup units");
        check(q.getDouble("pe") == 11.5 && q.getDouble("pb") == 2.5 && q.isNull("turnover"), "backup valuation");
        String txBars = "{'data':{'sh510300':{'qfqday':[['2026-12-28',4,4,4,4,11],"
                + "['2026-12-29',3.98,3.98,3.99,3.97,200]],'qt':{'sh510300':"
                + "{'2':'510300','3':'3.976','5':'3.977','30':'20261229100235','33':'3.993','34':'3.974'}}}}}";
        JSONObject data = new JSONObject(txBars);
        JSONObject nested = data.getJSONObject("data").getJSONObject("sh510300").getJSONObject("qt");
        JSONObject byIndex = nested.getJSONObject("sh510300");
        JSONArray last = new JSONArray();
        for (int i = 0; i <= 34; i++) last.put(byIndex.optString("" + i));
        nested.put("sh510300", last);
        JSONArray bars = Market.parseTencentBars(data.toString(), "sh510300");
        check(bars.length() == 2 && bars.getJSONArray(1).getDouble(2) == 3.976, "3 decimal ETF prices");
        String eastBars = "{'data':{'market':1,'code':'600519','klines':['2026-12-28,10,11,12,9,100',"
                + "'2026-12-28,10,11,12,9,100','2026-12-29,12,11,10,9,200','2026-12-30,1,2,3,1,300']}}";
        check(Market.parseEastBars(eastBars, "sh600519").length() == 2, "valid sorted bars only");
        check(Market.parseEastBars(eastBars, "sh600000").length() == 0, "reject wrong stock");
        check(new JSONObject(Market.fetch("sh600519,")).getJSONArray("quotes").length() == 0, "reject trailing comma");
        check(new JSONObject(Market.financial("sh000001")).getJSONArray("reports").length() == 0, "reject index");
        check(new JSONObject(Market.history("sh600519?x")).getJSONArray("bars").length() == 0, "reject URL fragments");
        System.out.println("Market parser and validation checks passed.");
    }

    private static void live() throws Exception {
        String ids = "sh600519,sz000001,sh000001,sz399001,sh510300,sz159915";
        JSONObject data = new JSONObject(Market.fetch(ids));
        JSONArray quotes = data.getJSONArray("quotes");
        check(quotes.length() == 6, "expected six live samples (requires available trading data)");
        System.out.println(data.getString("source") + " " + quotes.getJSONObject(0).getString("time"));
        for (String id : ids.split(",")) {
            JSONArray bars = new JSONObject(Market.history(id)).getJSONArray("bars");
            check(bars.length() == 120, id + " history count");
            if (id.equals("sh600519") || id.equals("sz000001")) {
                JSONArray reports = new JSONObject(Market.financial(id)).getJSONArray("reports");
                check(reports.length() == 5 && reports.getJSONObject(0).has("REPORTDATE"), id + " reports");
            }
        }
        System.out.println("Network smoke checks passed.");
    }

    private static void scan(String path) throws Exception {
        String ids = new String(Files.readAllBytes(Paths.get(path)), "UTF-8").trim();
        if (ids.startsWith("{")) {
            JSONArray keys = new JSONObject(ids).getJSONObject("stocks").names();
            String[] codes = new String[keys.length()];
            for (int i = 0; i < codes.length; i++) codes[i] = keys.getString(i);
            ids = String.join(",", codes);
        }
        Set<String> pending = new HashSet<>(Arrays.asList(ids.split(",")));
        long start = System.nanoTime();
        JSONObject data = new JSONObject(Market.scan(ids));
        long elapsed = (System.nanoTime() - start) / 1000000;
        JSONArray quotes = data.getJSONArray("quotes");
        check(data.getInt("total") == pending.size() && pending.size() > 400, "full scan must span multiple batches");
        check(data.getInt("received") == pending.size(), "market source did not return full list");
        check(quotes.length() > 0, "no active quotes");
        for (int i = 0; i < quotes.length(); i++) {
            JSONObject q = quotes.getJSONObject(i);
            check(pending.remove(q.getString("id")), "unexpected or duplicate ID");
            check(q.getDouble("amount") > 0 && q.getDouble("price") > 0, "invalid trade");
        }
        System.out.println("Full scan: " + data.getInt("received") + " received, "
                + quotes.length() + " active, " + elapsed + " ms");
    }

    public static void main(String[] args) throws Exception {
        offline();
        if (args.length > 0 && args[0].equals("--live")) {
            live();
            if (args.length == 2) scan(args[1]);
        }
    }
}
