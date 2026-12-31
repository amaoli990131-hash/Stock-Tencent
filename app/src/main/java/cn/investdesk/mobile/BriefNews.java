package cn.investdesk.mobile;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/** Separate provenance for an index, official statistical releases and
 * personal review. Never accept timestamps or a verdict supplied by a file. */
public final class BriefNews {
    private BriefNews() {}
    private static final String PERSONAL = "本人逐股核查";
    private static final int LIMIT = 512*1024;
    private static final Pattern DETAIL = Pattern.compile("https://data\\.eastmoney\\.com/notices/detail/[0-9]{6}/AN[0-9]{18}\\.html");
    private static final Pattern RSS = Pattern.compile("https://www\\.stats\\.gov\\.cn/sj/zxfb/[0-9]{6}/t[0-9]{8}_[0-9]{1,12}\\.html");
    private static final Pattern BAD = Pattern.compile("立案|退市|重大违法|行政处罚|涉嫌犯罪|涉嫌违规|涉嫌违法|财务造假|破产|债务逾期|违规担保|预亏|业绩预减|预计亏损|无法表示意见|否定意见|被实施风险警示|重大诉讼");
    private static final Pattern NEEDS_TEXT = Pattern.compile("风险事项待核实|重大事项待核实|停复牌|停牌|交易异常波动|交易风险提示|业绩预告|重大事项进展");
    private static final Pattern CAUTION = Pattern.compile("减持|下修|下滑|下降|亏损|延期|违约|终止|警示函|监管函|异常波动|风险提示|冻结");
    private static final Pattern UNSURE = Pattern.compile("传闻|澄清|取消|撤销|修正|更正|未获|未能|不再|拟|计划|意向|框架|补充|未中标|未签|回购注销|限制性股票");
    private static final Pattern GOOD = Pattern.compile("业绩预增|签订.{0,8}重大合同|中标.{0,8}重大项目|重大项目中标|增持股份实施完成|股份回购实施完成");
    private static volatile Batch active;
    static final class Batch {
        final LocalDate day;
        final LocalDateTime through;
        final Map<String,List<JSONObject>> events = new HashMap<>();
        final Set<String> unknown = new HashSet<>();
        final List<JSONObject> releases = new ArrayList<>();
        LocalDateTime individualThrough;
        private long deadline;
        String status;
        private Batch(LocalDate d,LocalDateTime through) { day=d; this.through=through; }
        JSONObject check(String id,String name,LocalDate day,String industry) throws JSONException {
            return BriefNews.check(this,id,name,day,industry);
        }
        void add(String id, JSONObject row) {
            events.computeIfAbsent(id,k -> new ArrayList<>()).add(row);
        }
        JSONObject checkCandidate(String id,String name,LocalDate date,String industry) throws Exception {
            LocalDateTime at=BriefCalendar.now();
            require(day.equals(date) && day.equals(at.toLocalDate()) && !at.isBefore(through));
            if(deadline==0) deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(35);
            try {
                require(System.nanoTime()<deadline);
                JSONObject result=BriefDisclosure.individual(id,at);
                attach(id,result,at,BriefCalendar.now());
                individualThrough=time(result,"through");
            } catch(InterruptedException e) { throw e; }
            catch(Exception e) {
                // Never promote missing network evidence or hide a known risk.
                JSONObject prior=check(id,name,date,industry);
                if(prior.optBoolean("veto") || prior.optBoolean("blocked")) return prior;
                return new JSONObject().put("verified",false);
            }
            return check(id,name,date,industry);
        }
        // Only a complete, issuer-specific response with positive coverage
        // can prove that the current window contains no new index entries.
        void attach(String id,JSONObject result,LocalDateTime from,LocalDateTime until) throws Exception {
            LocalDateTime checked=time(result,"through");
            int count=result.getInt("checkedRows");
            require(BriefHistory.ID.matcher(id).matches() && id.equals(result.getString("individual"))
                    && day.toString().equals(result.getString("date")) && checked.toLocalDate().equals(day)
                    && !checked.isBefore(from.withNano(0)) && !checked.isAfter(until) && count>0 && count<=100);
            JSONArray rows=result.getJSONArray("events");
            require(rows.length()<=count);
            if(result.getJSONArray("unknown").length()!=0) {unknown.add(id); return;}
            for(int i=0;i<rows.length();i++) {
                JSONObject row=rows.getJSONObject(i);
                require(id.equals(id(row)) && "东方财富公告索引".equals(row.getString("provider")));
                validate(row,day,checked,false);
            }
            for(int i=0;i<rows.length();i++) add(id,rows.getJSONObject(i));
            if(rows.length()==0 && !events.containsKey(id)){
                String stamp=checked.format(BriefCalendar.STAMP);
                add(id,new JSONObject().put("provider","东方财富公告索引").put("id",id)
                        .put("title","逐股核查 · 本期未检索到新公告（已核对 "+count+" 条记录）")
                        .put("url","").put("none",true).put("received",stamp).put("verified",stamp));
            }
        }
    }

