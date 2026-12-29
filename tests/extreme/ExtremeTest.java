package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

public class ExtremeTest {
    public static void main(String[] args) throws Exception {
        String date = "2026-12-29";
        JSONObject sh = new JSONObject("{'SECURITY_CODE':'600036','SECUCODE':'600036.SH',"
                + "'MAX_TRADE_DATE':'2026-12-29','NOW_NEWHIGH':1,'NEW_PRICE':44.75}");
        JSONObject bj = new JSONObject(sh.toString()).put("SECUCODE","920001.BJ").put("SECURITY_CODE","920001");
        Set<String> ids = new HashSet<>();
        String day = Extreme.collect(new JSONArray().put(sh).put(bj), "NOW_NEWHIGH", ids, null);
        if (!date.equals(day) || ids.size()!=1 || !ids.contains("sh600036")) throw new AssertionError("selection");
        try {
            Extreme.collect(new JSONArray().put(sh), "NOW_NEWHIGH", new HashSet<>(), "2026-12-28");
            throw new AssertionError("cross-day data accepted");
        } catch (IOException expected) { }
        try {
            Extreme.collect(new JSONArray().put(sh).put(sh), "NOW_NEWHIGH", new HashSet<>(), null);
            throw new AssertionError("duplicate data accepted");
        } catch (IOException expected) { }
        System.out.println("Extreme parser checks passed");
        if (args.length==0) return;
        JSONObject result = new JSONObject(Extreme.load());
        JSONObject stocks = new JSONObject(new String(Files.readAllBytes(Paths.get(args[0])),StandardCharsets.UTF_8))
                .getJSONObject("stocks");
        for (String key : new String[]{"high","low"}) {
            JSONArray rows=result.getJSONArray(key);
            for(int i=0;i<rows.length();i++) if(!stocks.has(rows.getString(i))) throw new AssertionError("unlisted ticker");
            System.out.println(result.getString("date")+" "+key+" "+rows.length());
        }
        if (args.length==2) Files.write(Paths.get(args[1]),result.toString().getBytes(StandardCharsets.UTF_8));
    }
}
