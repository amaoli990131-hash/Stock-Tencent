package cn.investdesk.mobile;

import android.app.job.*;
import android.content.Context;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BriefJob extends JobService {
    private final ConcurrentHashMap<Integer,AtomicBoolean> work=new ConcurrentHashMap<>();
    @Override public boolean onStartJob(JobParameters p){
        Context c=getApplicationContext();
        if(!BriefAlarm.enabled(c))return false;
        AtomicBoolean stop=new AtomicBoolean();
        work.put(p.getJobId(),stop);
        Runnable done=()->{
            if(work.remove(p.getJobId(),stop))jobFinished(p,false);
        };
        if(p.getJobId()==BriefAlarm.SCAN&&BriefCalendar.window(BriefCalendar.now())){
            BriefTasks.scan(c,false,stop::get,done);
        }else if(p.getJobId()==BriefAlarm.PREP && BriefCalendar.now().toLocalTime().isBefore(BriefCalendar.START)){
            BriefTasks.prepare(c,stop::get,done);
        }else{
            BriefTasks.io.execute(()->{
                try{
                    BriefTasks.catchUp(c);
                    if(p.getJobId()==BriefAlarm.REVIEW&&!stop.get()){
                        java.time.LocalDateTime at=BriefCalendar.now();
                        String error=BriefTasks.review(c);
                        if(!error.isEmpty())BriefTasks.message(c,error);
                        if(!stop.get()&&!at.toLocalTime().isBefore(java.time.LocalTime.of(15,12)))
                            BriefTasks.prefs(c).edit().putString("reviewed",at.toLocalDate().toString()).apply();
                    }
                }finally{
                    done.run();
                    BriefAlarm.schedule(c);
                }
            });
        }
        return true;
    }
    @Override public boolean onStopJob(JobParameters p){
        AtomicBoolean flag=work.remove(p.getJobId());
        if(flag!=null)flag.set(true);
        return flag!=null&&BriefAlarm.enabled(this)&&
                (p.getJobId()!=BriefAlarm.SCAN||BriefCalendar.window(BriefCalendar.now()));
    }
}
