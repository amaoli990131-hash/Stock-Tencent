package cn.investdesk.mobile;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Separate from regenerable quote caches. Each date has one immutable
 * selection and a set of independently updatable, verified review bars. */
public final class BriefStore extends SQLiteOpenHelper {
    private static BriefStore instance;
    static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    private BriefStore(Context context) {
        super(context.getApplicationContext(), "briefs.db", null, 1);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE issues(day TEXT PRIMARY KEY NOT NULL, body TEXT NOT NULL,"
                + " waiting INTEGER NOT NULL, revision INTEGER NOT NULL, checked INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("内参数据库版本暂不支持，请保留原数据");
    }
    private static synchronized SQLiteDatabase db(Context context) {
        if (instance == null) instance = new BriefStore(context);
        return instance.getWritableDatabase();
    }

    static boolean beforeDeadline(LocalDate date, LocalDateTime time) {
        return time.toLocalDate().equals(date) && time.getHour() == 14 && time.getMinute() < 10;
    }
    static void expire(JSONObject issue) throws JSONException {
        issue.put("status", "timeout").put("picks", new JSONArray()).put("eligible", 0)
                .put("completed", "14:10:00").put("reason", "14:10 前未能完成定时筛选和留档。");
    }

    // A completed screen with zero eligible stocks is a valid result. Never
    // re-run it to fish for different candidates later in the day.
    static boolean failedIssue(JSONObject issue) {
        String status = issue.optString("status");
        JSONArray picks = issue.optJSONArray("picks");
        return ("missed".equals(status) || "timeout".equals(status) || "insufficient".equals(status))
                && !issue.optBoolean("supplement") && !issue.has("original") && !issue.optBoolean("demo")
                && picks != null && picks.length() == 0;
    }
    static boolean canSupplement(JSONObject existing, LocalDateTime now) {
        return BriefCalendar.supplementWindow(now)
                && (existing == null || (failedIssue(existing)
                    && now.toLocalDate().toString().equals(existing.opt("date"))));
    }

    private static int waitingFlag(JSONObject issue) throws JSONException {
        JSONArray picks = issue.getJSONArray("picks");
        for (int i = 0; i < picks.length(); i++) {
            if (!"done".equals(picks.getJSONObject(i).getJSONObject("review").getString("status"))) return 1;
        }
        return 0;
    }
    private static void insert(SQLiteDatabase db, JSONObject issue) throws JSONException {
        db.execSQL("INSERT INTO issues(day,body,waiting,revision,checked) VALUES(?,?,?,1,0)",
                new Object[]{issue.getString("date"),issue.toString(),waitingFlag(issue)});
    }
    private static void revise(SQLiteDatabase db, JSONObject issue) throws JSONException {
        db.execSQL("UPDATE issues SET body=?,waiting=?,revision=revision+1,checked=? WHERE day=?",
                new Object[]{issue.toString(),waitingFlag(issue),System.currentTimeMillis(),issue.getString("date")});
    }
    public static boolean save(Context context, JSONObject value) throws IOException {
        return save(context, value, false);
    }
    public static boolean saveSupplement(Context context, JSONObject report) throws IOException {
        return save(context, report, true);
    }
    private static boolean save(Context context, JSONObject value, boolean supplement) throws IOException {
        try {
            JSONObject issue = new JSONObject(value.toString());
            LocalDate date = LocalDate.parse(issue.getString("date"));
            if (issue.optBoolean("demo") || !"trial".equals(issue.optString("mode", "trial")))
                throw new IOException("演示数据不可写入往期内参");
            String status = issue.getString("status");
            boolean timed = "published".equals(status) || "empty".equals(status);
            if (issue.has("original") || (!supplement && issue.optBoolean("supplement"))
                    || (supplement && !timed)) return false;
            SQLiteDatabase db = db(context);
            db.beginTransaction();
            try {
                JSONObject existing = read(db, date.toString());
                LocalDateTime now = BriefCalendar.now();
                if (supplement) {
                    if (!date.equals(now.toLocalDate()) || !canSupplement(existing, now)) return false;
                    issue.put("supplement", true).put("completed", now.format(CLOCK));
                    if (existing != null) issue.put("original", existing);
                } else {
                    if (existing != null) return false;
                    if (date.isAfter(now.toLocalDate()) || !BriefCalendar.trading(date)
                            || (timed && now.isBefore(date.atTime(14, 0)))) throw new IOException("尚未到交易日出刊时间");
                    if (timed && !beforeDeadline(date, now)) expire(issue);
                    else if (timed || issue.optString("completed").isEmpty()) issue.put("completed", now.format(CLOCK));
                }
                issue.put("mode", "trial");
                JSONArray picks = issue.getJSONArray("picks");
                for (int i = 0; i < picks.length(); i++) {
                    JSONObject pick = picks.getJSONObject(i);
                    pick.put("review", BriefReview.calculate(pick.getDouble("price"), BriefReview.dates(date),
                            date, new JSONObject()));
                }
                BriefArchive.validate(issue, now);
                if (existing == null) insert(db, issue);
                else revise(db, issue);
                // A write can block on I/O. Do not expose its provisional
                // picks before the final wall-clock check in this transaction.
                if (supplement) {
                    LocalDateTime end = BriefCalendar.now();
                    if (end.isBefore(now) || !end.toLocalDate().equals(date)) return false;
                } else if (timed && !beforeDeadline(date, BriefCalendar.now())) {
                    expire(issue);
                    revise(db, issue);
                }
                db.setTransactionSuccessful();
                return true;
            } finally { db.endTransaction(); }
        } catch (JSONException | RuntimeException e) {
            throw new IOException("无法保存内参，请检查数据与手机剩余空间", e);
        }
    }

    private static JSONObject read(SQLiteDatabase db, String date) throws JSONException {
        try (Cursor c = db.rawQuery("SELECT body FROM issues WHERE day=?", new String[]{date})) {
            return c.moveToFirst() ? new JSONObject(c.getString(0)) : null;
        }
    }
    public static JSONObject get(Context context, String date) throws IOException {
        try { return read(db(context), date); }
        catch (JSONException | RuntimeException e) { throw new IOException("读取当期内参失败", e); }
    }
    private static JSONArray query(Context context, String order) throws IOException {
        try (Cursor c = db(context).rawQuery("SELECT body FROM issues " + order, null)) {
            JSONArray out = new JSONArray();
            while (c.moveToNext()) out.put(new JSONObject(c.getString(0)));
            return out;
        } catch (JSONException | RuntimeException e) { throw new IOException("读取往期内参失败", e); }
    }
    public static JSONArray list(Context context) throws IOException {
        return query(context, "ORDER BY day DESC");
    }
    static JSONArray waiting(Context context) throws IOException {
        // Give new editions priority and rotate overdue gaps to avoid starvation.
        return query(context, "WHERE waiting=1 ORDER BY checked,day DESC LIMIT 16");
    }
    static long revision(Context context) {
        return DatabaseUtils.longForQuery(db(context),"SELECT COALESCE(SUM(revision),0) FROM issues",null);
    }
    /** Only fill absent commentary on a committed pick. Never rewrite selection fields. */
    static void addComments(Context context,String date,JSONObject comments) throws IOException {
        if(comments.length()==0)return;
        try {
            SQLiteDatabase db=db(context);
            db.beginTransaction();
            try {
                JSONObject issue=read(db,date);
                if(issue==null||!"published".equals(issue.optString("status")))return;
                JSONArray picks=issue.getJSONArray("picks");
                boolean changed=false;
                for(int i=0;i<picks.length();i++){
                    JSONObject p=picks.getJSONObject(i);
                    String text=comments.optString(p.getString("id"),"");
                    if(!p.has("comment")&&!text.isEmpty()&&text.length()<=1024){
                        p.put("comment",text);
                        changed=true;
                    }
                }
                if(changed)revise(db,issue);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        } catch (JSONException | RuntimeException e) { throw new IOException("未能补充点评",e); }
    }
    static boolean review(Context context, JSONObject patch, LocalDate through) throws IOException {
        try {
            SQLiteDatabase db = db(context);
            db.beginTransaction();
            try {
                String date = patch.getString("date");
                JSONObject original = read(db, date);
                if (original == null) return false;
                boolean changed = BriefReview.merge(original, patch, through);
                if (changed) revise(db, original);
                else db.execSQL("UPDATE issues SET checked=? WHERE day=?", new Object[]{System.currentTimeMillis(),date});
                db.setTransactionSuccessful();
                return changed;
            } finally { db.endTransaction(); }
        } catch (JSONException | RuntimeException e) { throw new IOException("复盘记录未能保存", e); }
    }

    /** Preview uses exactly the same merge rules as the all-or-nothing import. */
    static JSONObject importArchive(Context context, BriefArchive file, boolean apply) throws IOException {
        try {
            SQLiteDatabase db = db(context);
            db.beginTransaction();
            try {
                int added = 0, updated = 0;
                LocalDateTime now = BriefCalendar.now();
                for (JSONObject item : file.entries) {
                    String date = item.getString("date");
                    JSONObject here = read(db, date);
                    if (here == null) {
                        if (apply) insert(db, item);
                        added++;
                    } else if (item.optBoolean("supplement") && failedIssue(here)
                            && here.getString("completed").compareTo(item.getString("completed")) <= 0) {
                        // Restore the completed screen over an older failure-only
                        // backup. Never replace a valid selection or drop its audit.
                        JSONObject restored = new JSONObject(item.toString()).put("original", here);
                        BriefArchive.validate(restored, now);
                        if (apply) revise(db, restored);
                        updated++;
                    } else if (!date.equals(now.toLocalDate().toString())
                            && BriefReview.merge(here, item, BriefReview.lastClose(now))) {
                        if (apply) revise(db, here);
                        updated++;
                    }
                }
                int count = file.entries.size();
                JSONObject result = new JSONObject().put("count", count).put("from", file.from)
                        .put("to", file.to).put("created", file.created).put("added", added)
                        .put("updated", updated).put("skipped", count - added - updated);
                db.setTransactionSuccessful();
                return result;
            } finally { db.endTransaction(); }
        } catch (JSONException | RuntimeException e) { throw new IOException("备份无法导入，请检查文件和本机空间", e); }
    }
}
