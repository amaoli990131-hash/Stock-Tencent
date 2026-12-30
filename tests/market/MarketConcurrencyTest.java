package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Separate JVM: the URL handler never opens a socket and cannot affect -Live. */
public final class MarketConcurrencyTest {
    private static final String A = "sh600519", B = "sz000001", C = "sh600000";
    private static final String AB = A + "," + B, BA = B + "," + A, AC = A + "," + C;
    private static final String FIRST = "20261230140001", NEXT = "20261230140232";
    private static final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private static final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    private static final ExecutorService callers = Executors.newFixedThreadPool(4);
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label + " requests=" + requests);
        checks++;
    }

    private static String quote(String id, String time) {
        String[] f = new String[58];
        Arrays.fill(f,"");
        f[1]="样本"; f[2]=id.substring(2); f[3]="101"; f[4]="100"; f[5]="99";
        f[6]="1000"; f[30]=time; f[32]="1"; f[33]="102"; f[34]="98"; f[37]="100";
        return "v_" + id + "=\"" + String.join("~",f) + "\";\n";
    }

    private static final class Reply {
        final CountDownLatch started = new CountDownLatch(1), release;
        final String text;
        Reply(String text, boolean block) {
            this.text = text;
            release = new CountDownLatch(block ? 1 : 0);
            replies.add(this);
        }
    }
    private static final class Fake extends HttpURLConnection {
        private Reply reply;
        Fake(URL url) { super(url); }
        @Override public int getResponseCode() throws IOException {
            String prefix = "https://qt.gtimg.cn/q=";
            if (!url.toString().startsWith(prefix)) throw new AssertionError("Unexpected endpoint "+url);
            requests.add(url.toString().substring(prefix.length()));
            reply = replies.poll();
            if (reply==null) throw new IOException("Unexpected extra request");
            reply.started.countDown();
            try {
                if (!reply.release.await(10,TimeUnit.SECONDS)) throw new IOException("Fixture timed out");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
            return reply.text==null ? 503 : 200;
        }
        @Override public InputStream getInputStream() throws IOException {
            return new ByteArrayInputStream(reply.text.getBytes("GBK"));
        }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
    }

    private static final class Scan {
        volatile Thread thread;
        volatile boolean interrupted;
        final Future<String> result;
        Scan(String ids) {
            result=callers.submit(() -> {
                thread=Thread.currentThread();
                String response=Market.scan(ids);
                interrupted=Thread.currentThread().isInterrupted();
                return response;
            });
        }
        String get() throws Exception { return result.get(4,TimeUnit.SECONDS); }
        void awaitJoin() throws Exception {
            // Wait until this caller is actually parked in FutureTask.get,
            // not just submitted. The fixture holds the owner throughout.
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            while (!result.isDone() && System.nanoTime()<end) {
                Thread t=thread;
                if (t!=null) {
                    boolean get=false, scan=false;
                    for (StackTraceElement e:t.getStackTrace()) {
                        if (e.getClassName().equals(FutureTask.class.getName()) && e.getMethodName().equals("get")) get=true;
                        if (e.getClassName().equals(Market.class.getName()) && e.getMethodName().equals("scan")) scan=true;
                    }
                    if (get && scan) return;
                }
                Thread.sleep(2);
            }
            throw new AssertionError("No waiting scan for identical set");
        }
    }
    private static void snapshot(String body, String ids, String time) throws Exception {
        JSONObject obj=new JSONObject(body);
        Set<String> pending=new HashSet<>(Arrays.asList(ids.split(",")));
        JSONArray rows=obj.getJSONArray("quotes");
        check(obj.getInt("total")==pending.size() && obj.getInt("received")==pending.size()
                && rows.length()==pending.size(),"complete snapshot");
        for (int i=0;i<rows.length();i++) {
            JSONObject row=rows.getJSONObject(i);
            check(pending.remove(row.getString("id")) && time.equals(row.getString("time")),"wrong symbol or stale tick");
        }
    }
    private static void sharing() throws Exception {
        Reply first=new Reply(quote(A,FIRST)+quote(B,FIRST),true);
        Scan owner=new Scan(AB);
        Scan joined;
        try {
            check(first.started.await(4,TimeUnit.SECONDS),"owner reached transport");
            joined=new Scan(BA);
            joined.awaitJoin();
            Scan interrupted=new Scan(BA);
            interrupted.awaitJoin();
            interrupted.thread.interrupt();
            check(new JSONObject(interrupted.get()).getInt("received")==0 && interrupted.interrupted,
                    "interrupted waiter should leave its own interrupt flag set");
            JSONObject other=new JSONObject(new Scan(AC).get());
            check(other.has("error") && other.getInt("received")==0 && other.getJSONArray("quotes").length()==0,
                    "different set must fail closed");
            check(requests.equals(Collections.singletonList(AB)) && !joined.result.isDone() && !owner.result.isDone(),
                    "one in-flight request survives waiter interruption");
        } finally { first.release.countDown(); }
        String shared=owner.get();
        check(shared.equals(joined.get()),"reversed list did not share the same snapshot");
        snapshot(shared,AB,FIRST);
        new Reply(quote(B,NEXT)+quote(A,NEXT),false);
        snapshot(new Scan(BA).get(),BA,NEXT);
        new Reply(quote(A,NEXT)+quote(C,NEXT)+quote(B,FIRST),false);
        snapshot(new Scan(AC).get(),AC,NEXT);
        check(requests.equals(Arrays.asList(AB,BA,AC)),"completed snapshots must not be reused");
    }
    private static void retry(boolean outage) throws Exception {
        requests.clear();
        Reply first=new Reply(outage ? null : quote(A,FIRST),true);
        new Reply(outage ? null : quote(B,FIRST),false);
        Scan owner=new Scan(AB);
        Scan joined;
        try {
            check(first.started.await(4,TimeUnit.SECONDS),"retry owner entered transport");
            joined=new Scan(BA);
            joined.awaitJoin();
        } finally { first.release.countDown(); }
        String body=owner.get();
        check(body.equals(joined.get()),"callers diverged during retry");
        check(requests.equals(Arrays.asList(AB,outage ? AB : B)),"one shared retry for missing codes only");
        if (outage) {
            JSONObject data=new JSONObject(body);
            check(data.getInt("received")==0 && data.getInt("total")==2
                    && data.getJSONArray("quotes").length()==0,"outage must not fabricate quotes");
        } else snapshot(body,AB,FIRST);
        new Reply(quote(B,NEXT)+quote(A,NEXT),false);
        snapshot(new Scan(BA).get(),BA,NEXT);
        check(requests.size()==3 && requests.get(2).equals(BA),"new caller must independently retry from scratch");
    }
    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> {
            if (!"https".equals(protocol) && !"http".equals(protocol)) return null;
            return new URLStreamHandler() {
                @Override protected URLConnection openConnection(URL u) { return new Fake(u); }
            };
        });
        try {
            sharing();
            retry(false);
            retry(true);
            check(replies.isEmpty(),"unused fixture response");
            System.out.println("Offline shared market scan checks passed: "+checks);
        } finally {
            callers.shutdownNow();
            if (!callers.awaitTermination(5,TimeUnit.SECONDS)) throw new AssertionError("Leaked scan caller");
        }
    }
}
