package cn.investdesk.mobile;

import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.*;

public class FactorsTest {
    static void check(boolean good, String reason) {
        if (!good) throw new AssertionError(reason);
    }
    public static void main(String[] args) throws Exception {
        check(Factors.period(LocalDate.parse("2027-01-01")).toString().equals("2026-09-30"), "January");
        check(Factors.period(LocalDate.parse("2027-05-01")).toString().equals("2027-03-31"), "May");
        check(Factors.period(LocalDate.parse("2027-09-01")).toString().equals("2027-06-30"), "September");
        JSONObject input = new JSONObject("{'BASIC_EPS':2,'MGJYXJJE':3,'PUBLISHNAME':'测试','YSTZ':0}");
        JSONObject example = Factors.metrics(input);
        check(example.getDouble("cash")==1.5 && example.getDouble("rev")==0 && !example.has("gross"), "quality");
        input.put("BASIC_EPS", 0);
        check(!Factors.metrics(input).has("cash"), "zero earnings");
        JSONObject dividend = new JSONObject();
        Factors.dividend(dividend, new JSONObject("{'PRETAX_BONUS_RMB':10,'EX_DIVIDEND_DATE':'2026-06-04'}"));
        Factors.dividend(dividend, new JSONObject("{'PRETAX_BONUS_RMB':5,'EX_DIVIDEND_DATE':'2026-01-12'}"));
        check(dividend.getDouble("dividendTTM")==1.5 && dividend.getDouble("dividend")==1, "dividends");
        List<Map<String, JSONObject>> tables = new ArrayList<>();
        for (double n : new double[]{100, 22, 120, 17, 80, 12})
            tables.add(Collections.singletonMap("stock", new JSONObject().put("num", n)));
        check(Factors.rolling(tables, 0, "stock", "num") == 140, "TTM revenue");
        check(Factors.rolling(tables, 1, "stock", "num") == 27, "TTM cash flow");
        check(Double.isNaN(Factors.rolling(tables, 0, "other", "num")), "no missing data imputation");
        System.out.println("Factor tests passed");
        if (args.length < 1) return;
        long start=System.currentTimeMillis();
        JSONObject result = new JSONObject(Factors.load());
        System.out.println("Downloaded in " + (System.currentTimeMillis()-start) + "ms");
        JSONObject data = result.getJSONObject("data");
        JSONObject listed = new JSONObject(new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8))
                .getJSONObject("stocks");
        Map<String,Integer> counts = new TreeMap<>();
        for (Iterator<?> it=data.keys();it.hasNext();) {
            String id = it.next().toString();
            if (!listed.has(id)) { it.remove(); continue; }
            for (Iterator<?> fields = data.getJSONObject(id).keys();fields.hasNext();)
                counts.merge(fields.next().toString(),1,Integer::sum);
        }
        System.out.println(result.getString("date") + " " + data.length() + " of " + listed.length() + " stocks");
        System.out.println(counts);
        System.out.println(data.getJSONObject("sh600519"));
        System.out.println(data.getJSONObject("sz000001"));
        check(data.length() > 4900 && counts.get("salesTTM") > 4400 && counts.get("flowTTM") > 4400, "insufficient data");
        if (args.length == 2) Files.write(Paths.get(args[1]), result.toString().getBytes(StandardCharsets.UTF_8));
    }
}
