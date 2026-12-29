package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

public final class FundFlowTest {
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }

    private static JSONObject row(String id, long timestamp, Object net, double amount, double pct) throws Exception {
        return new JSONObject().put("f12", id.substring(2)).put("f13", id.startsWith("sh") ? 1 : 0)
            .put("f124", timestamp).put("f62", net).put("f6", amount).put("f184", pct);
    }

    private static JSONObject parse(JSONArray rows, LocalDate day) throws Exception {
        Set<String> ids = new LinkedHashSet<>(Arrays.asList("sh600428", "sz301261", "sz000001"));
        String msg = new JSONObject().put("rc", 0).put("data", new JSONObject().put("diff", rows)).toString();
        return FundFlow.parse(msg, ids, day);
    }

    public static void main(String[] args) throws Exception {
        LocalDate day = LocalDate.parse("2026-12-29");
        JSONObject sh = row("sh600428", 1798531900, -25395399, 568757371.0, -4.47);
        JSONObject sz = row("sz301261", 1798529679, 28513324, 821976378.7, 3.47);
        JSONArray sample = new JSONArray().put(sh).put(sz).put(row("sz000001", 1798529661, 0, 1000, 0));
        JSONObject data = parse(sample, day);
        check(data.length() == 3 && data.getDouble("sh600428") == -25395399 &&
            data.getDouble("sz301261") == 28513324 && data.getDouble("sz000001") == 0, "yuan inflow/outflow and zero");
        check(parse(sample, day.plusDays(1)).length() == 0, "no stale data");
        check(parse(sample, day.minusDays(1)).length() == 0, "no future data");
        check(parse(sample.put(sh), day).length() == 2, "duplicate rejected");
        for (JSONObject invalid : new JSONObject[]{
                row("sz301261", 1798529679, "-", 100, 2),
                row("sz301261", 1798529679, "Infinity", 100, 2),
                row("sz301261", 1798529679, 100, 10, 1000),
                row("sz301261", 1798529679, 2, 100, -2),
                row("sz301261", 1798529679, 0, 0, 0),
                row("sz301261", 1798529679, null, 100, 2),
                row("sz301261", 1798529679000L, 2, 100, 2),
                row("sz301261", 1798529679-86400L, 2, 100, 2),
                row("sh301261", 1798529679, 2, 100, 2),
                row("sh600519", 1798529679, 2, 100, 2)}) {
            JSONObject partial = parse(new JSONArray().put(sh).put(invalid), day);
            check(partial.length() == 1 && partial.has("sh600428"), "omit invalid member only");
        }
        for (String invalid : new String[]{null, "", "sh000001", "sh600428,sh600428", "sz301261&x=y", "sh600428,"})
            check(FundFlow.load(invalid, day.toString()).equals("{}"), "invalid IDs");
        check(FundFlow.load("sh600428", "2026-02-29").equals("{}"), "bad date");
        System.out.println("FundFlow deterministic checks passed");
        if (args.length == 0) return;
        Set<String> ids = new LinkedHashSet<>(Arrays.asList("sh600428", "sz301261", "sz300953", "sh600519", "sz000001"));
        JSONObject dir = new JSONObject(new String(Files.readAllBytes(Paths.get(args[1])), "UTF-8"));
        JSONArray keys = dir.getJSONObject("stocks").names();
        for (int i = 0; i < keys.length() && ids.size() < 50; i++) ids.add(keys.getString(i));
        check(FundFlow.load(String.join(",", ids) + ",sz000003", args[0]).equals("{}"), "oversized list");
        long t = System.nanoTime();
        JSONObject result = new JSONObject(FundFlow.load(String.join(",", ids), args[0]));
        JSONObject live = result.getJSONObject("data");
        System.out.println("Live " + result.getString("date") + " " + live.length() + "/50 in "
            + (System.nanoTime() - t)/1000000 + "ms, sh600428=" + live.opt("sh600428")
            + " sz301261=" + live.opt("sz301261") + " sz300953=" + live.opt("sz300953"));
        check(result.getString("date").equals(args[0]) && live.length() > 0, "same-day data");
    }
}
