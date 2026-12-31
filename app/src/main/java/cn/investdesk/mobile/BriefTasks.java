package cn.investdesk.mobile;

import android.content.*;
import java.io.IOException;
import java.time.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.json.*;
import static cn.investdesk.mobile.BriefCalendar.*;

/** Background coordinator. Only the daily worker can insert a selection.
 * Review, backup, and the WebView consume committed records. */
final class BriefTasks {
    static final ExecutorService io=Executors.newFixedThreadPool(3);
    private static final ExecutorService daily=Executors.newSingleThreadExecutor();
    private static final AtomicBoolean active=new AtomicBoolean(), preparing=new AtomicBoolean();
    private static volatile boolean supplementing;
    private static final AtomicInteger generation=new AtomicInteger();
    private static final Object stopLock=new Object();
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("brief-settings",Context.MODE_PRIVATE);}
    static boolean scanning(){return active.get();}
    static void cancel(){
        generation.incrementAndGet();
        synchronized(stopLock){stopLock.notifyAll();}
    }
    static void message(Context c,String text){
        prefs(c).edit().putString("message",text).putString("messageDate",today().toString()).apply();
        c.sendBroadcast(new Intent("cn.investdesk.mobile.BRIEF_CHANGED").setPackage(c.getPackageName()));
    }
    static String safe(Exception e,String fallback){
        String s=e.getMessage();
        return e instanceof IOException&&s!=null&&s.matches("[\u3400-\u9fff].{0,90}")&&!s.contains("/")?s:fallback;
    }
    static JSONObject state(Context c)throws Exception{
        LocalDateTime at=now();
        String date=at.toLocalDate().toString();
        JSONObject current=null;
        JSONArray issues=BriefStore.list(c);
        JSONObject summary=BriefReview.summary(issues);
        for(int n=0;n<issues.length();n++){
            if(date.equals(issues.getJSONObject(n).optString("date")))current=issues.getJSONObject(n);
            JSONArray ps=issues.getJSONObject(n).getJSONArray("picks");
            for(int k=0;k<ps.length();k++){
                JSONObject review=ps.getJSONObject(k).optJSONObject("review");
                if(review!=null)review.remove("bars");
            }
        }
        JSONObject demo=null;
        try{demo=BriefEngine.demo().put("mode","demo").put("completed","14:01:00");}
        catch(RuntimeException ignored){ /* Never block history on an unavailable sample. */ }
        SharedPreferences pref=prefs(c);
        boolean allowed=BriefStore.canSupplement(current,at);
        boolean working=supplementing;
        String error=allowed&&!working&&date.equals(pref.getString("supplementDate",""))?
                pref.getString("supplementError",""):"";
        JSONObject preview=null;
        if(allowed){
            try{
                JSONObject prior=new JSONObject(pref.getString("supplementPreview","{}"));
                if(date.equals(prior.optString("date")) && "insufficient".equals(prior.optString("status")))
                    preview=prior;
            }catch(JSONException ignored){/* A transient view cannot block the daily edition. */}
        }
        return new JSONObject().put("today",date).put("enabled",BriefAlarm.enabled(c))
                .put("supplementPreview",preview)
                .put("canSupplement",allowed).put("supplementing",working).put("supplementError",error)
                .put("afterClose",!at.toLocalTime().isBefore(LocalTime.of(15,0)))
                .put("running",active.get()||preparing.get()).put("exact",BriefAlarm.exact(c))
                .put("notify",BriefService.allowed(c))
                .put("next",BriefAlarm.summary(c)).put("news",BriefNews.status(c))
                .put("message",date.equals(pref.getString("messageDate",""))?
                        pref.getString("message",""):"").put("backup",BriefBackup.status(c))
                .put("issues",issues).put("summary",summary).put("demo",demo);
    }
    static void reconcile(Context c){
        io.execute(()->{
            catchUp(c);
            if(BriefAlarm.enabled(c)&&!window(now()))BriefAlarm.schedule(c);
            if(!scanning()&&BriefBackup.status(c).optBoolean("pending"))backup(c);
        });
    }
    private static JSONObject failure(LocalDate day,String status,String reason)throws JSONException{
        return new JSONObject().put("date",day.toString()).put("mode","trial").put("status",status)
                .put("completed","14:10:00").put("reason",reason).put("picks",new JSONArray());
    }
    static synchronized void catchUp(Context c){
        if(!BriefAlarm.enabled(c)||scanning())return;
        LocalDateTime t=now();
        SharedPreferences p=prefs(c);
        try{
            LocalDate d=LocalDate.parse(p.getString("cursor",t.toLocalDate().toString()));
            boolean changed=false;
            while(known(d)&&!t.isBefore(d.atTime(END))&&BriefAlarm.enabled(c)){
                if(trading(d)&&BriefStore.get(c,d.toString())==null){
                    boolean started=d.toString().equals(p.getString("started",""));
                    changed|=BriefStore.save(c,failure(d,started?"timeout":"missed",started?
                            "任务中断，未在截止前完成筛选。":"常规出刊截止前没有运行记录。"));
                }
                d=d.plusDays(1);
            }
            if(BriefAlarm.enabled(c))p.edit().putString("cursor",d.toString()).apply();
            if(changed){
                message(c,"已记录未完成的交易日。");
                backup(c);
            }
        }catch(Exception e){message(c,safe(e,"历史核对未完成，稍后重试。"));}
    }
    static void backup(Context c){
        try{BriefBackup.backup(c);}
        catch(Exception e){message(c,safe(e,"备份待处理，请检查文件夹和可用空间。"));}
    }
    static String review(Context c){
        String error="";
        try{BriefReview.update(c);}
        catch(Exception e){error=safe(e,"部分复盘数据待核实。");}
        try{BriefBackup.backup(c);}
        catch(Exception e){error+=safe(e,"备份待处理，请检查文件夹和可用空间。");}
        return error;
    }
    static void prepare(Context c,BooleanSupplier stopped,Runnable done){
        if(!preparing.compareAndSet(false,true)){done.run();return;}
        int ticket=generation.get();
        io.execute(()->{
            String msg="已检查复盘和备份状态。";
            try{
                LocalDateTime t=now();
                if(trading(t.toLocalDate())&&t.toLocalTime().isBefore(START)){
                    message(c,"正在准备交易日数据并核对公开公告索引…");
                    String alert="";
                    try{BriefNews.prepare(c);}catch(Exception e){alert=safe(e,"公告索引未能核实。");}
                    if(stopped.getAsBoolean()||ticket!=generation.get())return;
                    BriefEngine.prepare(c);
                    if(!stopped.getAsBoolean() && ticket==generation.get() && alert.isEmpty() &&
                            !t.toLocalTime().isBefore(LocalTime.of(13,40)))
                        prefs(c).edit().putString("prepared",t.toLocalDate().toString()).apply();
                    msg=alert.isEmpty()?"本次数据准备完成。":"行情准备完成。"+alert;
                }else if(window(t))msg="已到筛选时段，新闻与公告按 14:00 截止。";
                if(!stopped.getAsBoolean()&&ticket==generation.get()&&!window(now())){
                    String error=review(c);
                    if(!error.isEmpty())msg=error;
                }
            }catch(Exception e){msg=safe(e,"内参准备未完成，请稍后重试。");}
            finally{
                preparing.set(false);
                if(!stopped.getAsBoolean()&&!scanning()&&generation.get()==ticket)message(c,msg);
                done.run();
            }
        });
    }
    private static void comment(Context c,JSONObject saved){
        try{
            JSONObject comments=new JSONObject();
            JSONArray picks=saved.getJSONArray("picks");
            for(int i=0;i<picks.length();i++){
                JSONObject pick=picks.getJSONObject(i);
                String text=BriefComment.describe(pick);
                if(text!=null&&!text.isEmpty())comments.put(pick.getString("id"),text);
            }
            BriefStore.addComments(c,saved.getString("date"),comments);
        }catch(Exception ignored){/* Rule text is always available without a model. */}
    }
    /** A single, user-initiated attempt. Failed supplements never finalize an
     * empty edition or replace the original failure. A retry fetches new data. */
    static void supplement(Context c,String date,BooleanSupplier stopped,Runnable done){
        if(!active.compareAndSet(false,true)){done.run();return;}
        int ticket=generation.get();
        supplementing=true;
        daily.execute(()->{
            String msg="",error="";
            boolean saved=false;
            try{
                LocalDateTime began=now();
                if(!date.equals(began.toLocalDate().toString())||!supplementWindow(began)){
                    msg="补选只在当天有效。";return;
                }
                if(!BriefStore.canSupplement(BriefStore.get(c,date),began)){
                    msg="本期已有有效结果，保留原记录。";return;
                }
                prefs(c).edit().remove("supplementError").putString("supplementDate",date).apply();
                message(c,"正在获取当日快讯…");
                BriefNews.Batch news=BriefNews.supplement(c,began);
                if(stopped.getAsBoolean()||ticket!=generation.get())return;
                message(c,"正在扫描沪深 A 股，按初筛结果逐股核对公告…");
                JSONObject report=BriefEngine.scanSupplement(c,news);
                if(stopped.getAsBoolean()||ticket!=generation.get())return;
                if("insufficient".equals(report.optString("status"))){
                    if(!date.equals(report.optString("date"))||!date.equals(today().toString()))return;
                    // Preserve the latest complete quote screen independently
                    // of immutable editions, backups, and performance reviews.
                    report.put("at",report.getString("quoteReceived"));
                    prefs(c).edit().putString("supplementPreview",report.toString()).remove("supplementError").apply();
                    return;
                }
                report.put("started",began.format(HMS)).put("attempts",1).put("mode","trial")
                        .put("supplement",true).put("newsThrough",news.through.format(HMS));
                if(!date.equals(report.getString("date"))||!BriefStore.saveSupplement(c,report)){
                    error="数据已过期或今天已有结果，请查看最新记录。";return;
                }
                saved=true;
                prefs(c).edit().remove("supplementPreview").remove("supplementError").apply();
                int count=report.getJSONArray("picks").length();
                msg=count==0?"补选完成，今日无股票达标。":"补选完成 · 入选 "+count+" 只";
                BriefService.notifyResult(c,msg,date);
                if(count>0)comment(c,report);
                try{BriefBackup.backup(c);}
                catch(Exception e){msg+=" "+safe(e,"备份待处理，请检查文件夹和可用空间。");}
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();
                error="补选已中断，可在今天重试。";
            }catch(Exception e){
                if(!saved)error=safe(e,"补选资料未齐，请检查网络后重试。");
            }finally{
                boolean cancelled=stopped.getAsBoolean()||ticket!=generation.get();
                if(!saved&&cancelled)error="补选已中断，可在今天重试。";
                if(!error.isEmpty())prefs(c).edit().putString("supplementDate",date)
                        .putString("supplementError",error).apply();
                supplementing=false;
                active.set(false);
                message(c,date.equals(today().toString())?msg:"补选只在当天有效。");
                done.run();
            }
        });
    }
    static void scan(Context c,boolean manual,BooleanSupplier stopped,Runnable done){
        if(!active.compareAndSet(false,true)){done.run();return;}
        int ticket=generation.get();
        daily.execute(()->{
            String msg="";
            try{
                LocalDateTime began=now();
                LocalDate day=began.toLocalDate();
                if(!window(began)||(!manual&&!BriefAlarm.enabled(c)))return;
                if(BriefStore.get(c,day.toString())!=null){msg="本期已留档，保留原始结果。";return;}
                prefs(c).edit().putString("started",day.toString()).commit();
                int attempt=0;
                JSONObject report=null, incomplete=null;
                String error="在截止时间前没有取得完整数据。";
                LocalDateTime end=day.atTime(END);
                long deadline=System.nanoTime()+Math.min(TimeUnit.MINUTES.toNanos(10),Duration.between(began,end).toNanos());
                while(window(now())&&today().equals(day)&&System.nanoTime()<deadline){
                    if(stopped.getAsBoolean()||ticket!=generation.get())return;
                    message(c,++attempt==1?"正在核对全市场行情与公告…":"第 "+attempt+" 次尝试 · "+error);
                    try{
                        BriefNews.load(c);
                        JSONObject next=BriefEngine.scan(c);
                        if(!"insufficient".equals(next.optString("status"))){report=next;break;}
                        incomplete=next;
                        error=next.optString("reason","数据不足");
                        if(next.optInt("unchecked")>0 && next.optInt("missing")==0)break;
                    }catch(InterruptedException e){Thread.currentThread().interrupt();return;}
                    catch(Exception e){error=safe(e,"行情或筛选资料未就绪。");}
                    long left=Math.min(Duration.between(now(),end).toMillis(),
                            TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime()));
                    if(left<=0)break;
                    message(c,error+" 将在 14:10 前自动重试。");
                    synchronized(stopLock){
                        if(ticket!=generation.get())return;
                        stopLock.wait(Math.min(left,Math.min(45000L,5000L<<Math.min(3,attempt-1))));
                    }
                }
                if(stopped.getAsBoolean()||ticket!=generation.get())return;
                if(report==null)report=incomplete!=null?incomplete:failure(day,"timeout",
                        error.replaceFirst("[。！；，]+$","")+"，常规出刊已结束。");
                report.put("mode","trial").put("started",began.format(HMS)).put("attempts",attempt)
                        .put("delayed",attempt>1||began.toLocalTime().isAfter(START.plusMinutes(1)));
                if(ticket!=generation.get()||stopped.getAsBoolean())return;
                if(BriefStore.save(c,report)){
                    JSONObject saved=BriefStore.get(c,day.toString());
                    prefs(c).edit().putString("last",day.toString()).apply();
                    String s=saved.getString("status");
                    msg="published".equals(s)?"本期已留档 · 入选 "+saved.getJSONArray("picks").length()+" 只":
                        "empty".equals(s)?"今日无股票达标":"insufficient".equals(s)?"数据不足，当天 14:10 起可手动补选。":"常规筛选超时，今天可手动补选。";
                    if("published".equals(s)||"empty".equals(s))BriefService.notifyResult(c,msg,day.toString());
                    if("published".equals(s))comment(c,saved);
                    try{BriefBackup.backup(c);}
                    catch(Exception e){msg+=" "+safe(e,"备份待处理，请检查文件夹和可用空间。");}
                }
            }catch(Exception e){msg=safe(e,"内参任务中断，请检查本地空间和网络。");}
            finally{
                active.set(false);
                if(!msg.isEmpty()&&ticket==generation.get())message(c,msg);
                done.run();
                if(BriefAlarm.enabled(c))BriefAlarm.schedule(c);
            }
        });
    }
}
