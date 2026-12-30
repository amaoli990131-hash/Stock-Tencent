package android.app;
public class AlarmManager {
    public static final int RTC_WAKEUP = 0;
    public long at = -1;
    public boolean exact, permitted = true, revoked;
    public boolean canScheduleExactAlarms() { return permitted; }
    public void setExactAndAllowWhileIdle(int type, long target, PendingIntent pi) {
        if (revoked) throw new SecurityException();
        exact = true;
        at = target;
    }
    public void setAndAllowWhileIdle(int type, long target, PendingIntent pi) {
        exact = false;
        at = target;
    }
    public void cancel(PendingIntent pi) { at = -1; }
}
