package cn.investdesk.mobile;

import android.app.*;
import android.content.*;
import android.os.*;

public final class BriefService extends Service {
    static final String CHANNEL="briefs";
    static final int PROGRESS=14101, RESULT=14102;
    private volatile boolean stopped;
    private boolean running;
    private int latestStart;
    private PowerManager.WakeLock wake;
    static boolean allowed(Context c){
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        NotificationChannel channel=nm.getNotificationChannel(CHANNEL);
        return nm.areNotificationsEnabled() && (channel==null || channel.getImportance()!=NotificationManager.IMPORTANCE_NONE);
    }
    private static Notification notification(Context c,String title,String message,boolean progress,String date) {
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"金股内参",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(c,progress?PROGRESS:RESULT,new Intent(c,MainActivity.class)
                .putExtra("issueDate",date)
                .setAction(BriefAlarm.FIRE).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_brief)
                .setContentTitle(title).setContentText(message).setContentIntent(open)
                .setOngoing(progress).setOnlyAlertOnce(true).setAutoCancel(!progress).build();
    }
    static void notifyResult(Context c,String msg,String date){
        try {if(allowed(c))
            c.getSystemService(NotificationManager.class).notify(RESULT,
                notification(c,"金股内参 · "+date+" · 试运行",msg,false,date));}
        catch(RuntimeException ignored){ /* A local result must still be backed up. */ }
    }
    @Override public void onCreate(){
        super.onCreate();
        try {
            startForeground(PROGRESS,notification(this,"金股内参 · 正在筛选","正在核对沪深行情和公告",true,BriefCalendar.today().toString()));
            wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"InvestDesk:Brief");
            wake.acquire(610000L);
        }catch(RuntimeException restricted){
            stopped=true;
            stopSelf();
            BriefAlarm.fallback(getApplicationContext());
        }
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        latestStart=id;
        if(stopped||running)return START_NOT_STICKY;
        running=true;
        boolean manual=intent!=null&&intent.getBooleanExtra("manual",false);
        String date=intent==null?null:intent.getStringExtra("supplementDate");
        Runnable done=()->new Handler(Looper.getMainLooper()).post(()->{
            running=false;
            stopSelfResult(latestStart);
        });
        if(date!=null)BriefTasks.supplement(getApplicationContext(),date,()->stopped,done);
        else BriefTasks.scan(getApplicationContext(),manual,()->stopped,done);
        return START_NOT_STICKY;
    }
    @Override public void onTimeout(int id,int type){stopped=true;stopSelf();}
    @Override public android.os.IBinder onBind(Intent intent){return null;}
    @Override public void onDestroy(){
        stopped=true;
        if(wake!=null&&wake.isHeld())wake.release();
        super.onDestroy();
    }
}
