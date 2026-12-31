package cn.investdesk.mobile;

import android.app.job.JobInfo;
import android.content.*;
import android.os.Build;
import java.time.*;
import static cn.investdesk.mobile.BriefAlarm.*;
import static cn.investdesk.mobile.BriefCalendar.*;

/** Deterministic policy checks. No device, network, or Android runtime. */
public final class ScheduleTest {
    static Instant instant;
    private static int assertions;
    private static final String MON = "2026-12-28", TUE = "2026-12-29";
    private static long epochOf(String day, String time) {
        return Instant.parse(day + "T" + time + "+08:00").toEpochMilli();
    }
    private static void at(String day,String time) {
        instant = Instant.ofEpochMilli(epochOf(day,time));
    }
    private static void check(boolean value,String desc) {
        if (!value) throw new AssertionError(desc + " at " + now());
        assertions++;
    }
    private static void jobAt(Context c,int id,String day,String time,int allowance) {
        JobInfo job = c.jobs.getPendingJob(id);
        long at = epochOf(day,time);
        check(job != null && job.getExtras().getLong("target") == at, "target " + id + " " + day + " " + time);
        check(job.delay == Math.max(0,at-instant.toEpochMilli()), "minimum delay " + id);
        check(job.deadline == job.delay + allowance*1000L, "deadline " + id);
    }
    private static void broadcast(Context c,String action) {
        new BriefAlarm().onReceive(c,new Intent(c,BriefAlarm.class).setAction(action));
    }
    private static Context enabledAt(String day,String time) {
        at(day,time);
        Context c = new Context();
        enable(c,true);
        return c;
    }

