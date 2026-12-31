package cn.investdesk.mobile;

import java.time.*;
import org.json.*;

public class BriefNewsTest {
    static final String ID="sh600001", D="2026-12-30", URL="https://data.eastmoney.com/notices/detail/600001/AN202612291000000001.html";
    static final LocalDate DAY=LocalDate.parse(D);
    static final LocalDateTime NOW=DAY.atTime(13,50);
    static int n;
    static void ok(boolean b){if(!b)throw new AssertionError("case "+(n+1));n++;}
    interface Action {void run() throws Exception;}
    static void reject(Action a) throws Exception {
        try {a.run();} catch(Exception e){n++;return;}
        throw new AssertionError("expected rejection "+(n+1));
    }
    static JSONObject input() throws Exception {
        return new JSONObject("{date:'2026-12-30',checks:[{id:'sh600001',confirmed:true,events:[]}]}");
    }
    static JSONObject event(String title) throws Exception {
        return new JSONObject().put("title",title).put("url",URL).put("published","2026-12-29 21:10:00");
    }
    static JSONObject automatic(String title) throws Exception {
        JSONObject item=event(title).put("provider","东方财富公告索引").put("id",ID)
                .put("received",D+" 13:40:01").put("verified",D+" 13:41:00");
        return new JSONObject().put("events",new JSONArray().put(item)).put("date",D)
                .put("through",D+" 13:41:00").put("unknown",new JSONArray()).put("bulletins",new JSONArray());
    }
    static JSONObject result(JSONObject a,JSONObject b) throws Exception {
        BriefNews.activate(a,b,NOW);
        return BriefNews.check(ID,"样本公司",DAY,"专用设备");
    }
    public static void main(String[] args) throws Exception {
        ok(BriefNews.allowed(URL));
        ok(!BriefNews.allowed(URL+"?external=1"));
        ok(!BriefNews.allowed(URL.replace("https:","http:")));
        ok(!result(null,null).getBoolean("verified"));
        JSONObject personal=BriefNews.manual(input(),null,NOW);
        ok(result(null,personal).getBoolean("verified"));
        ok(!BriefNews.check("sz000001","他股",DAY).getBoolean("verified"));
        ok(!BriefNews.check(ID,"样本公司",DAY.plusDays(1)).getBoolean("verified"));
        reject(()->BriefNews.manual(input(),null,DAY.atTime(14,0)));
        reject(()->BriefNews.manual(input().put("date","2026-12-29"),null,NOW));
        reject(()->BriefNews.manual(input().put("received","13:22:00"),null,NOW));
        JSONObject bad=input();
        bad.getJSONArray("checks").getJSONObject(0).put("confirmed",false);
        reject(()->BriefNews.manual(bad,null,NOW));
        JSONObject doc=input(), risk=event("被立案调查");
        doc.getJSONArray("checks").getJSONObject(0).getJSONArray("events").put(risk);
        JSONObject prior=BriefNews.manual(doc,null,NOW);
        ok(result(null,BriefNews.manual(input(),prior,NOW)).getBoolean("veto"));
        reject(()->BriefNews.manual(doc.put("verified",true),null,NOW));
        doc.remove("verified");
        risk.put("url",URL.replace("600001","600002"));
        reject(()->BriefNews.manual(doc,null,NOW));
        risk.put("url",URL).put("published",D+" 13:58:00");
        reject(()->BriefNews.manual(doc,null,NOW));
        ok(result(automatic("立案调查公告"),personal).getBoolean("veto"));
        ok(!result(automatic("年度业绩预告"),null).getBoolean("verified"));
        ok(result(automatic("年度业绩预告：预计亏损"),null).getBoolean("veto"));
        ok(result(automatic("减持公告"),null).getInt("delta")==-5);
        ok(result(automatic("重大合同终止"),null).getInt("delta")<0);
        ok(result(automatic("业绩预增更正公告"),null).getInt("delta")==0);
        JSONObject a=automatic("业绩预增公告");
        a.getJSONArray("events").put(a.getJSONArray("events").getJSONObject(0));
        JSONObject p=result(a,null);
        ok(p.getInt("delta")==3 && p.getJSONArray("sources").length()==1);
        JSONObject conflicting=input();
        JSONArray copies=conflicting.getJSONArray("checks").getJSONObject(0).getJSONArray("events");
        copies.put(event("股东减持公告"));
        ok(!result(a,BriefNews.manual(conflicting,null,NOW)).getBoolean("verified"));
        copies.put(0,event("业绩预增公告"));
        JSONObject same=result(a,BriefNews.manual(conflicting,null,NOW));
        ok(same.getBoolean("verified") && same.getInt("delta")==3 && same.getJSONArray("sources").length()==1);
        copies.put(0,event("业绩预增公告").put("published","2026-12-29 21:11:00"));
        ok(!result(a,BriefNews.manual(conflicting,null,NOW)).getBoolean("verified"));
        copies.put(0,event("业绩预增15%"));
        ok(!result(automatic("业绩预增1.5%"),BriefNews.manual(conflicting,null,NOW)).getBoolean("verified"));
        copies.put(0,event("被立案调查"));
        ok(result(a,BriefNews.manual(conflicting,null,NOW)).getBoolean("veto"));
        ok(!result(automatic(" NULL "),null).getBoolean("verified"));
        // Old optString caches may contain a stringified JSON value.
        ok(!result(automatic(new JSONObject().put("title","业绩预增").toString()),null).getBoolean("verified"));
        ok(!result(automatic(new JSONArray().put("业绩预增").toString()),null).getBoolean("verified"));
        JSONObject rss=event("全国规模以上工业利润增长").put("provider","国家统计局")
                .put("url","https://www.stats.gov.cn/sj/zxfb/202612/t20261229_12345.html")
                .put("received",D+" 13:40:01").put("verified",D+" 13:41:00");
        a.getJSONArray("bulletins").put(rss);
        ok(result(a,null).getInt("delta")==3);
        rss.put("title","专用设备行业利润同比增长");
        ok(result(a,null).getInt("delta")==4);
        rss.put("verified",D+" 14:00:01");
        ok(result(a,null).getInt("delta")==3);
        a.getJSONArray("unknown").put(ID);
        ok(!result(a,personal).getBoolean("verified"));
        reject(()->result(automatic("样本").put("through",D+" 14:00:01"),null));
        JSONObject late=automatic("业绩预增");
        late.getJSONArray("events").getJSONObject(0).put("received",D+" 14:01:01");
        ok(!result(late,null).getBoolean("verified"));
        LocalDateTime began=DAY.atTime(14,22,0,123456789), checked=DAY.atTime(14,22,12);
        JSONObject live=automatic("业绩预增公告").put("through",D+" 14:22:10");
        JSONObject row=live.getJSONArray("events").getJSONObject(0);
        row.put("published",D+" 14:15:00").put("received",D+" 14:22:04").put("verified",D+" 14:22:10");
        reject(()->BriefNews.activate(live,null,checked));
        BriefNews.activate(automatic("减持公告"),null,checked);
        BriefNews.Batch run=BriefNews.supplement(live,null,began,checked);
        ok(run.through.equals(DAY.atTime(14,22,10)) && run.check(ID,"样本公司",DAY,"").getInt("delta")==3);
        ok(BriefNews.check(ID,"样本公司",DAY).getInt("delta")==-5);
        ok(!run.check(ID,"样本公司",DAY.plusDays(1),"").getBoolean("verified"));
        reject(()->BriefNews.supplement(live,null,DAY.atTime(14,9,59),checked));
        reject(()->BriefNews.supplement(live,null,began,DAY.plusDays(1).atStartOfDay()));
        reject(()->BriefNews.supplement(live,null,began,DAY.atTime(14,22,9)));
        reject(()->BriefNews.supplement(automatic("原公告"),null,began,checked));
        reject(()->BriefNews.supplement(null,personal,began,checked));
        row.put("published",D+" 14:22:11");
        ok(!BriefNews.supplement(live,null,began,checked).check(ID,"样本公司",DAY,"").getBoolean("verified"));
        row.put("published",D+" 14:15:00");
        ok(BriefNews.supplement(live,null,DAY.atTime(14,10),checked).check(ID,"样本公司",DAY,"").getBoolean("verified"));
        JSONObject quiet=new JSONObject().put("individual",ID).put("date",D).put("checkedRows",10)
                .put("through",D+" 14:22:10").put("events",new JSONArray()).put("unknown",new JSONArray());
        JSONObject base=automatic("普通公告").put("events",new JSONArray()).put("through",D+" 14:22:01");
        BriefNews.Batch fresh=BriefNews.supplement(base,null,began,checked);
        ok(!fresh.check(ID,"样本公司",DAY,"").getBoolean("verified"));
        reject(()->fresh.attach("sz000001",quiet,began,checked));
        reject(()->fresh.attach(ID,quiet,began,checked.minusSeconds(3)));
        reject(()->fresh.attach(ID,quiet,checked,checked));
        reject(()->fresh.attach(ID,quiet.put("checkedRows",0),began,checked));
        reject(()->fresh.attach(ID,quiet.put("checkedRows",101),began,checked));
        fresh.attach(ID,quiet.put("checkedRows",10),began,checked);
        JSONObject neutral=fresh.check(ID,"样本公司",DAY,"");
        ok(neutral.getBoolean("verified")&&!neutral.getBoolean("veto")&&neutral.getInt("delta")==0
                && neutral.getJSONArray("sources").getJSONObject(0).getBoolean("none"));
        ok(!fresh.check("sz000001","另一公司",DAY,"").getBoolean("verified"));
        // The regular scan cannot borrow a post-cutoff individual check.
        JSONObject early=automatic("普通公告").put("events",new JSONArray())
                .put("individualChecks",new JSONArray().put(quiet));
        ok(!result(early,null).getBoolean("verified"));
        quiet.put("through",D+" 13:40:59");
        ok(result(early,null).getInt("delta")==0);
        ok(result(automatic("被立案调查").put("individualChecks",new JSONArray().put(quiet)),null).getBoolean("veto"));
        ok(result(automatic("重大事项进展").put("individualChecks",new JSONArray().put(quiet)),null).getBoolean("blocked"));
        System.out.println("Brief news checks passed: "+n);
    }
}