    public static boolean allowed(String url) {
        return url!=null && (DETAIL.matcher(url).matches() || RSS.matcher(url).matches());
    }
    private static boolean matches(String url, String id) {
        return DETAIL.matcher(url).matches() && url.contains("/"+id.substring(2)+"/");
    }
    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("核查资料格式、股票代码、来源或时间不符合要求");
    }
    private static String id(JSONObject row) throws Exception {
        String id=row.getString("id");
        require(BriefHistory.ID.matcher(id).matches());
        return id;
    }
    private static String title(JSONObject row) throws Exception {
        String text=BriefDisclosure.titleText(row.opt("title"));
        require(!text.isEmpty());
        return text;
    }
    private static LocalDateTime time(JSONObject o,String key) throws Exception {
        return LocalDateTime.parse(o.getString(key),BriefCalendar.STAMP);
    }
    private static void preflight(LocalDateTime t) throws IOException {
        if (!BriefCalendar.trading(t.toLocalDate()) || !t.toLocalTime().isBefore(BriefCalendar.START))
            throw new IOException("只在交易日北京时间 14:00 前接收当日核查资料");
    }
    private static File file(Context c,boolean personal) {
        return new File(c.getFilesDir(), personal ? "brief-confirmed.json" : "brief-sources.json");
    }
    private static JSONObject read(InputStream in,int limit) throws Exception {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        byte[] buf=new byte[8192];
        for (int n;(n=in.read(buf))!=-1;) {
            require(data.size()+n<=limit);
            data.write(buf,0,n);
        }
        String raw=data.toString("UTF-8");
        require(!raw.contains("\uFFFD"));
        // Bound nesting before entering Android's recursive JSON reader.
        int depth=0;
        boolean quoted=false,escaped=false;
        for (int i=0;i<raw.length();i++) {
            char ch=raw.charAt(i);
            if (escaped) { escaped=false; continue; }
            if (quoted && ch=='\\') { escaped=true; continue; }
            if (ch=='"') quoted=!quoted;
            if (quoted) continue;
            if (ch=='[' || ch=='{') require(++depth<=8);
            if (ch==']' || ch=='}') require(--depth>=0);
            require(ch!='\'' && ch!='/' && ch!='#');
        }
        require(!quoted && depth==0);
        JSONTokener parser=new JSONTokener(raw);
        Object value=parser.nextValue();
        require(value instanceof JSONObject && parser.nextClean()==0);
        return (JSONObject)value;
    }
    private static JSONObject read(Context c,boolean personal,LocalDate day) throws Exception {
        File path=file(c,personal);
        if (!path.exists()) return null;
        try (InputStream in=new FileInputStream(path)) {
            JSONObject data=read(in,8*1024*1024);
            return day.toString().equals(data.getString("date")) ? data : null;
        }
    }
    private static synchronized void save(Context c,boolean personal,JSONObject data) throws Exception {
        File path=file(c,personal), temp=new File(path.getParentFile(),path.getName()+".part");
        byte[] bytes=data.toString().getBytes(StandardCharsets.UTF_8);
        require(bytes.length<=8*1024*1024);
        Files.write(temp.toPath(),bytes);
        LocalDateTime now=BriefCalendar.now();
        preflight(now);
        require(now.toLocalDate().toString().equals(data.getString("date")));
        Files.move(temp.toPath(),path.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        active=null;
    }
    public static void prepare(Context c) throws Exception {
        LocalDateTime start=BriefCalendar.now();
        preflight(start);
        JSONObject index=fetch(start.toLocalDate());
        compile(index,null,BriefCalendar.now());
        save(c,false,index);
    }
    private static JSONObject fetch(LocalDate day) throws Exception {
        JSONObject index=BriefDisclosure.fetch(day);
        return index.put("bulletins",bulletins(day));
    }
    private static JSONArray bulletins(LocalDate day) throws Exception {
        JSONArray news=new JSONArray();
        try { news=BriefBulletin.fetch(day); }
        catch (InterruptedException e) { throw e; }
        catch (Exception unavailable) { /* Optional. An industry story never replaces an announcement. */ }
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        return news;
    }
    private static JSONObject snapshot(LocalDate day) throws Exception {
        JSONArray news=bulletins(day);
        return new JSONObject().put("date",day.toString()).put("bulletins",news)
                .put("events",new JSONArray()).put("unknown",new JSONArray())
                .put("through",BriefCalendar.now().format(BriefCalendar.STAMP));
    }
    static void prepareCandidates(Context c,LocalDate day,List<String> ids) throws Exception {
        if(ids.isEmpty())return;
        JSONObject index=read(c,false,day);
        if(index==null)index=snapshot(day);
        JSONArray checks=new JSONArray();
        for(String id:ids){
            LocalDateTime at=BriefCalendar.now();
            if(!at.toLocalDate().equals(day) || !at.isBefore(day.atTime(BriefCalendar.START).minusSeconds(12)))break;
            try{checks.put(BriefDisclosure.individual(id,at));}
            catch(InterruptedException e){throw e;}
            catch(Exception unavailable){/* No neutral score without a positive response. */}
        }
        if(checks.length()==0)return;
        LocalDateTime checked=BriefCalendar.now();
        preflight(checked);
        index.put("individualChecks",checks).put("through",checked.format(BriefCalendar.STAMP));
        compile(index,null,checked);
        save(c,false,index);
    }

    // A manual supplement gets its own snapshot. Never place post-14:00 news
    // in the on-time cache or expose it to a concurrent regular scan.
    static Batch supplement(Context c,LocalDateTime began) throws Exception {
        if (!BriefCalendar.supplementWindow(began)) throw new IOException("当前不在补选时段");
        LocalDate day=began.toLocalDate();
        // Fetch the actual shortlist after ranking. The moving all-market
        // announcement feed must not be able to abort a complete quote scan.
        JSONObject index=snapshot(day);
        JSONObject personal=read(c,true,day);
        return supplement(index,personal,began,BriefCalendar.now());
    }
    static Batch supplement(JSONObject index,JSONObject personal,LocalDateTime began,LocalDateTime checked) throws Exception {
        require(BriefCalendar.supplementWindow(began) && index!=null && !checked.isBefore(began)
                && checked.toLocalDate().equals(began.toLocalDate()));
        require(!time(index,"through").isBefore(began.withNano(0)));
        return compile(index,personal,checked,true);
    }

    /** Only published time comes from the file. Existing confirmations are
     * appended, so an empty re-import cannot erase an earlier risk signal. */
    static JSONObject manual(JSONObject input,JSONObject previous,LocalDateTime now) throws Exception {
        preflight(now);
        LocalDate day=now.toLocalDate();
        String stamp=now.format(BriefCalendar.STAMP);
        require(input.length()==2 && day.toString().equals(input.getString("date")));
        JSONArray checks=input.getJSONArray("checks"), saved=new JSONArray();
        require(checks.length()>=1 && checks.length()<=100);
        Set<String> unique=new HashSet<>();
        if (previous!=null) {
            require(previous.getString("date").equals(day.toString()));
            JSONArray prior=previous.getJSONArray("events");
            for(int i=0;i<prior.length();i++) saved.put(prior.getJSONObject(i));
        }
        for (int i=0;i<checks.length();i++) {
            JSONObject row=checks.getJSONObject(i);
            String id=id(row);
            require(row.length()==3 && unique.add(id) && Boolean.TRUE.equals(row.opt("confirmed")));
            JSONArray events=row.getJSONArray("events");
            require(events.length()<=16);
            for(int j=0;j<Math.max(1,events.length());j++) {
                JSONObject record=new JSONObject().put("id",id).put("provider",PERSONAL)
                        .put("received",stamp).put("verified",stamp);
                if (events.length()==0) {
                    record.put("none",true).put("title","本人确认核查时未见相关公告").put("url","").put("published","—");
                } else {
                    JSONObject e=events.getJSONObject(j);
                    LocalDateTime published=time(e,"published");
                    require(e.length()==3 && matches(e.getString("url"),id) && !published.isAfter(now)
                            && published.isAfter(BriefCalendar.previous(day).atTime(14,0)));
                    record.put("title",title(e)).put("url",e.getString("url")).put("published",e.getString("published"));
                }
                saved.put(record);
            }
        }
        require(saved.length()<=3200);
        return new JSONObject().put("date",day.toString()).put("events",saved);
    }

    public static synchronized void importFile(Context c, InputStream stream) throws Exception {
        LocalDateTime start=BriefCalendar.now();
        preflight(start);
        JSONObject user=read(stream,LIMIT);
        JSONObject prior=read(c,true,start.toLocalDate());
        LocalDateTime now=BriefCalendar.now();
        require(!now.isBefore(start) && now.toLocalDate().equals(start.toLocalDate()));
        JSONObject data=manual(user,prior,now);
        compile(null,data,now);
        save(c,true,data);
    }

    private static void validate(JSONObject row,LocalDate day,LocalDateTime until,boolean rss) throws Exception {
        title(row);
        LocalDateTime received=time(row,"received"), checked=time(row,"verified");
        require(received.toLocalDate().equals(day) && !received.isAfter(checked) && !checked.isAfter(until));
        if (row.optBoolean("none")) {
            require(PERSONAL.equals(row.getString("provider")) && row.getString("url").isEmpty());
            return;
        }
        LocalDateTime published=time(row,"published");
        require(!published.isAfter(received));
        if (rss) require(!published.toLocalDate().isBefore(day.minusDays(2))
                && RSS.matcher(row.getString("url")).matches() && "国家统计局".equals(row.getString("provider")));
        else require(published.isAfter(BriefCalendar.previous(day).atTime(14,0)) && matches(row.getString("url"),id(row)));
    }

    private static Batch compile(JSONObject auto,JSONObject personal,LocalDateTime now) throws Exception {
        return compile(auto,personal,now,false);
    }
    private static Batch compile(JSONObject auto,JSONObject personal,LocalDateTime now,boolean supplement) throws Exception {
        LocalDate day=now.toLocalDate();
        LocalDateTime regularCutoff=now.isBefore(day.atTime(BriefCalendar.START)) ? now : day.atTime(BriefCalendar.START);
        LocalDateTime until=supplement?now:regularCutoff;
        LocalDateTime through=auto==null?null:time(auto,"through");
        Batch b=new Batch(day,through);
        String status="今日尚无已核对的公告索引。";
        if (auto!=null) {
            require(day.toString().equals(auto.getString("date")) && through.toLocalDate().equals(day)
                    && !through.isAfter(until));
            JSONArray unknown=auto.getJSONArray("unknown"), events=auto.getJSONArray("events"), news=auto.getJSONArray("bulletins");
            require(events.length()<=12000 && unknown.length()<=7000 && news.length()<=10);
            for (int i=0;i<unknown.length();i++) {
                String id=unknown.getString(i);
                require(BriefHistory.ID.matcher(id).matches());
                b.unknown.add(id);
            }
            for(int i=0;i<events.length();i++) {
                JSONObject e=events.getJSONObject(i);
                String id=id(e);
                try {
                    require("东方财富公告索引".equals(e.getString("provider")));
                    validate(e,day,through,false);
                    b.add(id,e);
                } catch (Exception invalid) { b.unknown.add(id); }
            }
            for(int i=0;i<news.length();i++) {
                JSONObject release=news.optJSONObject(i);
                try { validate(release,day,until,true); b.releases.add(release); }
                catch (Exception skip) { /* Ambiguous RSS metadata is never scored. */ }
            }
            JSONArray checks=auto.optJSONArray("individualChecks");
            if(checks!=null){
                require(!supplement && checks.length()<=32);
                for(int i=0;i<checks.length();i++){
                    JSONObject check=checks.getJSONObject(i);
                    String id=check.getString("individual");
                    try { b.attach(id,check,day.atStartOfDay(),through); }
                    catch(Exception invalid){ b.unknown.add(id); }
                }
            }
            status="公告索引核对至 "+through.format(BriefCalendar.HMS)+"，仅核对标题和时间，未逐篇查阅全文。国家统计局快讯 "+b.releases.size()+" 条。";
        }
        if (personal!=null) {
            require(day.toString().equals(personal.getString("date")));
            JSONArray events=personal.getJSONArray("events");
            require(events.length()>0 && events.length()<=3200);
            for (int i=0;i<events.length();i++) {
                JSONObject row=events.getJSONObject(i);
                require(PERSONAL.equals(row.getString("provider")));
                validate(row,day,regularCutoff,false);
                b.add(id(row),row);
            }
            status+="本人核查资料更新于 "+time(events.getJSONObject(events.length()-1),"received").format(BriefCalendar.HMS)+"。";
        }
        b.status=status+"公开索引未能逐股核实、又无本人确认的股票将被剔除。";
        return b;
    }
    static void activate(JSONObject auto,JSONObject personal,LocalDateTime now) throws Exception {
        active=null;
        active=compile(auto,personal,now);
    }
    public static synchronized void load(Context c) throws Exception {
        active=null;
        LocalDateTime now=BriefCalendar.now();
        activate(read(c,false,now.toLocalDate()),read(c,true,now.toLocalDate()),now);
    }
    public static String status(Context c) {
        try {
            Batch b=active;
            if (b==null || !b.day.equals(BriefCalendar.today())) { load(c); b=active; }
            return b.status;
        } catch (Exception e) { return "今日核查资料不完整，请检查来源和时间。"; }
    }
    private static boolean associated(String title,String id,String name,String industry) {
        if (name!=null && name.length()>=3 && title.contains(name) && title.contains(id.substring(2))) return true;
        if (industry==null || industry.length()<3 || industry.length()>32 || industry.contains("综合")
                || industry.contains("其他") || industry.contains("其它")) return false;
        return Pattern.compile("(?:^|[，、： ])"+Pattern.quote(industry)+"(?:行业)?(?:利润|产量|增加值|营业收入)(?:同比)?(?:增长|下降)").matcher(title).find();
    }
    public static JSONObject check(String id,String name,LocalDate day) throws JSONException {
        return check(id,name,day,"");
    }
    public static JSONObject check(String id,String name,LocalDate day,String industry) throws JSONException {
        return check(active,id,name,day,industry);
    }
    private static JSONObject check(Batch b,String id,String name,LocalDate day,String industry) throws JSONException {
        JSONObject unavailable=new JSONObject().put("verified",false).put("reason","公开索引未能逐股核实");
        if (b==null || !b.day.equals(day)) return unavailable;
        if (b.unknown.contains(id)) return unavailable.put("blocked",true);
        if (!b.events.containsKey(id)) return unavailable;
        List<JSONObject> items=new ArrayList<>(b.events.get(id));
        for(JSONObject r:b.releases) if (associated(r.optString("title"),id,name,industry)) items.add(r);
        items.sort(Comparator.comparing((JSONObject e)->e.optString("received")).thenComparing(e -> e.optString("url")));
        JSONArray sources=new JSONArray();
        Map<String,JSONObject> byUrl=new HashMap<>();
        Set<String> titles=new HashSet<>();
        boolean veto=false, manual=false, unclear=false;
        int positive=0, negative=0, bulletin=0;
        for(JSONObject e:items) {
            String t=e.optString("title"), url=e.optString("url");
            boolean rss="国家统计局".equals(e.optString("provider"));
            boolean personal=PERSONAL.equals(e.optString("provider"));
            manual |= personal;
            boolean caution=CAUTION.matcher(t).find();
            if (!rss && BAD.matcher(t).find()) veto=true;
            if (!rss && NEEDS_TEXT.matcher(t).find()) unclear=true;
            if (!rss && caution) negative=-5;
            JSONObject previous=byUrl.putIfAbsent(url,e);
            if (previous!=null) {
                // Keep decimal points and signs when checking the same link.
                // Continue scanning so an explicit major-risk veto takes priority.
                if (!previous.optString("title").trim().equals(t.trim())
                        || !previous.optString("published").equals(e.optString("published"))) unclear=true;
                continue;
            }
            String key=t.replaceAll("[\\s\\p{P}]+","");
            if (!titles.add(key)) continue;
            if (sources.length()>=128) return unavailable;
            sources.put(e);
            if (rss) {
                if (t.contains("下降")) bulletin=-1;
                else if (bulletin==0 && t.contains("增长") && !UNSURE.matcher(t).find()) bulletin=1;
            } else if (!personal && !caution && GOOD.matcher(t).find() && !UNSURE.matcher(t).find()) {
                positive=3;
            }
        }
        if ((unclear && !veto) || sources.length()==0) return unavailable.put("blocked",true);
        int delta=(negative<0 ? negative : positive)+bulletin;
        String reason=manual ? "含本人逐股核查记录。" : "已核对公开公告索引的标题和时间。";
        if (!manual && b.events.get(id).size()==1 && b.events.get(id).get(0).optBoolean("none"))
            reason="逐股核查未检索到本期新公告，公告项计 0 分。";
        if (negative==0 && positive>0) reason+="公告标题提供了经营或增持回购线索，实际影响仍需查阅原文。";
        if (bulletin!=0) reason+="相关统计局快讯已纳入评分。";
        String risk=veto ? "公告标题涉及重大风险，本期排除。" : negative<0 ? "公告标题存在风险信号，请先核对原文。"
                : "标题核对不能排除未披露或正文中的风险。";
        return new JSONObject().put("verified",true).put("veto",veto).put("delta",delta)
                .put("reason",reason).put("risk",risk).put("sources",sources);
    }
}
