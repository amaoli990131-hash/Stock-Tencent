package cn.investdesk.mobile;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.Build;
import android.os.PersistableBundle;
import java.time.*;
import static cn.investdesk.mobile.BriefCalendar.*;

/** Only an explicit user opt-in schedules work. All timestamps are exchange time. */
public final class BriefAlarm extends BroadcastReceiver {
    static final String FIRE="cn.investdesk.mobile.BRIEF";
    static final int PREP=24011, SCAN=24012, REVIEW=24013;
    private static PendingIntent alarm(Context c) {
        return PendingIntent.getBroadcast(c,SCAN,new Intent(c,BriefAlarm.class).setAction(FIRE),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    static boolean exact(Context c){
        return Build.VERSION.SDK_INT<31 || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }
    static boolean enabled(Context c){return BriefTasks.prefs(c).getBoolean("enabled",false);}
    static synchronized void enable(Context c,boolean on){
        LocalDateTime t=now();
        LocalDate begin=t.toLocalTime().isBefore(END)?t.toLocalDate():t.toLocalDate().plusDays(1);
        BriefTasks.prefs(c).edit().putBoolean("enabled",on).putString("cursor",begin.toString())
                .putString("messageDate",t.toLocalDate().toString())
                .putString("message",on?"已开启，按北京时间运行。":"每日内参已关闭，往期记录仍保留。").apply();
        if(!on) BriefTasks.cancel();
        schedule(c);
    }
    static LocalDate nextSession(LocalDateTime t) {
        LocalDate day=t.toLocalDate();
        if (!known(day)) return null;
        return trading(day)&&t.toLocalTime().isBefore(END)?day:next(day);
    }
    static String summary(Context c){
        LocalDateTime t=now();
        LocalDate day=nextSession(t);
        if (window(t)&&BriefTasks.prefs(c).getString("last","").equals(t.toLocalDate().toString()))
            day=next(t.toLocalDate());
        if(day==null)return "交易日历未覆盖下一期，请更新应用。";
        if(!enabled(c))return "开启后按北京时间 14:00 选股，14:10 停止重试。";
        if(window(t)&&day.equals(t.toLocalDate()))return "今日出刊时段 · 14:10 截止";
        return "下期 "+day+" 14:00 · 北京时间";
    }
    static long epoch(LocalDateTime t){return t.atZone(ZONE).toInstant().toEpochMilli();}
    private static void job(Context c,int id,LocalDateTime at,int allowance){
        JobScheduler js=c.getSystemService(JobScheduler.class);
        long target=epoch(at);
        JobInfo old=js.getPendingJob(id);
        if(old!=null && old.getExtras().getLong("target")==target) return;
        PersistableBundle args=new PersistableBundle();
        args.putLong("target",target);
        long delay=Math.max(0,target-System.currentTimeMillis());
        JobInfo info=new JobInfo.Builder(id,new ComponentName(c,BriefJob.class))
                .setExtras(args).setMinimumLatency(delay).setOverrideDeadline(delay+allowance*1000L).build();
        if(js.schedule(info)!=JobScheduler.RESULT_SUCCESS)
            BriefTasks.message(c,"系统未能安排内参任务，请稍后重新开启。");
    }
    static synchronized void schedule(Context c){
        AlarmManager am=c.getSystemService(AlarmManager.class);
        PendingIntent pi=alarm(c);
        LocalDateTime t=now();
        LocalDate day=nextSession(t);
        JobScheduler js=c.getSystemService(JobScheduler.class);
        if(!enabled(c)||!known(t.toLocalDate())){
            am.cancel(pi);
            for(int id:new int[]{PREP,SCAN,REVIEW})js.cancel(id);
            return;
        }
        // Keep today's review even when tomorrow's selection has already been armed.
        LocalDate close=trading(t.toLocalDate())&&!t.toLocalDate().toString().equals(BriefTasks.prefs(c).getString("reviewed",""))?
                t.toLocalDate():next(t.toLocalDate());
        if(close!=null)job(c,REVIEW,close.atTime(15,12),600);
        if(window(t)){
            if(!t.toLocalDate().toString().equals(BriefTasks.prefs(c).getString("last",""))){
                // Do not replace an active scan or a same-day fallback with tomorrow's job.
                if(!BriefTasks.scanning()&&js.getPendingJob(SCAN)==null)job(c,SCAN,t.plusSeconds(2),30);
                return;
            }
            day=next(t.toLocalDate());
        }
        if(day==null){am.cancel(pi);return;}
        LocalDateTime at=day.atTime(START);
        if(!day.toString().equals(BriefTasks.prefs(c).getString("prepared","")))
            job(c,PREP,day.atTime(13,40),240);
        boolean precise=false;
        if(exact(c))try{
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,epoch(at),pi);
            precise=true;
        }catch(SecurityException ignored){ /* Permission was just revoked. */ }
        if(!precise) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,epoch(at),pi);
        job(c,SCAN,at.plusSeconds(precise?80:0),45);
    }
    static void launch(Context c,boolean manual){
        if(!window(now())){BriefTasks.message(c,"常规出刊时段为交易日 14:00 至 14:10，错过后可在当天手动补选。");return;}
        if(BriefTasks.scanning())return;
        try{
            c.startForegroundService(new Intent(c,BriefService.class).putExtra("manual",manual));
        }catch(RuntimeException restricted){
            fallback(c);
        }
    }
    // Explicit gesture only. Never turn a late alarm or retry into a new selection.
    static void launchSupplement(Context c){
        LocalDateTime t=now();
        if(!supplementWindow(t)){
            BriefTasks.message(c,"仅在交易日 14:10 后至当天结束前可以补选。");
            return;
        }
        if(BriefTasks.scanning())return;
        try{
            c.startForegroundService(new Intent(c,BriefService.class)
                    .putExtra("supplementDate",t.toLocalDate().toString()));
        }catch(RuntimeException restricted){
            BriefTasks.message(c,"系统未允许启动补选，请回到应用内重试。");
        }
    }
    static void fallback(Context c){
        if(enabled(c)&&window(now())){
            BriefTasks.message(c,"系统限制后台启动，已请求系统调度重试。");
            job(c,SCAN,now().plusSeconds(1),30);
        }else BriefTasks.message(c,"系统限制后台启动，本次未能筛选。");
    }
    @Override public void onReceive(Context c, Intent intent){
        if(!enabled(c))return;
        if(Intent.ACTION_TIME_CHANGED.equals(intent.getAction())){
            // JobScheduler stores elapsed delays. Reset them after a wall-clock jump.
            JobScheduler js=c.getSystemService(JobScheduler.class);
            js.cancel(PREP);
            js.cancel(REVIEW);
            if(!BriefTasks.scanning())js.cancel(SCAN);
        }
        LocalDateTime t=now();
        boolean fire=FIRE.equals(intent.getAction())&&window(t);
        if(fire)launch(c,false);
        // Never start a dataSync service directly from boot.
        if(!fire&&window(t)&&!BriefTasks.scanning())job(c,SCAN,t.plusSeconds(1),30);
        if(!window(t))schedule(c);
        BriefTasks.reconcile(c.getApplicationContext());
    }
}
