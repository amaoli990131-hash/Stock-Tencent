package cn.investdesk.mobile;

import java.io.*;
import java.time.*;
import java.util.*;
import org.json.*;

public final class BriefStoreTest {
    static final LocalDate START = LocalDate.parse("2026-12-14");
    static final LocalDate END = LocalDate.parse("2026-12-23");
    static final LocalDateTime NOW = END.atTime(15, 5);
    static final List<String> DAYS = BriefReview.dates(START);

    static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }
    static JSONObject bars() throws Exception {
        JSONObject bars = new JSONObject();
        // T0 traded down to 8 before the selection. T+1 is a 2:1 split.
        bars.put(DAYS.get(0),new JSONArray("[10,12,8,10]"));
        for (int i = 1; i <= 7; i++) bars.put(DAYS.get(i),new JSONArray(i == 7 ?
                "[5.15,5.2,4.9,5]" : "[5,5.1,4.7,5]"));
        return bars;
    }
    static JSONObject issue(JSONObject bars) throws Exception {
        JSONObject pick = new JSONObject("{id:'sh600000',name:'示例',board:'沪市主板',price:10,quoteTime:'14:00:15',"
                + "score:80,reason:'示例理由',risk:'示例风险',low:8,high:12,sources:[{title:'公告',url:'https://example.com/'}]}");
        pick.put("review",BriefReview.calculate(10,DAYS,END,bars));
        return new JSONObject("{date:'2026-12-14',completed:'14:00:30',mode:'trial',rule:'v1',status:'published',"
                + "total:5000,valid:4900,eligible:1,excluded:1,reason:'完成'}").put("picks",new JSONArray().put(pick));
    }
    static byte[] encode(JSONObject... rows) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BriefArchive.write(out,new JSONArray(Arrays.asList(rows)),NOW);
        return out.toByteArray();
    }
    static void reject(byte[] bytes) throws Exception {
        try { BriefArchive.read(new ByteArrayInputStream(bytes),NOW); }
        catch (IOException expected) { return; }
        throw new AssertionError("accepted malformed backup");
    }
    public static void main(String[] args) throws Exception {
        check(DAYS.size() == 8 && DAYS.get(7).equals(END.toString()),"exchange date window");
        check(BriefReview.lastClose(END.atTime(14,59)).equals(END.minusDays(1)),"intraday");
        check(BriefReview.lastClose(NOW).equals(END),"completed close");
        LocalDate lastKnown = LocalDate.parse("2027-12-31");
        check(BriefReview.dates(lastKnown).size()==1, "unknown year stops the calendar");
        check("pending".equals(BriefReview.calculate(10,BriefReview.dates(lastKnown),
                BriefReview.lastClose(LocalDateTime.parse("2028-02-01T15:05")),new JSONObject()).getString("status")),
                "missing future sessions remain unverified");
        check(!BriefStore.beforeDeadline(START, START.atTime(13,59)) &&
                BriefStore.beforeDeadline(START, START.atTime(14,0)) &&
                BriefStore.beforeDeadline(START,START.atTime(14,9,59)) &&
                !BriefStore.beforeDeadline(START,START.atTime(14,10)), "cutoff");
        JSONObject r = BriefReview.calculate(10,DAYS,END,bars());
        check(r.getString("status").equals("done") && r.getDouble("low")==-6
                && r.getDouble("high")==4 && r.getDouble("close")==3,"split, no T0 leakage");
        JSONObject missing = bars();
        missing.remove(DAYS.get(2));
        check(BriefReview.calculate(10,DAYS,END,missing).getString("status").equals("pending"),"gap");
        JSONObject day = new JSONObject();
        JSONObject quote = new JSONObject("{time:'20261223145959',price:5,prev:5,low:4,high:6}");
        BriefReview.collect(day,null,quote,DAYS,END,END);
        check(day.length()==0, "reject 14:59 quote");
        BriefReview.collect(day,null,quote.put("time","20261223150000"),DAYS,END,END);
        check(day.length()==1,"valid close");
        JSONObject a = issue(missing), b = issue(bars());
        JSONObject track = issue(bars());
        track.getJSONArray("picks").getJSONObject(0).put("review",
                BriefReview.calculate(10,DAYS,START,new JSONObject()));
        JSONArray issues = new JSONArray().put(a).put(b).put(track)
                .put(new JSONObject("{status:'empty'}")).put(new JSONObject("{status:'missed'}"));
        JSONObject summary = BriefReview.summary(issues);
        check(summary.getInt("done")==1 && summary.getInt("tracking")==1 && summary.getInt("pending")==1
                && summary.getInt("up")==1 && summary.getDouble("worst")==-6 && summary.getDouble("avg")==3
                && summary.getInt("validDays")==4, "only finished stocks");
        check(BriefReview.summary(new JSONArray()).isNull("avg"),"absent sample");
        check(BriefReview.merge(a,b,END) && !BriefReview.merge(a,b,END)
                && !BriefReview.merge(a,track,END),"idempotent merge");
        JSONObject conflict = issue(missing);
        conflict.getJSONArray("picks").getJSONObject(0).put("price",15);
        check(!BriefReview.merge(conflict,b,END),"conflicting selection");
        byte[] bytes = encode(b);
        BriefArchive file = BriefArchive.read(new ByteArrayInputStream(bytes),NOW);
        check(file.from.equals(START.toString()) && file.to.equals(file.from) && file.entries.size()==1,"readback");
        reject(Arrays.copyOf(bytes,bytes.length-2));
        reject(Arrays.copyOf(bytes,bytes.length+1));
        bytes[bytes.length-10] ^= 1;
        reject(bytes);
        reject(encode(b,b));
        reject(encode(issue(bars()).put("status","missed")));
        reject(encode(issue(bars()).put("demo",true)));
        reject(encode(issue(bars()).put("eligible",0)));
        reject(encode(issue(bars()).put("total",-1)));
        reject(encode(issue(bars()).put("completed","14:10:00")));
        JSONObject expired = issue(bars());
        BriefStore.expire(expired);
        check(expired.getJSONArray("picks").length()==0 && "timeout".equals(expired.getString("status")),"hide late picks");
        System.out.println("Brief archive, cutoff, restore merge, seven-session review and totals checks passed.");
    }
}
