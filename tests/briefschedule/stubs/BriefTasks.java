package cn.investdesk.mobile;
import android.content.Context;
import java.util.*;
class BriefService {}
class BriefJob {}
class BriefTasks {
    static boolean busy;
    static boolean scanning() { return busy; }
    static void cancel() { busy = false; }
    static void reconcile(Context c) {}
    static void message(Context c,String text) { c.message = text; }
    static Prefs prefs(Context c) { return new Prefs(c.prefs); }
    static class Prefs {
        final Map<String,Object> values;
        Prefs(Map<String,Object> v) { values = v; }
        Prefs edit() { return this; }
        Prefs putString(String k,String v) { values.put(k,v); return this; }
        Prefs putBoolean(String k,boolean v) { values.put(k,v); return this; }
        String getString(String k,String d) { return (String) values.getOrDefault(k,d); }
        boolean getBoolean(String k,boolean d) { return (boolean) values.getOrDefault(k,d); }
        void apply() {}
    }
}
