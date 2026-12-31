package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.time.*;
import java.util.*;

/** Fixed-clock, synthetic index pages. Never connects to the real endpoint. */
public final class BriefDisclosureTest {
    static final LocalDate DAY = LocalDate.of(2026,12,30);
    static final Clock CLOCK = clock(DAY.atTime(13,58,15));
    static int checks;
    static Clock clock(LocalDateTime d) {
        return Clock.fixed(d.atZone(BriefCalendar.ZONE).toInstant(),BriefCalendar.ZONE);
    }
    static void check(boolean pass, String label) {
        if (!pass) throw new AssertionError(label);
        checks++;
    }
    static JSONObject code(String code, String market, String type) throws Exception {
        return new JSONObject().put("stock_code",code).put("market_code",market).put("ann_type",type);
    }
    static JSONObject row(int i) throws Exception {
        return new JSONObject().put("art_code","AN20261230"+(1000000000+i)).put("title_ch","虚构公司公告"+i)
                .put("notice_date","2026-12-30 00:00:00").put("display_time","2026-12-29 21:10:03:258")
                .put("codes",new JSONArray().put(code("000811","0","A,SZA")));
    }
    static JSONObject page(int n, int total, JSONArray rows) throws Exception {
        return new JSONObject().put("success",1).put("data",new JSONObject().put("page_size",100)
                .put("page_index",n).put("total_hits",total).put("list",rows));
    }
    static JSONObject one(JSONObject row) throws Exception {
        return page(1,1,new JSONArray().put(row));
    }
    static JSONObject collect(JSONObject item) throws Exception {
        return BriefDisclosure.collect(DAY,n -> one(item),CLOCK);
    }
    static void invalid(BriefDisclosure.Pages pages, String label) throws Exception {
        try { BriefDisclosure.collect(DAY,pages,CLOCK); }
        catch (IOException | JSONException | DateTimeException expected) { checks++; return; }
        throw new AssertionError(label);
    }
    static void rows() throws Exception {
        JSONObject snapshot = collect(row(1));
        JSONArray list = snapshot.getJSONArray("events");
        check(list.length()==1 && snapshot.getJSONArray("unknown").length()==0,"single listing");
        JSONObject event = list.getJSONObject(0);
        check(event.getString("id").equals("sz000811"),"Shenzhen");
        check(event.getString("url").equals("https://data.eastmoney.com/notices/detail/000811/AN202612301000000001.html"),"detail URL");
        check(event.getString("published").equals("2026-12-29 21:10:03"),"display time rather than nominal date");
        check(event.getString("received").equals("2026-12-30 13:58:15") && event.getString("verified").equals(snapshot.getString("through")),"receipt and verification");
        check(collect(row(2).put("notice_date","2026-12-31")).getJSONArray("events").length()==1,"tomorrow nominal");
        check(collect(row(3).put("display_time","2026-12-29 14:00:00:000")).getJSONArray("events").length()==0,"lower bound excluded");
        check(collect(row(4).put("display_time","2026-12-29 14:00:00:001")).getJSONArray("events").length()==1,"millisecond beyond lower bound");
        check(collect(row(5).put("display_time","2026-12-30 13:58:16")).getJSONArray("unknown").length()==1,"future");
        check(collect(row(6).put("display_time","2026-12-30")).getJSONArray("unknown").length()==1,"unknown time");
        check(collect(row(7).put("title_ch","")).getJSONArray("unknown").length()==1,"missing title");
        for (Object bad : new Object[]{42, false, new JSONObject(), new JSONArray(), JSONObject.NULL, " NULL ", "　"}) {
            JSONObject invalidTitle = collect(row(11).put("title_ch",bad).put("title",JSONObject.NULL));
            check(invalidTitle.getJSONArray("events").length()==0 &&
                    invalidTitle.getJSONArray("unknown").getString(0).equals("sz000811"),"no usable title: "+bad);
        }
        JSONObject fallback = collect(row(12).put("title_ch",JSONObject.NULL).put("title","  公司合同公告  "));
        check(fallback.getJSONArray("events").getJSONObject(0).getString("title").equals("公司合同公告"),"text fallback");
        check(collect(row(8).put("display_time","2026-02-30 12:30:00")).getJSONArray("unknown").length()==1,"impossible calendar date");
        check(collect(row(9).put("codes",new JSONArray().put(code("000811","1","A")))).getJSONArray("unknown").length()==1,"market mismatch");
        JSONArray many = new JSONArray().put(code("000001","1","Index")).put(code("399001","0","Index"))
                .put(code("600001","1","A,SHA")).put(code("600001","1","A")).put(code("301698","0","A"))
                .put(code("920001","0","A,BJA"));
        snapshot = collect(row(10).put("codes",many));
        list = snapshot.getJSONArray("events");
        check(list.length()==2 && list.getJSONObject(0).getString("id").equals("sh600001") &&
                list.getJSONObject(1).getString("id").equals("sz301698"),"multi-listing, no index or duplicate");
        check(snapshot.getJSONArray("unknown").length()==0,"index is not Shenzhen A-share");
        JSONArray wa=new JSONArray().put(code("A22350","1","A,WA"));
        check(collect(row(12).put("codes",wa)).getJSONArray("events").length()==0,"ignore WA-only announcements");
        wa.put(code("600001","1","A,SHA"));
        check(collect(row(13).put("codes",wa)).getJSONArray("events").getJSONObject(0).getString("id").equals("sh600001"),
                "retain actual listed owners alongside WA");
        invalid(i -> one(row(14).put("codes",new JSONArray().put(code("A22350","1","A,SHA")))),"malformed listed owner");
        invalid(i -> one(row(1).put("notice_date","2026-12-29")),"previous nominal date");
        invalid(i -> one(row(2).put("notice_date","2027-01-01")),"future nominal date");
        invalid(i -> one(row(3).put("art_code","../external")),"invalid article");
        invalid(i -> one(row(4).put("codes",new JSONArray())),"unknown owner");
        invalid(i -> one(row(5).put("codes",new JSONArray().put(code("123","1","A")))),"unassignable ticker");
        invalid(i -> one(row(1)).put("success",false),"API failure");
        JSONObject after = BriefDisclosure.collect(DAY,i -> one(row(1)),clock(DAY.atTime(14,0,0,1000000)));
        check(after.getString("through").compareTo("2026-12-30 14:00:00")>0,"do not backdate late receipt");
        LocalDate monday = LocalDate.of(2027,1,4);
        JSONObject mondayReport = BriefDisclosure.collect(monday,i -> one(row(1).put("notice_date",monday.toString())
                .put("display_time","2026-12-31 17:00:00")),clock(monday.atTime(13,59)));
        check(mondayReport.getJSONArray("events").length()==1,"previous trading day across holiday");
    }
    static void pages() throws Exception {
        JSONArray first = new JSONArray();
        for (int i=0; i<100; i++) first.put(row(i));
        JSONObject head = page(1,101,first), tail = page(2,101,new JSONArray().put(row(100)));
        List<Integer> requests = new ArrayList<>();
        JSONObject result = BriefDisclosure.collect(DAY,i -> { requests.add(i); return i==1 ? head : tail; },CLOCK);
        check(requests.equals(Arrays.asList(1,2,1)) && result.getJSONArray("events").length()==101,"head recheck");
        int[] seen={0};
        JSONObject r=first.getJSONObject(0);
        result=BriefDisclosure.collect(DAY,i -> {
            if(i==2)return tail;
            r.put("display_time","2026-12-29 21:10:"+(seen[0]++==0?"03:947":"04:049"));
            return head;
        },CLOCK);
        check(result.getJSONArray("events").length()==101,"subsecond rounding in repeated header");
        seen[0]=0;
        invalid(i -> {
            if(i==2)return tail;
            r.put("display_time","2026-12-29 21:10:"+(seen[0]++==0?"03:947":"04:947"));
            return head;
        },"real timestamp change");
        seen[0]=0;
        invalid(i -> {
            if(i==2)return tail;
            r.put("display_time","2026-12-29 14:00:00:"+(seen[0]++==0?"000":"001"));
            return head;
        },"subsecond change must not cross publication cutoff");
        r.put("display_time","2026-12-29 21:10:03:258");
        invalid(i -> i==1 ? head : null,"missing page");
        invalid(i -> i==1 ? head : page(3,101,new JSONArray().put(row(100))),"wrong page number");
        invalid(i -> i==1 ? head : page(2,101,new JSONArray()),"truncated last page");
        invalid(i -> i==1 ? head : page(2,102,new JSONArray().put(row(100)).put(row(101))),"count changed");
        invalid(i -> i==1 ? head : page(2,101,new JSONArray().put(row(2))),"duplicate article");
        invalid(i -> page(1,6001,first),"bounded paging");
        invalid(i -> page(1,0,new JSONArray()),"empty upstream");
        int[] pass = {0};
        invalid(i -> {
            if (i==2) return tail;
            if (pass[0]++>0) first.getJSONObject(0).put("title_ch","changed");
            return head;
        },"first page changed with same total");
    }
    static final LocalDateTime AT=LocalDateTime.of(2026,12,31,15,31);
    static final Clock RECEIVED=clock(AT.plusSeconds(2));
    static JSONObject individual(JSONObject response) throws Exception {
        return BriefDisclosure.individual("sz000811",AT,n -> response,RECEIVED);
    }
    static void invalidIndividual(JSONObject response,String label) throws Exception {
        try { individual(response); }
        catch (IOException | JSONException | DateTimeException expected) { checks++; return; }
        throw new AssertionError(label);
    }
    static void individualRows() throws Exception {
        JSONObject result=individual(one(row(1)));
        check(result.getString("individual").equals("sz000811") && result.getInt("checkedRows")==1 &&
                result.getString("through").equals("2026-12-31 15:31:02") &&
                result.getJSONArray("events").length()==0 && result.getJSONArray("unknown").length()==0,
                "quiet issuer verified via a matching historical entry at actual query time");
        JSONObject inv=row(5).put("codes",new JSONArray().put(code("000811","0","INV")));
        JSONArray batch=new JSONArray().put(row(1)).put(inv)
                .put(row(2).put("display_time","2026-12-30 14:00:00:000"))
                .put(row(3).put("display_time","2026-12-30 19:42:39:348"))
                .put(row(4).put("display_time","2026-12-31 15:29:00").put("notice_date","2027-01-04"));
        result=individual(page(1,5,batch));
        JSONArray events=result.getJSONArray("events");
        check(events.length()==2 && result.getInt("checkedRows")==5,
                "exclude history and exact cutoff, include previous evening and next nominal trading date");
        check(events.getJSONObject(0).getString("published").equals("2026-12-30 19:42:39") &&
                events.getJSONObject(1).getString("verified").equals(result.getString("through")),
                "same-day receipt and actual display times");
        JSONObject joint=row(6).put("display_time","2026-12-31 13:00:42")
                .put("codes",new JSONArray().put(code("600001","1","A")).put(code("000811","0","A")));
        events=individual(one(joint)).getJSONArray("events");
        check(events.length()==1 && events.getJSONObject(0).getString("id").equals("sz000811"),
                "individual query cannot attest a second owner");
        invalidIndividual(page(1,0,new JSONArray()),"absence of all history is unverified");
        invalidIndividual(one(inv),"INV alone cannot verify the issuer");
        invalidIndividual(one(row(1).put("codes",new JSONArray().put(code("000811","1","A")))),"other exchange");
        invalidIndividual(one(row(1).put("codes",new JSONArray().put(code("000811","0","Index")))),"index alias");
        JSONObject wrong=row(2).put("codes",new JSONArray().put(code("000812","0","A")));
        invalidIndividual(page(1,2,new JSONArray().put(row(1)).put(wrong)),"mixed history");
        invalidIndividual(one(row(1).put("display_time","2026-12-31 15:31:02:001")),"future timestamp");
        invalidIndividual(one(row(1).put("display_time","invalid")),"unknown display time");
        invalidIndividual(one(row(1).put("notice_date","2027-01-05")),"outside nominal range");
        invalidIndividual(one(row(1).put("notice_date","2026-10-31")),"stale response");
        invalidIndividual(one(row(1).put("display_time","2026-12-31 12:00:00").put("title_ch","")),
                "missing title cannot become a quiet period");
        invalidIndividual(page(1,2,new JSONArray().put(row(1)).put(row(1))),"duplicate article");
        JSONArray first=new JSONArray();
        for(int i=0;i<100;i++) first.put(row(i));
        invalidIndividual(page(1,101,first),"do not accept a single page of a multi-page issuer query");
        for(String id:new String[]{"sh000811","sz000811&","sz600000","000811",null}) {
            try { BriefDisclosure.individual(id,AT,n -> {throw new AssertionError("request with invalid id");},RECEIVED); }
            catch(IOException expected) { checks++; continue; }
            throw new AssertionError("invalid issuer accepted");
        }
        for(LocalDateTime t:new LocalDateTime[]{AT.plusDays(1),AT.minusDays(1),AT.plusSeconds(3)}) {
            try { BriefDisclosure.individual("sz000811",t,n -> one(row(1)),RECEIVED); }
            catch(IOException expected) { checks++; continue; }
            throw new AssertionError("invalid query date or time");
        }
    }
    public static void main(String[] args) throws Exception {
        rows();
        pages();
        individualRows();
        System.out.println("Brief disclosure checks passed: " + checks);
    }
}
