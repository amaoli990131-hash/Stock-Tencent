package android.app;
import android.content.*;
public class PendingIntent {
    public static final int FLAG_IMMUTABLE = 1, FLAG_UPDATE_CURRENT = 2;
    public static PendingIntent getBroadcast(Context c, int id, Intent i, int flags) { return new PendingIntent(); }
}
