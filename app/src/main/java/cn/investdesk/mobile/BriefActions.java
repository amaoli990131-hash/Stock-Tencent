package cn.investdesk.mobile;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.webkit.WebView;
import android.widget.Toast;
import java.io.*;
import java.time.LocalDateTime;
import org.json.*;

/** Gesture-only bridge for the bundled document. No JS interface or arbitrary URLs. */
final class BriefActions {
    private static final int FOLDER=701, RESTORE=702, NEWS=703, NOTIFY=704;
    private final Activity activity;
    private final Context app;
    private final WebView view;
    private boolean loaded,open;
    private String issueDate="";
    private final BroadcastReceiver updates=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){changed();}
    };
    BriefActions(Activity activity,WebView page){
        this.activity=activity;
        view=page;
        app=activity.getApplicationContext();
        IntentFilter filter=new IntentFilter("cn.investdesk.mobile.BRIEF_CHANGED");
        if(Build.VERSION.SDK_INT>=33)activity.registerReceiver(updates,filter,Context.RECEIVER_NOT_EXPORTED);
        else activity.registerReceiver(updates,filter);
    }
    void close(){loaded=false;activity.unregisterReceiver(updates);}
    void intent(Intent i){
        if(i!=null&&BriefAlarm.FIRE.equals(i.getAction())){
            open=true;
            String date=i.getStringExtra("issueDate");
            issueDate=date!=null&&date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")?date:"";
            i.setAction(Intent.ACTION_MAIN);
            if(loaded)ready();
        }
    }
    void ready(){
        loaded=true;
        if(open){
            open=false;
            view.evaluateJavascript("window.dispatchEvent(new CustomEvent('briefopen',{detail:{date:"+
                    JSONObject.quote(issueDate)+"}}))",null);
        }
    }
    void changed(){
        if(loaded&&!activity.isDestroyed())view.evaluateJavascript("window.dispatchEvent(new Event('briefchange'))",null);
    }
    void resume(){
        if(BriefAlarm.enabled(app)){
            BriefTasks.reconcile(app);
            if(BriefCalendar.window(BriefCalendar.now())&&!BriefTasks.scanning()){
                BriefTasks.io.execute(()->{
                    try{
                        if(BriefStore.get(app,BriefCalendar.today().toString())==null)
                            ui(()->{if(BriefAlarm.enabled(app))BriefAlarm.launch(app,false);});
                    }catch(IOException ignored){}
                });
            }
        }
        changed();
    }
    private void ui(Runnable run){
        activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed())run.run();});
    }
    private void say(String text){
        BriefTasks.message(app,text);
        ui(()->Toast.makeText(activity,text,Toast.LENGTH_LONG).show());
    }
    private void system(Intent i){
        try{activity.startActivity(i);}
        catch(RuntimeException e){say("无法打开此系统页面，请在手机设置中查看投研台权限。");}
    }
    private void exact(){
        if(BriefAlarm.exact(app)){say("已具备精确定时条件。");return;}
        system(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,Uri.parse("package:"+activity.getPackageName())));
    }
    private void notifySetting(){
        if(Build.VERSION.SDK_INT>=33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=0
                && !BriefTasks.prefs(app).getBoolean("requested",false)){
            BriefTasks.prefs(app).edit().putBoolean("requested",true).apply();
            activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFY);
        }else system(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,activity.getPackageName()));
    }
    private void picker(int mode){
        Intent i=new Intent(mode==FOLDER?Intent.ACTION_OPEN_DOCUMENT_TREE:Intent.ACTION_OPEN_DOCUMENT)
                .putExtra(Intent.EXTRA_LOCAL_ONLY,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(mode==FOLDER)i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        else i.addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try{activity.startActivityForResult(i,mode);}
        catch(RuntimeException e){say("系统文件选择器不可用。");}
    }
    void action(Uri u){
        if(u.getPathSegments().size()!=3)return;
        switch(u.getLastPathSegment()){
            case "enable":
                new AlertDialog.Builder(activity).setTitle("开启每日内参试运行？")
                        .setMessage("交易日约 13:40 准备数据，14:00 自动筛选，最晚重试至 14:10。锁屏时可能受省电策略限制。\n\n会联网读取沪深名单、行情、财报、东方财富公告索引和国家统计局公开信息。按标题与时间核对，不保证完整覆盖。只用于个人研究，不自动交易。\n\n可在设置中授权精确定时、通知和本地备份文件夹。")
                        .setNegativeButton("取消",null).setPositiveButton("开启试运行",(d,w)->{
                            BriefAlarm.enable(app,true);
                            LocalDateTime t=BriefCalendar.now();
                            if(BriefCalendar.window(t))BriefAlarm.launch(app,false);
                            changed();
                            if(!BriefAlarm.exact(app))exact();
                        }).show();
                break;
            case "disable":BriefAlarm.enable(app,false);changed();break;
            case "exact":exact();break;
            case "notify":notifySetting();break;
            case "folder":picker(FOLDER);break;
            case "backup":background(()->{
                if(!BriefBackup.status(app).optBoolean("configured")){ui(()->picker(FOLDER));return;}
                if(BriefStore.revision(app)==0){say("暂无记录，首期留档后将自动备份。");return;}
                BriefBackup.backup(app);say("已核对本地备份。");
            });break;
            case "restore":picker(RESTORE);break;
            case "prepare":
                BriefTasks.prepare(app,()->false,()->ui(this::changed));changed();break;
            case "run":BriefAlarm.launch(app,true);break;
            case "supplement":BriefAlarm.launchSupplement(app);break;
            case "news":
                new AlertDialog.Builder(activity).setTitle("导入本人核对的公告资料")
                        .setMessage("仅接受当日 14:00 前亲自核实的 JSON 文件。每只股票需填写代码、核查确认和公告清单。空清单代表你确认该股没有相关公告。\n\n格式示例（请用实际核查结果替换）\n"
                        +"{\"date\":\""+BriefCalendar.today()+"\",\"checks\":[{\"id\":\"shXXXXXX\",\"confirmed\":true,\"events\":[]}]}\n\n每条公告填 title、url（东方财富对应股票的公告详情页）、published（yyyy-MM-dd HH:mm:ss）。发布时间须在上一交易日 14:00 后且不晚于导入。时间按北京时间记录。")
                        .setNegativeButton("取消",null).setPositiveButton("选择文件",(d,w)->picker(NEWS)).show();
                break;
            case "source":background(()->{
                String date=u.getQueryParameter("date");
                if(date==null||!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return;
                JSONObject issue=BriefStore.get(app,date);
                if(issue==null)return;
                String url=issue.getJSONArray("picks").getJSONObject(Integer.parseInt(u.getQueryParameter("pick")))
                        .getJSONArray("sources").getJSONObject(Integer.parseInt(u.getQueryParameter("index"))).getString("url");
                if(BriefNews.allowed(url))ui(()->system(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)));
                else say("这条资料没有可核实的原文链接。");
            });break;
            default:break;
        }
    }
    interface Task{void run()throws Exception;}
    private void background(Task work){
        BriefTasks.io.execute(()->{
            try{work.run();}
            catch(Exception e){say(BriefTasks.safe(e,"操作未完成，请检查所选文件、格式与访问权限。"));}
            finally{ui(this::changed);}
        });
    }
    void result(int request,Intent data){
        Uri uri=data.getData();
        if(uri==null||!"content".equals(uri.getScheme()))return;
        if(request==FOLDER)background(()->{
            int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            app.getContentResolver().takePersistableUriPermission(uri,flags);
            BriefBackup.setFolder(app,uri);
            BriefBackup.backup(app);
            say("已设置自动备份文件夹。");
        });
        else if(request==NEWS)background(()->{
            try(InputStream in=app.getContentResolver().openInputStream(uri)){
                if(in==null)throw new IOException("无法打开核查文件。");
                BriefNews.importFile(app,in);
            }
            say("核查资料已导入，已留档的名单保持不变。");
        });
        else if(request==RESTORE)background(()->{
            JSONObject plan=BriefBackup.preview(app,uri);
            ui(()->new AlertDialog.Builder(activity).setTitle("恢复往期内参？")
                    .setMessage(plan.optString("from")+" 至 "+plan.optString("to")+" · 共 "+plan.optInt("count")+" 期\n"
                            +"新增 "+plan.optInt("added")+" 期，补充 "+plan.optInt("updated")+" 期，跳过 "+plan.optInt("skipped")+" 期。\n\n只导入你信任的备份。旧记录不会覆盖较新的复盘进度。")
                    .setNegativeButton("取消",null).setPositiveButton("确认导入",(d,w)->background(()->{
                        BriefBackup.restore(app,uri);say("内参已恢复，请核对自动备份文件夹。");
                    })).show());
        });
    }
}