    private static void calendar() {
        at(MON,"13:59:59.999");
        check(today().toString().equals(MON) && !window(now()),"before open");
        at(MON,"14:00:00");
        check(window(now()),"inclusive start");
        at(MON,"14:09:59.999");
        check(window(now()) && nextSession(now()).equals(today()),"last millisecond");
        at(MON,"14:10:00");
        check(!window(now()) && nextSession(now()).toString().equals(TUE),"exclusive end");
        check(previous(LocalDate.parse("2026-10-08")).toString().equals("2026-09-30"),"national day");
        for (String[] pair : new String[][]{{"2026-10-01","2026-10-08"},{"2026-12-26",MON},
                {"2027-01-01","2027-01-04"},{"2027-02-05","2027-02-15"}}) {
            Context c = enabledAt(pair[0],"14:00:00");
            check(!window(now()) && c.alarm.at==epochOf(pair[1],"14:00:00"),"closed "+pair[0]);
            jobAt(c,PREP,pair[1],"13:40:00",240);
            broadcast(c,FIRE);
            check(c.launched == 0,"no holiday run");
        }
        Context c = enabledAt("2027-12-31","14:10:00");
        check(c.alarm.at == -1 && nextSession(now()) == null,"last known day");
        at("2028-01-03","13:30:00");
        schedule(c);
        check(c.jobs.jobs.isEmpty() && summary(c).contains("日历"),"unverified year");
    }
    private static void preparation() {
        for(String t : new String[]{"13:39:59","13:40:00","13:55:00"}) {
            Context c = enabledAt(MON,t);
            jobAt(c,PREP,MON,"13:40:00",240);
            jobAt(c,SCAN,MON,"14:01:20",45);
            jobAt(c,REVIEW,MON,"15:12:00",600);
            check(c.alarm.exact && c.alarm.at==epochOf(MON,"14:00:00"),"precise alarm");
            schedule(c);
            check(c.jobs.calls==3,"do not replace identical jobs");
            c.jobs.cancel(PREP);
            c.prefs.put("prepared",MON);
            schedule(c);
            check(c.jobs.getPendingJob(PREP)==null,"prepared today");
        }
    }
    private static void cutoffAndReview() {
        Context c = enabledAt(MON,"14:00:00");
        jobAt(c,SCAN,MON,"14:00:02",30);
        broadcast(c,FIRE);
        check(c.launched == 1,"launch during window");
        BriefTasks.busy = true;
        broadcast(c,FIRE);
        check(c.launched == 1,"suppress second active scan");
        BriefTasks.busy = false;
        at(MON,"14:09:59");
        schedule(c);
        check(c.jobs.calls == 2,"preserve existing fallback");
        c.prefs.put("last",MON);
        schedule(c);
        check(c.alarm.at == epochOf(TUE,"14:00:00") && summary(c).contains(TUE),"already archived");
        check(c.jobs.getPendingJob(REVIEW).getExtras().getLong("target")==epochOf(MON,"15:12:00"),
                "keep today's review while arming tomorrow");
        at(MON,"14:10:00");
        broadcast(c,FIRE);
        check(c.launched == 1,"late alarm rejected");
        launch(c,true);
        check(c.launched == 1,"late manual launch rejected");
        c = enabledAt(MON,"14:10:00");
        check(TUE.equals(c.prefs.get("cursor")),"late opt-in skips today");
        c = enabledAt(MON,"15:20:00");
        jobAt(c,REVIEW,MON,"15:12:00",600);
        c.prefs.put("reviewed",MON);
        schedule(c);
        jobAt(c,REVIEW,TUE,"15:12:00",600);
        check(c.alarm.at == epochOf(TUE,"14:00:00"),"next session");
    }
    private static void permissions() {
        Context c = enabledAt(MON,"13:20:00");
        c.alarm.permitted = false;
        schedule(c);
        check(!c.alarm.exact,"inexact fallback");
        jobAt(c,SCAN,MON,"14:00:00",45);
        c.alarm.permitted = true;
        c.alarm.revoked = true;
        schedule(c);
        check(!c.alarm.exact,"runtime permission race");
        c.alarm.revoked = false;
        c.alarm.permitted = false;
        Build.VERSION.SDK_INT = 26;
        schedule(c);
        check(c.alarm.exact,"pre-31 exact scheduling");
        Build.VERSION.SDK_INT = 36;
        c.jobs.jobs.clear();
        at(MON,"14:03:00");
        broadcast(c,"android.intent.action.BOOT_COMPLETED");
        check(c.launched == 0,"no foreground data sync from boot");
        jobAt(c,SCAN,MON,"14:03:01",30);
        c.restrict=true;
        at(MON,"14:04:00");
        broadcast(c,FIRE);
        jobAt(c,SCAN,MON,"14:04:01",30);
        check(!c.message.isEmpty(),"restricted fallback visible");
        enable(c,false);
        broadcast(c,FIRE);
        check(!enabled(c) && c.alarm.at==-1 && c.jobs.jobs.isEmpty() && c.launched==0,"disabled");
        c.jobs.reject=true;
        at(MON,"12:00:00");
        enable(c,true);
        check(c.message.contains("未能安排"),"show job rejection");
    }
    static void supplements() {
        Context c=new Context();
        for(String time:new String[]{"09:30:00","14:00:00","14:09:59.999"}) {
            at(MON,time);
            launchSupplement(c);
            check(!supplementWindow(now()) && c.launched==0,"no early supplement");
        }
        at(MON,"14:10:00");
        launchSupplement(c);
        check(supplementWindow(now()) && c.launched==1 && MON.equals(c.lastStart.supplementDate),
            "explicit supplement at cutoff without auto opt-in");
        check(!enabled(c) && c.jobs.jobs.isEmpty(),"manual action does not opt in or schedule retries");
        at(MON,"14:22:00");
        BriefTasks.busy=true;
        launchSupplement(c);
        check(c.launched==1,"one in-flight task");
        BriefTasks.busy=false;
        launchSupplement(c);
        check(c.launched==2 && MON.equals(c.lastStart.supplementDate),"14:22 manual attempt");
        at(MON,"23:59:59");
        launchSupplement(c);
        check(c.launched==3,"same-day after hours");
        at(TUE,"00:00:00");
        launchSupplement(c);
        check(c.launched==3,"no previous-date supplement");
        at("2027-01-01","14:22:00");
        launchSupplement(c);
        check(c.launched==3,"no holiday supplement");
        c=enabledAt(MON,"14:22:00");
        broadcast(c,FIRE);
        launch(c,true);
        check(c.launched==0,"no automatic late picks or late ordinary run");
        c.restrict=true;
        launchSupplement(c);
        check(c.launched==0 && c.message.contains("补选"),"report restriction");
        jobAt(c,SCAN,TUE,"14:01:20",45);
    }
    public static void main(String[] args) {
        calendar(); preparation(); cutoffAndReview(); permissions(); supplements();
        Context c=enabledAt(MON,"09:00:00");
        at(MON,"13:30:00");
        broadcast(c,"android.intent.action.TIME_SET");
        jobAt(c,PREP,MON,"13:40:00",240);
        jobAt(c,REVIEW,MON,"15:12:00",600);
        System.out.println("Brief schedule: "+assertions+" offline assertions passed");
    }
}
