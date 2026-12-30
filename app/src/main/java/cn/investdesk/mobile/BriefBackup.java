package cn.investdesk.mobile;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.time.LocalDateTime;

/** SAF document tree chosen by the user. No filesystem path or broad storage
 * permission. New copies are read back before rotating the last good copy. */
public final class BriefBackup {
    private BriefBackup() {}
    private static String previewFile, previewDigest;

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("brief-folder", Context.MODE_PRIVATE);
    }
    private static boolean granted(Context context, Uri tree) {
        for (UriPermission p : context.getContentResolver().getPersistedUriPermissions())
            if (tree.equals(p.getUri()) && p.isReadPermission() && p.isWritePermission()) return true;
        return false;
    }
    private static Uri directory(Uri tree) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    }
    public static synchronized void setFolder(Context context, Uri tree) throws IOException {
        try {
            if (tree == null || !DocumentsContract.isTreeUri(tree) || !granted(context, tree))
                throw new IOException("未获得备份文件夹读写授权，请重新选择");
            String label;
            try (Cursor cursor = context.getContentResolver().query(directory(tree),
                    new String[]{Document.COLUMN_DISPLAY_NAME,Document.COLUMN_FLAGS,Document.COLUMN_MIME_TYPE},
                    null,null,null)) {
                if (cursor == null || !cursor.moveToFirst() || !Document.MIME_TYPE_DIR.equals(cursor.getString(2))
                        || (cursor.getInt(1) & Document.FLAG_DIR_SUPPORTS_CREATE) == 0)
                    throw new IOException("请改选可写入的本地文件夹");
                label = cursor.getString(0);
            }
            SharedPreferences p = prefs(context);
            SharedPreferences.Editor e = p.edit();
            if (!tree.toString().equals(p.getString("tree",""))) e.clear();
            if (!e.putString("tree",tree.toString()).putString("folder",label)
                    .remove("error").remove("revision").commit()) throw new IOException("保存文件夹设置失败");
        } catch (RuntimeException e) { throw new IOException("无法访问备份文件夹，请重新选择", e); }
    }

    public static JSONObject status(Context context) {
        JSONObject result = new JSONObject();
        try {
            SharedPreferences p = prefs(context);
            String tree = p.getString("tree",""), error = p.getString("error","");
            boolean configured = !tree.isEmpty();
            if (configured && !granted(context, Uri.parse(tree))) error = "文件夹授权失效，请重新选择";
            return result.put("configured",configured).put("folder",p.getString("folder",""))
                    .put("last",p.getString("last","")).put("error",error)
                    .put("pending", configured && (!error.isEmpty() || BriefStore.revision(context) > p.getLong("revision",0)));
        } catch (JSONException | RuntimeException e) {
            try { result.put("pending",true).put("error","无法读取备份状态"); } catch (JSONException ignored) {}
            return result;
        }
    }
    private static BriefArchive read(ContentResolver resolver, Uri file) throws IOException {
        if (file == null || !"content".equals(file.getScheme())) throw new IOException("请选择内参备份文件");
        try (InputStream in = resolver.openInputStream(file)) {
            if (in == null) throw new IOException("文件不可用");
            return BriefArchive.read(in, BriefCalendar.now());
        } catch (IOException | RuntimeException e) {
            throw new IOException("备份文件已损坏、版本不符或没有读取权限", e);
        }
    }

    public static synchronized void backup(Context context) throws IOException {
        SharedPreferences p = prefs(context);
        String saved = p.getString("tree","");
        if (saved.isEmpty()) return;
        ContentResolver resolver = context.getContentResolver();
        Uri tree = Uri.parse(saved);
        try {
            if (!granted(context,tree)) throw new SecurityException();
            long rev = BriefStore.revision(context);
            if (rev == 0) return;
            if (rev == p.getLong("revision",-1) && p.getString("error","").isEmpty()) {
                // A file manager can remove or truncate the previous backup
                // independently of the app. Allow "back up now" to repair it.
                try {
                    Uri existing = Uri.parse(p.getString("latest",""));
                    if (p.getString("digest","").equals(read(resolver, existing).digest)) return;
                } catch (IOException ignored) { /* write a fresh copy below */ }
            }
            JSONArray rows = BriefStore.list(context);
            LocalDateTime now = BriefCalendar.now();
            String name = "InvestDesk-" + now.format(BriefArchive.STAMP).replace(' ', '-').replace(":","")
                    + "-" + rev + ".idbrief";
            Uri fresh = DocumentsContract.createDocument(resolver, directory(tree), "application/octet-stream", name);
            String latest = p.getString("latest",""), older = p.getString("older","");
            if (fresh == null || fresh.toString().equals(latest) || fresh.toString().equals(older))
                throw new IOException("文件夹不能建立新副本");
            String digest;
            try (OutputStream out = resolver.openOutputStream(fresh,"w")) {
                if (out == null) throw new IOException("不可写入");
                digest = BriefArchive.write(out, rows, now);
            }
            if (!digest.equals(read(resolver, fresh).digest)) throw new IOException("备份校验失败");
            String oldDigest = p.getString("olderDigest","");
            if (!p.edit().putString("latest",fresh.toString()).putString("digest",digest)
                    .putString("older",latest).putString("olderDigest",p.getString("digest",""))
                    .putLong("revision",rev).putString("last",BriefCalendar.now().format(BriefArchive.STAMP))
                    .remove("error").commit()) throw new IOException("保存备份信息失败");
            // Only prune our own third-generation file, never an imported,
            // replaced or user-modified document, or an unrelated sibling.
            if (!older.isEmpty() && !older.equals(latest) && !oldDigest.isEmpty()) {
                Uri old = Uri.parse(older);
                try {
                    if (oldDigest.equals(read(resolver, old).digest)) DocumentsContract.deleteDocument(resolver,old);
                } catch (IOException | RuntimeException ignored) { /* keep older copy */ }
            }
        } catch (IOException | RuntimeException e) {
            String message = e instanceof SecurityException ? "备份授权失效，请重新选择文件夹"
                    : "自动备份未完成，请检查文件夹权限与剩余空间";
            p.edit().putString("error",message).apply();
            throw new IOException(message, e);
        }
    }

    public static synchronized JSONObject preview(Context context, Uri file) throws IOException {
        previewFile = previewDigest = null;
        BriefArchive archive = read(context.getContentResolver(),file);
        JSONObject result = BriefStore.importArchive(context, archive, false);
        previewFile = file.toString();
        previewDigest = archive.digest;
        return result;
    }
    public static synchronized void restore(Context context, Uri file) throws IOException {
        if (file == null || !file.toString().equals(previewFile)) throw new IOException("请先预览要恢复的备份");
        BriefArchive archive = read(context.getContentResolver(),file);
        if (!archive.digest.equals(previewDigest)) throw new IOException("备份内容已改变，请重新预览");
        BriefStore.importArchive(context, archive, true);
        try { backup(context); }
        catch (IOException ignored) { /* import committed; status still says pending */ }
    }
}
