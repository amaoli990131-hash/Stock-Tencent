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
    static JSONObject failed(LocalDate day, String status) throws Exception {
        return new JSONObject("{mode:'trial',completed:'14:10:00',reason:'保留原始说明',picks:[]}")
                .put("status", status).put("date", day.toString());
    }
    static JSONObject supplement(LocalDate day, String time, String quote, JSONObject bars) throws Exception {
        JSONObject value = issue(bars).put("date",day.toString()).put("supplement",true)
                .put("started","14:10:00").put("completed",time).put("attempts",1)
                .put("newsThrough","14:10:00").put("quoteRequested","14:10:00")
                .put("quoteReceived",time).put("quoteBasis",time.compareTo("15:00:00")>=0 ? "close" : "live");
        value.getJSONArray("picks").getJSONObject(0).put("quoteDate",day.toString()).put("quoteTime",quote);
        return value;
    }
    static JSONObject readOne(JSONObject row) throws Exception {
        return BriefArchive.read(new ByteArrayInputStream(encode(row)),NOW).entries.get(0);
    }
    static JSONObject observation() throws Exception {
        return new JSONObject("{id:'sh600000',name:'样例',price:10,quoteTime:'14:00:12',quoteDate:'2026-12-14',"
                + "baseScore:78.5,reason:'初筛依据',risk:'风险',previewReason:'公告未核实',ma20:9.8}");
    }
    static void previewChecks() throws Exception {
        JSONObject report = failed(START,"insufficient").put("quoteReceived","14:00:30");
        JSONArray rows = new JSONArray().put(observation()).put(observation().put("id","sz000001"));
        JSONObject saved = readOne(report.put("preview",rows));
        check(saved.getJSONArray("preview").length() == 2 && saved.getJSONArray("picks").length() == 0
                && BriefStore.canSupplement(saved,START.atTime(14,22)), "observations allow a later supplement");
        JSONObject totals = BriefReview.summary(new JSONArray().put(saved));
        check(totals.getInt("done")==0 && totals.getInt("tracking")==0 && totals.getInt("validDays")==0,
                "observations do not count as selections");
        reject(encode(issue(bars()).put("preview",rows)));
        reject(encode(report.put("preview",rows.put(observation().put("id","sh600001")))));
        reject(encode(report.put("preview",new JSONArray().put(observation()).put(observation()))));
        reject(encode(report.put("preview","invalid")));
        for (String key : new String[]{"review","sources","score"})
            reject(encode(report.put("preview",new JSONArray().put(observation().put(key,1)))));
        for (Object[] invalid : new Object[][]{{"baseScore",-1},{"baseScore",101},{"baseScore","70"},
                {"id","bj600000"},{"price",0},{"quoteDate",END.toString()},{"quoteTime","14:00:31"},
                {"previewReason"," "},{"reason",""},{"risk",""}})
            reject(encode(report.put("preview",new JSONArray().put(observation().put((String)invalid[0],invalid[1])))));
        JSONObject close = supplement(START,"15:22:30","15:00:00",bars()).put("quoteReceived","15:22:10")
                .put("individualThrough","15:22:20").put("original",saved);
        check(readOne(close).getString("individualThrough").equals("15:22:20"),"individual verification clock");
        for (String bad : new String[]{"15:22:09","15:22:31","15:22","invalid"})
            reject(encode(close.put("individualThrough",bad)));
        reject(encode(issue(bars()).put("individualThrough","14:00:20")));
        close.put("individualThrough","15:22:10").put("status","empty").put("picks",new JSONArray()).put("eligible",0);
        JSONObject candidate = observation().put("quoteTime","15:00:00");
        readOne(close.put("preview",new JSONArray().put(candidate)));
        readOne(close.put("individualThrough","15:22:30"));
        candidate.put("quoteTime","14:59:59");
        reject(encode(close));
    }
    static void supplementChecks() throws Exception {
        LocalDateTime at = START.atTime(14,10);
        JSONObject missed = failed(START,"missed");
        check(!BriefStore.canSupplement(null,at.minusSeconds(1)) && BriefStore.canSupplement(null,at)
                && BriefStore.canSupplement(missed,START.atTime(23,59,59)), "same-day supplement window");
        for (String status : new String[]{"missed","timeout","insufficient"}) {
            JSONObject old = failed(START,status);
            check(BriefStore.canSupplement(old,at), "eligible failure " + status);
            JSONObject row = readOne(supplement(START,"14:10:00","14:08:00",bars()).put("original",old));
            check(row.getJSONObject("original").toString().equals(old.toString()),"original failure preserved");
        }
        check(!BriefStore.canSupplement(failed(START,"empty"),at)
                && !BriefStore.canSupplement(issue(bars()),at)
                && !BriefStore.canSupplement(missed,at.plusDays(1))
                && !BriefStore.canSupplement(missed,at.plusDays(1).toLocalDate().atStartOfDay())
                && !BriefStore.canSupplement(null,at.minusDays(1))
                && !BriefStore.canSupplement(null,LocalDateTime.parse("2027-01-01T14:22"))
                && !BriefStore.canSupplement(null,LocalDateTime.parse("2028-01-05T14:22")),"no re-pick or backdating");
        JSONObject saved = readOne(supplement(START,"14:22:30","14:22:11",bars()).put("original",missed));
        check(!BriefStore.canSupplement(saved,at) && saved.getBoolean("supplement"),"supplement immutable");
        JSONObject review = saved.getJSONArray("picks").getJSONObject(0).getJSONObject("review");
        check(review.getDouble("close")==3 && review.getDouble("high")==4 && review.getDouble("low")==-6,
                "review counts T+1 to T+7, no T0 leakage");
        JSONObject after = readOne(supplement(START,"23:59:59","15:00:00",bars()));
        check("close".equals(after.getString("quoteBasis")) && !after.has("original"),"after-hours readback");
        JSONObject empty = readOne(supplement(START,"15:00:00","15:00:00",bars())
                .put("eligible",0).put("picks",new JSONArray()).put("status","empty"));
        JSONObject totals = BriefReview.summary(new JSONArray().put(saved).put(empty).put(missed));
        check(totals.getInt("supplements")==2 && totals.getInt("validDays")==2 && totals.getInt("failedDays")==1
                && totals.getInt("done")==1 && totals.getInt("emptyDays")==1,"count recovery once per day");
        JSONObject incomplete = bars();
        incomplete.remove(DAYS.get(3));
        JSONObject patch = supplement(START,"14:22:30","14:22:11",incomplete).put("original",missed);
        check(!BriefReview.merge(patch,new JSONObject(saved.toString()).put("supplement",false),END)
                && BriefReview.merge(patch,saved,END) && !BriefReview.merge(patch,saved,END)
                && patch.getJSONObject("original").toString().equals(missed.toString()),"supplement review merge");
        reject(encode(supplement(START,"14:22:30","14:20:29",bars())));
        reject(encode(supplement(START,"14:22:30","14:22:31",bars())));
        reject(encode(supplement(START,"14:22:30","14:22:11",bars()).put("quoteReceived","14:22:10")));
        reject(encode(supplement(START,"14:22:30","14:22:11",bars()).put("started","14:09:59")));
        reject(encode(supplement(START,"14:22:30","14:22:11",bars()).put("newsThrough","14:09:59")));
        reject(encode(supplement(START,"14:22:30","14:22:11",bars()).put("newsThrough","14:22:31")));
        reject(encode(supplement(START,"15:00:00","14:59:59",bars())));
        reject(encode(supplement(START,"15:15:00","15:00:00",bars()).put("quoteBasis","live")));
        reject(encode(supplement(START,"15:15:00","15:00:00",bars()).put("supplement",false)));
        reject(encode(supplement(START,"15:15:00","15:00:00",bars()).put("original",issue(bars()))));
        reject(encode(supplement(START,"15:15:00","15:00:00",bars()).put("original",failed(END,"timeout"))));
        reject(encode(supplement(START,"15:15:00","15:00:00",bars()).put("original",
                failed(START,"missed").put("original",missed))));
        reject(encode(supplement(END,"15:15:00","15:00:00",new JSONObject())));
        reject(encode(issue(bars()).put("original",missed)));
        reject(encode(missed.put("supplement",true)));
        after.getJSONArray("picks").getJSONObject(0).put("quoteDate",END.toString());
        reject(encode(after));
    }
    public static void main(String[] args) throws Exception {
        supplementChecks();
        previewChecks();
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
        System.out.println("Brief archive, cutoff, same-day supplement, restore merge, seven-session review and totals checks passed.");
    }
}
