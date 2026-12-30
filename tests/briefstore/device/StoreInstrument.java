package cn.investdesk.mobile;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import org.json.*;
import java.io.*;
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
    @Override public void onStart() {
        Bundle out = new Bundle();
        try {
            Context context = getTargetContext();
            check(BriefStore.list(context).length() == 0,"Use a fresh, standalone test installation");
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
