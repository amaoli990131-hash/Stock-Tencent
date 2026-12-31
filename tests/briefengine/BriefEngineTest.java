package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

public final class BriefEngineTest {
    static final LocalDate DAY = LocalDate.of(2026,12,30);
    static final int TO = (int) DAY.minusDays(1).toEpochDay();
    static int checks;
    static void check(boolean condition, String why) {
        if (!condition) throw new AssertionError(why);
        checks++;
    }
    interface Request { void run() throws Exception; }
    static void reject(Request request, String why) throws Exception {
        try { request.run(); } catch (IOException expected) { checks++; return; }
        throw new AssertionError(why);
    }
    static JSONObject quote(String id) throws Exception {
        return new JSONObject().put("id", id).put("time","20261230140015").put("name","虚构样本")
                .put("price",17.65).put("prev",17.14).put("pe",20).put("pct",2.98).put("amount",1.1e9);
    }
    static JSONObject growth() throws Exception {
        return new JSONObject().put("rev",42).put("profit",58).put("roe",16).put("flowTTM",2e8);
    }
    static BriefHistory history() {
        BriefHistory h = new BriefHistory(120);
        LocalDate day = DAY;
        for (int i = 119; i >= 0; i--) {
            day = BriefCalendar.previous(day);
            h.days[i] = (int) day.toEpochDay();
            h.close[i] = 10 + .06*i;
            h.high[i] = h.close[i] + .2;
            h.low[i] = h.close[i] - .2;
        }
        return h;
    }
    static JSONObject market(JSONArray rows) throws Exception {
        return new JSONObject().put("quotes",rows).put("total",rows.length()).put("received",rows.length());
    }
    static JSONObject news(boolean checked, boolean veto, double delta) throws Exception {
        return new JSONObject().put("verified",checked).put("veto",veto).put("delta",delta)
                .put("reason","已查阅虚构公告").put("risk","订单存在不确定性").put("sources",new JSONArray());
    }
    static void ticks() throws Exception {
        LocalDateTime at = DAY.atTime(14,2);
        JSONObject q = quote("sh600000");
        check(BriefEngine.current(q.put("time","20261230140000"), at),"120s accepted");
        check(!BriefEngine.current(q.put("time","20261230140000"), at.plusSeconds(1)),"121s expired");
        check(!BriefEngine.current(q.put("time","20261230140201"), at),"future quote");
        check(!BriefEngine.current(q.put("time","20261230135959"), at.minusMinutes(1)),"before 14:00");
        check(!BriefEngine.current(q.put("time","20261229140200"), at),"yesterday");
        check(!BriefEngine.current(q.put("time","20261230140200").put("amount",0), at),"no trade");
        Set<String> ids = new HashSet<>();
        JSONArray items = new JSONArray();
        for (int i = 0; i < 1000; i++) {
            String id = "sh" + (600000 + i);
            ids.add(id);
            items.put(quote(id).put("time",i < 950 ? "20261230140000" : "20261230140201"));
        }
        JSONObject scan = market(items);
        check(BriefEngine.quotes(ids,scan,at).size() == 950,"95% accepted");
        JSONObject metadata = new JSONObject().put("total",1000).put("picks",new JSONArray());
        BriefEngine.verifyFresh(scan,metadata,at,at);
        check(metadata.getInt("valid")==950,"validated coverage at deadline");
        for (int i=0; i<949; i++) items.getJSONObject(i).put("time","20261230140200");
        reject(() -> BriefEngine.verifyFresh(scan,metadata,at,at.plusSeconds(1)),"later tick cannot replace expired tick");
        items.getJSONObject(950).put("time","20261230140200");
        metadata.put("picks",new JSONArray().put(new JSONObject().put("quoteTime","14:00:00")));
        reject(() -> BriefEngine.verifyFresh(scan,metadata,at,at.plusSeconds(1)),"stale selection despite market coverage");
        items.getJSONObject(950).put("time","20261230140201");
        items.getJSONObject(949).put("time","20261230140201");
        reject(() -> BriefEngine.quotes(ids,scan,at),"94.9% suspended");
        items.getJSONObject(949).put("time","20261230140200");
        reject(() -> BriefEngine.quotes(ids,scan.put("received",999),at),"missing response");
        scan.put("received",1000);
        items.getJSONObject(999).put("id","sh600000");
        reject(() -> BriefEngine.quotes(ids,scan,at),"duplicate stock");
    }
    static void screening() throws Exception {
        JSONArray rows = new JSONArray();
        Set<String> ids = new LinkedHashSet<>();
        Map<String,BriefHistory> series = new HashMap<>();
        JSONObject factors = new JSONObject();
        for (String id : new String[]{"sz300001","sh600002","sh600001","sh600000"}) {
            rows.put(quote(id));
            ids.add(id);
            factors.put(id,growth());
            series.put(id,history());
        }
        JSONObject m = market(rows);
        BriefEngine.News normal = (id,n,d) -> news(true,false,0);
        LocalDateTime now = DAY.atTime(14,0,30);
        JSONObject report = BriefEngine.select(ids,m,factors,series,now,normal);
        JSONArray picks = report.getJSONArray("picks");
        check(report.getInt("eligible")==4 && picks.length()==2,"only two");
        // Put the best eligible company outside a 10-stock front page. The
        // briefing takes the full set and should be independent of row order.
        java.util.List<String> full = new java.util.ArrayList<>();
        Map<String,BriefHistory> replayHistory = new HashMap<>();
        JSONObject replayFactors = new JSONObject();
        for(int i=0;i<12;i++){
            String id="sh6000"+(10+i);
            full.add(id);
            replayHistory.put(id,history());
            replayFactors.put(id,growth().put("profit",i==10?60:58));
        }
        String first=null;
        for(int n=0;n<=10;n++){
            if(n>0)java.util.Collections.shuffle(full,new java.util.Random(n));
            JSONArray quotes=new JSONArray();
            for(String id:full)quotes.put(quote(id));
            JSONObject replay=BriefEngine.select(new LinkedHashSet<>(full),market(quotes),replayFactors,
                    replayHistory,now,(id,name,d)->news(true,id.endsWith("21"),0));
            if(first==null){
                first=replay.toString();
                check("sh600020".equals(replay.getJSONArray("picks").getJSONObject(0).getString("id"))
                        && replay.getInt("vetoed")==1,"eleventh stock ranks first in independent full set");
            }else check(first.equals(replay.toString()),"same reasons, risks, prices and ranking after shuffle "+n);
        }
        JSONObject manual = new JSONObject("{date:'2026-12-30',checks:[{id:'sh600000',confirmed:true,events:[]}]}");
        BriefNews.activate(null,BriefNews.manual(manual,null,DAY.atTime(13,45)),now);
        JSONObject integrated = BriefEngine.select(ids,m,factors,series,now,BriefNews::check);
        check(integrated.getInt("unchecked")==3 && integrated.getInt("eligible")==1,"per-company evidence integration");
        check(!BriefComment.describe(integrated.getJSONArray("picks").getJSONObject(0)).isEmpty(),"integrated explanation");
        // Test the real index parser, stock-level verification and ranking together.
        JSONArray entries = new JSONArray();
        int seq = 0;
        for (String id : ids) {
            JSONObject owner = new JSONObject().put("stock_code",id.substring(2))
                    .put("market_code",id.startsWith("sh") ? "1" : "0").put("ann_type","A");
            entries.put(new JSONObject().put("art_code","AN20261230100000000"+seq++)
                    .put("codes",new JSONArray().put(owner)).put("notice_date",DAY.toString())
                    .put("display_time","2026-12-30 12:00:00")
                    .put("title_ch",id.equals("sh600000") ? new JSONObject() : "公司公告"));
        }
        JSONObject index = new JSONObject().put("success",true).put("data",new JSONObject()
                .put("page_size",100).put("page_index",1).put("total_hits",entries.length()).put("list",entries));
        Clock clock = Clock.fixed(DAY.atTime(13,50).atZone(BriefCalendar.ZONE).toInstant(),BriefCalendar.ZONE);
        JSONObject source = BriefDisclosure.collect(DAY,page -> index,clock).put("bulletins",new JSONArray());
        BriefNews.activate(source,null,now);
        JSONObject partial = BriefEngine.select(ids,m,factors,series,now,BriefNews::check);
        JSONArray survivors = partial.getJSONArray("picks");
        check(partial.getInt("unchecked")==1 && partial.getInt("eligible")==3
                && survivors.length()==2 && "published".equals(partial.getString("status")),"one invalid title stays local");
        check(survivors.getJSONObject(0).getString("id").equals("sh600001")
                && survivors.getJSONObject(1).getString("id").equals("sh600002"),"next verified stocks replace missing leader");
        for (int i=0;i<entries.length();i++) entries.getJSONObject(i).put("title_ch",42);
        BriefNews.activate(BriefDisclosure.collect(DAY,page -> index,clock).put("bulletins",new JSONArray()),null,now);
        JSONObject unavailable = BriefEngine.select(ids,m,factors,series,now,BriefNews::check);
        check(unavailable.getInt("unchecked")==4 && unavailable.getJSONArray("picks").length()==0
                && "insufficient".equals(unavailable.getString("status")),"all malformed is not a valid empty result");
        check(picks.getJSONObject(0).getString("id").equals("sh600000"),"order by code");
        check(picks.getJSONObject(0).getDouble("low")==15.8 && picks.getJSONObject(0).getDouble("high")==17.34,"prior range");
        check(picks.getJSONObject(0).getString("reason").contains("虚构公告"),"news explanation");
        rows.getJSONObject(0).put("amount",1.2e9);
        report = BriefEngine.select(ids,m,factors,series,now,normal);
        check(report.getJSONArray("picks").getJSONObject(0).getString("id").equals("sz300001"),"amount tie");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(id.endsWith("1"),id.startsWith("sz"),1));
        check(report.getJSONArray("picks").length()==1 && report.getInt("unchecked")==2
                && report.getInt("vetoed")==1,"one verified survivor");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> { throw new IOException(); });
        check(report.getString("status").equals("insufficient"),"news failure");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,true,0));
        check(report.getString("status").equals("empty"),"all vetoed");
        report = BriefEngine.select(ids,m,factors,Collections.emptyMap(),now,normal);
        check(report.getString("status").equals("insufficient"),"missing history is not an empty list");
        for (BriefHistory h : series.values()) h.days[108]--;
        report = BriefEngine.select(ids,m,factors,series,now,normal);
        check(report.getString("status").equals("insufficient"),"gap in prior 20 sessions");
        for (BriefHistory h : series.values()) h.days[108]++;
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,false,-6.01));
        check(report.getInt("unchecked")==4,"outside negative score budget");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,false,4.01));
        check(report.getString("status").equals("insufficient"),"out-of-range news delta");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,false,0).put("veto","unknown"));
        check(report.getInt("unchecked")==4,"invalid veto cannot pass");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,false,id.equals("sh600002") ? 4 : 0));
        check(report.getJSONArray("picks").getJSONObject(0).getString("id").equals("sh600002"),"verified news changes ranking");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,false,id.equals("sh600002") ? .00001 : 0));
        check(report.getJSONArray("picks").getJSONObject(0).getString("id").equals("sh600002"),"no rounding before sorting");
        for (String id : ids) factors.put(id,growth().put("profit",30).put("rev",20));
        double base = BriefEngine.score(rows.getJSONObject(0),factors.getJSONObject("sh600000"),history()).getDouble("baseScore");
        check(base>66 && base<76,"boundary fixture must be within the news budget");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,false,69.9999-base));
        check(report.getString("status").equals("empty"),"69.9999 must not be rounded up");
        report = BriefEngine.select(ids,m,factors,series,now,(id,n,d) -> news(true,false,70-base));
        check(report.getInt("eligible")==4,"70.0000 accepted");
        reject(() -> BriefEngine.select(ids,m,factors,series,DAY.atTime(14,10),normal),"deadline");
        reject(() -> BriefEngine.select(ids,m,factors,series,LocalDate.of(2027,1,1).atTime(14,1),normal),"new year holiday");
        check(BriefEngine.score(quote("sh600010").put("name","*ST样本"),growth(),history()) == null,"ST");
        check(BriefEngine.score(quote("sh600010").put("amount",99999999),growth(),history()) == null,"illiquid");
        check(BriefEngine.score(quote("sh600010"),growth().put("flowTTM",0),history()) == null,"cash flow");
        check(BriefEngine.score(quote("sh600010"),growth().put("rev",9.99),history()) == null,"weak sales growth");
        check(BriefEngine.score(quote("sh600010").put("pct",-7),growth(),history()) == null,"down day limit");
        check(BriefEngine.score(quote("sh600010").put("pe",61),growth(),history()) == null,"high valuation");
        JSONObject split = BriefEngine.score(quote("sh600010").put("price",8.825).put("prev",8.57),growth(),history());
        check(split.getDouble("low")==7.9 && split.getDouble("high")==8.67,"quote-day split rebases range");
        BriefHistory fall = history();
        fall.close[60] = 7;
        check(BriefEngine.score(quote("sh600010"),growth(),fall) == null,"drawdown");
        JSONObject demo=BriefEngine.demo();
        check(demo.getBoolean("demo") && demo.getJSONArray("picks").length()==1,"demonstration");
        check(demo.getInt("unchecked")==1 && demo.getInt("total")==2
                && demo.getJSONArray("picks").getJSONObject(0).getString("id").equals("demo0001"),
                "demo shows only the verified survivor");
    }
    static void bars() throws Exception {
        Set<String> wanted = Collections.singleton("sh600000");
        String line = "{\"date\":\"2026-12-29\",\"data\":{\n\"sh600000\":[[\"2026-12-29\",10,10,11,9,100]]\n}}\n";
        Map<String,BriefHistory> seed = BriefHistory.json(new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8)),wanted,TO);
        check(seed.get("sh600000").last()==TO,"JSON load");
        reject(() -> BriefHistory.json(new ByteArrayInputStream(line.getBytes(StandardCharsets.UTF_8)),wanted,TO-1),"future snapshot");
        ByteBuffer bin = ByteBuffer.allocate(52).order(ByteOrder.LITTLE_ENDIAN);
        bin.put("IDB12026-12-29".getBytes(StandardCharsets.US_ASCII)).putShort((short)1)
                .put("sh600000".getBytes(StandardCharsets.US_ASCII)).putShort((short)1)
                .putShort((short)TO).putInt(100000).putInt(100000).putInt(110000).putInt(90000).putDouble(100);
        check(BriefHistory.binary(new ByteArrayInputStream(bin.array()),wanted,TO).get("sh600000").high[0]==11,"IDB1 little-endian");
        reject(() -> BriefHistory.binary(new ByteArrayInputStream(bin.array(),0,51),wanted,TO),"truncated binary");
        JSONArray delta = new JSONArray("[['2026-12-30',5,5.25,5.3,4.9,200,5]]");
        BriefHistory rebased = BriefHistory.append(seed.get("sh600000"),delta,TO,TO+1);
        check(rebased.close[0]==5 && rebased.close[1]==5.25 && seed.get("sh600000").close[0]==10,"ex-rights append");
        reject(() -> BriefHistory.append(seed.get("sh600000"),delta,TO,TO+2),"missing last session");
        File temp = File.createTempFile("brief-history", ".dat");
        try {
            BriefHistory.save(temp,seed);
            check(BriefHistory.restore(temp,TO).get("sh600000").low[0]==9,"native cache");
            Files.write(temp.toPath(),new byte[]{1});
            reject(() -> BriefHistory.restore(temp,TO),"truncated cache");
        } finally { Files.deleteIfExists(temp.toPath()); }
    }
    static void assets(String dir) throws Exception {
        Path root = Paths.get(dir);
        JSONObject factors = new JSONObject(new String(Files.readAllBytes(root.resolve("factors.json")),StandardCharsets.UTF_8));
        Set<String> ids = new HashSet<>();
        JSONObject data = factors.getJSONObject("data");
        LocalDate fetched = LocalDate.parse(factors.getString("fetched"));
        check(BriefEngine.usable(factors,fetched,true),"common period accepted");
        check(!BriefEngine.usable(factors,fetched.minusDays(1),true),"future factors rejected");
        JSONObject directory = new JSONObject(new String(Files.readAllBytes(root.resolve("universe.json")),StandardCharsets.UTF_8));
        LocalDate directoryDate = LocalDate.parse(directory.getString("date"));
        check(BriefEngine.usable(directory,directoryDate,false),"complete directory");
        check(!BriefEngine.usable(directory,directoryDate.plusDays(1),false),"old directory rejected");
        for (Iterator<String> it=data.keys(); it.hasNext();) {
            String id=it.next();
            if (BriefEngine.growth(data.getJSONObject(id))) ids.add(id);
        }
        check(!ids.isEmpty(),"real financial shortlist");
        boolean binary = Files.exists(root.resolve("history.bin"));
        try (InputStream in = Files.newInputStream(root.resolve(binary ? "history.bin" : "history.gz"))) {
            Map<String,BriefHistory> loaded = binary ? BriefHistory.binary(in,ids,99999)
                    : BriefHistory.json(new GZIPInputStream(in),ids,99999);
            check(loaded.size() >= ids.size()*.9,"asset coverage");
            System.out.println("Shortlist histories " + loaded.size() + "/" + ids.size());
            // A complete synthetic market scan verifies the same code used at
            // publication without contacting providers or saving any picks.
            Set<String> all = new TreeSet<>();
            JSONArray rows = new JSONArray();
            for (Iterator<String> it = directory.getJSONObject("stocks").keys(); it.hasNext();) {
                String id = it.next();
                all.add(id);
                JSONObject tick = quote(id);
                BriefHistory h = loaded.get(id);
                if (h != null) {
                    double last = h.close[h.days.length-1];
                    tick.put("prev",last).put("price",last*1.02).put("pct",2);
                }
                rows.put(tick);
            }
            JSONObject result = BriefEngine.select(all,market(rows),data,loaded,DAY.atTime(14,0,30),
                    (id,n,d) -> news(true,false,0));
            check(result.getInt("valid")==all.size() && result.getJSONArray("picks").length()<=2,"full scan");
            System.out.println("Synthetic quotes checked " + result.getInt("valid"));
        }
    }
    public static void main(String[] args) throws Exception {
        ticks();
        screening();
        bars();
        if (args.length>0) assets(args[0]);
        System.out.println("Brief engine checks passed: " + checks);
    }
}
