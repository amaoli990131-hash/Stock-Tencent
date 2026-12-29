package cn.investdesk.mobile;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
public final class EventsTest {
    static void check(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }
    public static void main(String[] args) throws Exception {
        check(Events.stock("000001").equals("sz000001") && Events.stock("510300")==null, "ID");
        Map<String,Double> values=new HashMap<>(), prev=new HashMap<>();
        JSONObject row = new JSONObject("{'SECURITY_CODE':'600519','HOLD_TYPE':'A股','CHANGE_REASON':'竞价交易','CHANGE_SHARES':300}");
        Events.event("increase_holding", row, values);
        Events.event("increase_holding", row, values);
        Events.event("increase_holding", row.put("CHANGE_REASON","协议转让过户"), values);
        check(values.get("sh600519")==600,"holding");
        values.clear();
        Events.event("investor_investigation",row.put("SUM",80),values);
        Events.event("investor_investigation",row.put("SUM",40),values);
        check(values.get("sh600519")==80,"survey");
        values.clear();
        Events.event("institution_chasing",row.put("EXPLANATION","连续三个交易日").put("NET_BUY_AMT",50000),values);
        check(values.isEmpty(),"multi-day trade must be excluded");
        Events.event("institution_chasing",row.put("EXPLANATION","日换手率").put("NET_BUY_AMT",40000),values);
        check(values.get("sh600519")==40000,"single day");
        values.clear();
        row = new JSONObject("{'t':8193,'tm':143000,'c':'600519','i':'1000,11,0.1,11000'}");
        Map<String,Double> daily=new HashMap<>();
        Events.change(row,8193,prev,values,daily);
        Events.change(row.put("tm",142959),8193,prev,values,daily);
        Events.change(row.put("t",8194).put("tm",145109).put("i","100,11,0.1,1100"),8194,prev,values,daily);
        check(daily.get("sh600519")==20900, "all day flow");
        check(values.get("sh600519")==9900 && prev.get("sh600519")==11,"late flow");
        System.out.println("Event checks passed");
        if (args.length == 0) return;
        JSONObject response=new JSONObject(Events.load());
        JSONObject stocks=new JSONObject(new String(Files.readAllBytes(Paths.get(args[0])),StandardCharsets.UTF_8)).getJSONObject("stocks");
        JSONObject data=response.getJSONObject("data");
        Map<String,Integer> counts=new TreeMap<>();
        for (Iterator<?> it=data.keys();it.hasNext();) {
            String id=it.next().toString();
            if (!stocks.has(id)) {it.remove(); continue;}
            JSONObject signals=data.getJSONObject(id);
            for (Iterator<?> keys=signals.keys();keys.hasNext();) {
                String k=keys.next().toString();
                check(signals.getDouble(k)>0 && response.getJSONObject("dates").has(k),"invalid event");
                counts.merge(k,1,Integer::sum);
            }
        }
        System.out.println(response.getJSONObject("dates"));
        System.out.println(response.getJSONObject("errors"));
        System.out.println(counts);
        if (args.length > 1 && counts.size() >= 4)
            Files.write(Paths.get(args[1]),response.toString().getBytes(StandardCharsets.UTF_8));
    }
}
