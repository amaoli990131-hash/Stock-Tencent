package cn.investdesk.mobile;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.webkit.*;
import android.widget.FrameLayout;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/** Only packaged content is navigable. A fixed, local request router mediates every data request. */
public final class MainActivity extends Activity {
    private static final String HOST = "app.investdesk.invalid";
    private WebView page;
    private AppUpdates updates;
    private BriefActions brief;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        updates = new AppUpdates(this);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.WHITE);
        page = new WebView(this);
        brief = new BriefActions(this,page);
        brief.intent(getIntent());
        page.setBackgroundColor(Color.rgb(245,248,247));
        frame.addView(page, new FrameLayout.LayoutParams(-1,-1));
        View top = new View(this);
        top.setBackgroundColor(Color.rgb(16,16,22));
        frame.addView(top, new FrameLayout.LayoutParams(-1,0));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller!=null) controller.setSystemBarsAppearance(
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            frame.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) page.getLayoutParams();
                p.setMargins(i.left,i.top,i.right,i.bottom);
                page.setLayoutParams(p);
                top.getLayoutParams().height=i.top;
                top.requestLayout();
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(frame);
        WebSettings s=page.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportMultipleWindows(false);
        page.setOverScrollMode(View.OVER_SCROLL_NEVER);
        page.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v,String url) {
                if(("https://"+HOST+"/index.html").equals(url))brief.ready();
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u=r.getUrl();
                if (r.isForMainFrame() && r.hasGesture() && "https".equals(u.getScheme())
                        && HOST.equals(u.getAuthority()) && "GET".equals(r.getMethod())
                        && u.getPath()!=null && u.getPath().startsWith("/brief/action/")) {
                    brief.action(u);
                    return true;
                }
                if (r.isForMainFrame() && r.hasGesture()
                    && ("https://" + HOST + "/check-update").equals(r.getUrl().toString())) {
                    updates.check(false);
                }
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!"https".equals(u.getScheme()) || !HOST.equals(u.getAuthority()) || !"GET".equals(r.getMethod()))
                    return missing();
                try {
                    String path = u.getPath();
                    if ("/brief/state".equals(path)) {
                        return json(BriefTasks.state(getApplicationContext()).toString());
                    } else if ("/directory".equals(path)) {
                        return json(Universe.load());
                    } else if ("/series".equals(path)) {
                        try {
                            return new WebResourceResponse("application/octet-stream", null,
                                getAssets().open("history.bin"));
                        } catch (FileNotFoundException absent) { /* Legacy JSON snapshot below. */ }
                        // AAPT2 transparently expands .gz assets and drops the suffix.
                        InputStream data;
                        try { data=getAssets().open("history"); }
                        catch (FileNotFoundException e) {
                            data=new java.util.zip.GZIPInputStream(getAssets().open("history.gz"),65536);
                        }
                        return new WebResourceResponse("application/json","UTF-8",data);
                    } else if ("/daily".equals(path)) {
                        return json(Daily.fill(u.getQueryParameter("ids"),u.getQueryParameter("from"),u.getQueryParameter("to")));
                    } else if ("/factors".equals(path)) {
                        return json(Factors.load());
                    } else if ("/flows".equals(path)) {
                        return json(FundFlow.load(u.getQueryParameter("ids"),u.getQueryParameter("date")));
                    } else if ("/events".equals(path)) {
                        return json(Events.load());
                    } else if ("/extreme".equals(path)) {
                        return json(Extreme.load());
                    } else if (path!=null && path.matches("/(universe|events|factors|extreme)\\.json")) {
                        return new WebResourceResponse("application/json","UTF-8",getAssets().open(path.substring(1)));
                    } else if ("/scan".equals(path)) {
                        String ids = u.getQueryParameter("ids");
                        if (ids != null && ids.length() <= 63000) return json(Market.scan(ids));
                    } else if ("/quotes".equals(path)) {
                        String ids = u.getQueryParameter("ids");
                        if (ids != null && ids.length() <= 1620 && ids.matches("(?:sh|sz)[0-9]{6}(?:,(?:sh|sz)[0-9]{6}){0,179}"))
                            return json(Market.fetch(ids));
                    } else if ("/financial".equals(path)) {
                        String id = u.getQueryParameter("id");
                        if (id != null && id.matches("(?:sh6|sz[03])[0-9]{5}"))
                            return json(Market.financial(id));
                    } else if ("/history".equals(path)) {
                        String id = u.getQueryParameter("id");
                        if (id != null && id.matches("(?:sh|sz)[0-9]{6}"))
                            return json(Market.history(id));
                    } else if (path!=null && path.matches("/(index\\.html|(style|studio|brief)\\.css|(studio|app|charts|engine|strategy|series|technical|beginner|brief|guide)\\.js)")) {
                        String mime=path.endsWith(".js")?"application/javascript":path.endsWith(".css")?"text/css":"text/html";
                        return new WebResourceResponse(mime,"UTF-8",getAssets().open(path.substring(1)));
                    }
                } catch (Exception ignored) { return missing(); }
                return missing();
            }
        });
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::navigateBack);
        }
        page.loadUrl("https://" + HOST + "/index.html");
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain","UTF-8",404,"Unavailable",Collections.emptyMap(),
            new ByteArrayInputStream(new byte[0]));
    }
    private static WebResourceResponse json(String data) {
        return new WebResourceResponse("application/json","UTF-8",200,"OK",
            Collections.singletonMap("Cache-Control","no-store"),
            new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)));
    }
    private void navigateBack() {
        page.evaluateJavascript("window.onDeviceBack && window.onDeviceBack()", result -> {
            if (!"true".equals(result)) moveTaskToBack(true);
        });
    }
    @Override public void onBackPressed() { navigateBack(); }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        brief.intent(intent);
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if(result==RESULT_OK && data!=null)brief.result(request,data);
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        brief.changed();
    }
    @Override protected void onResume() {
        super.onResume();
        page.onResume();
        updates.resume();
        brief.resume();
        page.evaluateJavascript("if(window.resumeDesk)window.resumeDesk()",null);
    }
    @Override protected void onPause() {
        updates.pause();
        page.onPause();
        super.onPause();
    }
    @Override protected void onDestroy() {
        brief.close();
        updates.close();
        page.destroy();
        super.onDestroy();
    }
}
