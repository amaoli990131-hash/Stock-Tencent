package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;

public final class DailyTest {
    private static void check(boolean expected, String why) {
        if (!expected) throw new AssertionError(why);
    }

    private static void offline() throws Exception {
        Map<String, String> names = new HashMap<>();
        for (String id : Arrays.asList("sh600519", "sz000001", "sh688981", "sz300750", "sz302132",
                "sz000006", "sz000002", "sh600001")) names.put("cn_" + id.substring(2), id);
        LocalDate base = LocalDate.of(2026, 12, 24), end = LocalDate.of(2026, 12, 28);
        String input = "[{'code':'cn_600519','status':0,'hq':["
                + "['2026-12-24',10,10,0,'0%',10,10,220],"
                + "['2026-12-25',8.10,8.23,'+0.23','2.9%',8,8.25,'345'],"
                + "['2026-12-28',8.21,8.20,'-0.03','-0.4%',8.19,8.30,'333']]},"
                + "{'code':'cn_000001','status':0,'hq':[['2026-12-23',2,2,0,0,2,2,23]]},"
                + "{'code':'cn_688981','status':0,'hq':[['2026-12-25',0,0,0,0,0,0,0]]},"
                + "{'code':'cn_300750','status':0,'hq':[['2026-12-27',2,1,0,0,2,1,22]]},"
                + "{'code':'cn_302132','status':3,'hq':[]},"
                + "{'code':'cn_000006','status':0,'hq':[]},"
                + "{'code':'cn_000006','status':0,'hq':[]},"
                + "{'code':'cn_000002','status':0,'hq':[['2026-12-29',1,1,0,0,1,1,5]]},"
                + "{'code':'cn_900001','status':0,'hq':[]}]";
        JSONObject result = new JSONObject(Daily.parse(input, names, base, end));
        check(result.getInt("received") == 3, "only valid, unique, requested symbols counted");
        JSONObject data = result.getJSONObject("data");
        JSONArray bars = data.getJSONArray("sh600519");
        check(bars.length() == 2, "exclude base, include target");
        JSONArray first = bars.getJSONArray(0);
        check(first.length() == 7 && first.getDouble(3) == 8.25 && first.getDouble(4) == 8
                && first.getDouble(5) == 345, "OHLC and lots");
        check(first.getDouble(6) == 8 && bars.getJSONArray(1).getDouble(6) == 8.23, "ex-date basis");
        check(data.getJSONArray("sz000001").length() == 0 && data.getJSONArray("sh688981").length() == 0,
                "no-trade interval and zero volume");
        check(!data.has("sh600001"), "missing is not a suspension");
        for (String bad : Arrays.asList("sz000001,sz000001", "sh689009", "sh900001", "sh600519&end=0", ""))
            check(new JSONObject(Daily.fill(bad, base.toString(), end.toString())).getInt("received") == 0,
                    "reject bad symbol");
        check(new JSONObject(Daily.fill("sh600519", "2026-02-30", "2026-03-02")).getInt("received") == 0,
                "invalid calendar date");
        check(new JSONObject(Daily.fill("sh600519", "2026-02-28", "2026-02-28")).getInt("received") == 0,
                "empty interval");
        check(new JSONObject(Daily.fill("sh600519", "2000-01-01", "2026-01-01")).getInt("received") == 0,
                "overlong request");
        System.out.println("Daily deterministic checks passed.");
    }

    private static void live(String file) throws Exception {
        JSONObject directory = new JSONObject(new String(Files.readAllBytes(Paths.get(file)),
                StandardCharsets.UTF_8)).getJSONObject("stocks");
        JSONArray names = directory.names();
        for (int size : new int[]{20, 40, 60}) {
            Set<String> ids = new LinkedHashSet<>(Arrays.asList("sh600519", "sh688981", "sz300750", "sz000001"));
            if (size == 60) ids.add("sh600180"); // no trading in this interval
            for (int i = 0; ids.size() < size; i++) ids.add(names.getString(i));
            long start = System.nanoTime();
            JSONObject parsed = new JSONObject(Daily.fill(String.join(",", ids), "2026-12-23", "2026-12-28"));
            System.out.println("received " + parsed.getInt("received") + " of " + size + " in "
                    + ((System.nanoTime() - start) / 1_000_000) + " ms");
            check(parsed.getInt("received") == size, "incomplete listing batch");
            JSONObject data = parsed.getJSONObject("data");
            if (size == 60) check(data.getJSONArray("sh600180").length() == 0, "suspension");
            check(data.getJSONArray("sh600519").length() == 3, "three trading days");
            check(data.getJSONArray("sh688981").getJSONArray(0).getDouble(6) > 0, "reference close");
        }
    }

    public static void main(String[] args) throws Exception {
        offline();
        if (args.length > 0) live(args[0]);
    }
}
