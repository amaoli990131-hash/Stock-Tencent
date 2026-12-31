package android.content;
public class Intent {
    public static final String ACTION_TIME_CHANGED = "android.intent.action.TIME_SET";
    public static final String ACTION_TIMEZONE_CHANGED = "android.intent.action.TIMEZONE_CHANGED";
    public static final String ACTION_BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED";
    String action;
    public Intent(Context c, Class<?> cls) {}
    public Intent setAction(String s) { action = s; return this; }
    public String getAction() { return action; }
    public Intent putExtra(String key, boolean value) { return this; }
    public String supplementDate;
    public Intent putExtra(String key, String value) {
        if ("supplementDate".equals(key)) supplementDate=value;
        return this;
    }
}
