package cn.investdesk.mobile;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import org.json.*;
import java.io.*;
import java.time.*;
import java.util.concurrent.*;
import static cn.investdesk.mobile.BriefStoreTest.*;

/** Standalone test APK with its own database and explicit, isolated SAF tree.
 * No access to the portfolio app or any existing backup directory. */
public final class StoreInstrument extends Instrumentation {
    static final CountDownLatch ready = new CountDownLatch(1);
    static Uri tree;
    String folder;
    @Override public void onCreate(Bundle args) {
        folder = args.getString("folder");
        start();
    }
    // No SAF picker or system clock changes. Exercises the same SQLite transaction
    // used by a manual scan, with fixed simulated stocks and the device clock.
    private String supplements(Context context) throws Exception {
        LocalDateTime now = BriefCalendar.now();
        LocalDate today = now.toLocalDate();
        String live = "direct save outside supplement window";
        if (BriefCalendar.supplementWindow(now)) {
            JSONObject failure = failed(today,"missed");
            check(BriefStore.save(context,failure),"original missed issue");
            long revision = BriefStore.revision(context);
            check(!BriefStore.saveSupplement(context,failed(today,"insufficient"))
                    && BriefStore.revision(context)==revision,"failed retry is not final");
            String time = now.format(BriefCalendar.HMS);
            JSONObject report = supplement(today,time,now.getHour()>=15 ? "15:00:00" : time,new JSONObject());
            check(!BriefStore.save(context,report),"supplement requires separate path");
            JSONObject bad = new JSONObject(report.toString());
            bad.getJSONArray("picks").getJSONObject(0).put("quoteDate",today.minusDays(1).toString());
            try { BriefStore.saveSupplement(context,bad); throw new AssertionError("bad tick accepted"); }
            catch (IOException ok) { /* transaction must roll back */ }
            check(BriefStore.get(context,today.toString()).toString().equals(failure.toString())
                    && BriefStore.revision(context)==revision,"did not damage original");
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Callable<Boolean> save = () -> BriefStore.saveSupplement(context,new JSONObject(report.toString()));
                Future<Boolean> first = pool.submit(save), second = pool.submit(save);
                check(first.get() != second.get(),"only one concurrent save can win");
            } finally { pool.shutdownNow(); }
            JSONObject stored = BriefStore.get(context,today.toString());
            check(stored.getBoolean("supplement") && stored.getJSONObject("original").toString().equals(failure.toString())
                    && stored.getString("completed").compareTo(time)>=0 && BriefStore.revision(context)==revision+1
                    && !BriefStore.saveSupplement(context,report),"actual time, original, revision, duplicate");
            check(BriefStore.waiting(context).length()==1,"included in review queue");
            live = "concurrent same-day supplement and rollback";
        } else {
            check(!BriefStore.saveSupplement(context,supplement(today,"14:10:10","14:10:00",new JSONObject())),
                    "out-of-window save");
        }
        check(!BriefStore.saveSupplement(context,supplement(START,"14:22:00","14:21:05",bars())),
                "cannot backdate");
        JSONObject missed = failed(START,"timeout");
        check(BriefStore.save(context,missed),"prior timeout");
        JSONObject archived = supplement(START,"16:30:00","15:00:00",bars());
        BriefArchive file = BriefArchive.read(new ByteArrayInputStream(encode(archived)),NOW);
        long before = BriefStore.revision(context);
        check(BriefStore.importArchive(context,file,false).getInt("updated")==1
                && before==BriefStore.revision(context),"supplement preview is read-only");
        check(BriefStore.importArchive(context,file,true).getInt("updated")==1
                && BriefStore.importArchive(context,file,true).getInt("skipped")==1
                && BriefStore.revision(context)==before+1,"restore exactly once");
        BriefArchive stale = BriefArchive.read(new ByteArrayInputStream(encode(missed)),NOW);
        check(BriefStore.importArchive(context,stale,true).getInt("skipped")==1,"old backup cannot undo supplement");
        JSONObject restored = BriefStore.get(context,START.toString());
        check(restored.getJSONObject("original").toString().equals(missed.toString())
                && "done".equals(restored.getJSONArray("picks").getJSONObject(0).getJSONObject("review").getString("status")),
                "retained failure and complete review");
        return "PASS SQLite, " + live + ", restore, duplicate, audit, stale";
    }
    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            Context context = getTargetContext();
            check(BriefStore.list(context).length() == 0,"Use a fresh, standalone test installation");
            if ("supplement-only".equals(folder)) {
                out.putString("result",supplements(context));
                finish(Activity.RESULT_OK,out);
                return;
            }
            startActivitySync(new Intent(context,PickTreeActivity.class)
                    .putExtra("folder",folder).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            check(ready.await(180,TimeUnit.SECONDS) && tree != null,"choose temporary directory");
            String id = DocumentsContract.getTreeDocumentId(tree);
            check(id.equals("primary:Documents/"+folder),"unexpected folder");
            ContentResolver resolver = context.getContentResolver();
            Uri root = DocumentsContract.buildDocumentUriUsingTree(tree,id);
            BriefBackup.setFolder(context,tree);
            check(BriefBackup.status(context).getBoolean("configured"),"folder");
            JSONObject missed = new JSONObject("{date:'2026-12-24',completed:'14:10:00',"
                    + "status:'missed',reason:'无记录',picks:[]}");
            check(BriefStore.save(context,missed) && !BriefStore.save(context,missed),"insert only");
            check(BriefBackup.status(context).getBoolean("pending"),"pending");
            BriefBackup.backup(context);
            check(!BriefBackup.status(context).getBoolean("pending"),"write");
            JSONObject missing = bars();
            missing.remove(DAYS.get(2));
            Uri file = DocumentsContract.createDocument(resolver,root,"application/octet-stream","demo.idbrief");
            try (OutputStream stream = resolver.openOutputStream(file,"wt")) { stream.write(encode(issue(missing))); }
            check(BriefBackup.preview(context,file).getInt("added")==1,"preview");
            check(BriefStore.list(context).length()==1,"preview must not save");
            BriefBackup.restore(context,file);
            BriefBackup.restore(context,file);
            check(BriefStore.list(context).length()==2,"idempotent import");
            check(BriefReview.summary(BriefStore.list(context)).getInt("pending")==1,"pending T+7");
            try (OutputStream stream = resolver.openOutputStream(file,"wt")) { stream.write(encode(issue(bars()))); }
            try {
                BriefBackup.restore(context,file);
                throw new AssertionError("changed file imported without preview");
            } catch (IOException ok) {}
            check(BriefBackup.preview(context,file).getInt("updated")==1,"merge preview");
            BriefBackup.restore(context,file);
            check(BriefReview.summary(BriefStore.list(context)).getInt("done")==1,"verified T+7");
            try (OutputStream stream = resolver.openOutputStream(file,"wt")) { stream.write(encode(issue(missing))); }
            check(BriefBackup.preview(context,file).getInt("skipped")==1,"old record");
            BriefBackup.restore(context,file);
            check(BriefReview.summary(BriefStore.list(context)).getInt("done")==1,"no rollback");
            long before=BriefStore.revision(context);
            BriefStore.addComments(context,START.toString(),new JSONObject().put("sh600000","测试点评"));
            BriefStore.addComments(context,START.toString(),new JSONObject().put("sh600000","不应覆盖"));
            JSONObject stored=BriefStore.get(context,START.toString()).getJSONArray("picks").getJSONObject(0);
            check(BriefStore.revision(context)==before+1&&stored.getString("comment").equals("测试点评")
                    &&stored.getDouble("price")==10&&stored.getJSONObject("review").getString("status").equals("done"),
                    "comment only, no changes to the original selection");
            check(BriefBackup.status(context).getBoolean("pending"),"comment backup pending");
            BriefBackup.backup(context);
            try (OutputStream stream = resolver.openOutputStream(file,"wt")) { stream.write(55); }
            try { BriefBackup.preview(context,file); throw new AssertionError("corruption"); }
            catch (IOException ok) {}
            check(!BriefBackup.status(context).getBoolean("pending"),"latest written");
            resolver.releasePersistableUriPermission(tree,3);
            try { BriefBackup.backup(context); throw new AssertionError("permission"); }
            catch (IOException ok) {}
            check(BriefBackup.status(context).getBoolean("pending"),"revoke");
            check(BriefStore.get(context,START.toString())!=null,"original still readable");
            out.putString("result","PASS SQLite, SAF write/read, merge, duplicate, stale, corrupt, comment, revoked permission");
            finish(Activity.RESULT_OK,out);
        } catch (Throwable t) {
            out.putString("failure",android.util.Log.getStackTraceString(t));
            finish(Activity.RESULT_CANCELED,out);
        }
    }
}
