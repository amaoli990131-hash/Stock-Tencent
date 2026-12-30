package cn.investdesk.mobile;

import java.time.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

public final class BriefBulletinTest {
    static final LocalDate DAY = LocalDate.of(2026,12,30);
    static final String URL = "https://www.stats.gov.cn/sj/zxfb/202612/t20261229_1966200.html";
    static final String STAMP = "2026-12-29 03:00:03";
    static final String HEADER = "<meta name=\"ArticleTitle\" content=\"示例统计\"><meta name=\"ContentSource\" content=\"国家统计局\"><meta name=\"PubDate\" content=\"2026/12/29 15:00\">";
    static final Clock NOW = Clock.fixed(DAY.atTime(13,50).atZone(BriefCalendar.ZONE).toInstant(),BriefCalendar.ZONE);
    static String item(String url, String date) {
        return "<item><title><![CDATA[示例统计]]></title><link>"+url+"</link><pubDate>"+date+"</pubDate></item>";
    }
    static String feed(String body) { return "<rss><channel>"+body+"</channel></rss>"; }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static void ignore(String item, String head) throws Exception {
        check(BriefBulletin.collect(DAY,feed(item),url->head,NOW).length()==0);
    }
    public static void main(String[] args) throws Exception {
        String good=item(URL,STAMP);
        AtomicInteger reads=new AtomicInteger();
        JSONArray rows=BriefBulletin.collect(DAY,feed(good+good),url->{
            check(url.equals(URL)); reads.incrementAndGet(); return HEADER;
        },NOW);
        check(rows.length()==1 && reads.get()==1);
        JSONObject row=rows.getJSONObject(0);
        check(row.getString("published").equals("2026-12-29 15:00:00"));
        check(row.getString("received").equals("2026-12-30 13:50:00"));
        check(row.getString("verified").equals(row.getString("received")));
        check(row.getString("url").equals(URL)&&row.getString("provider").equals("国家统计局"));
        check(row.getString("title").equals("示例统计"));
        for(String bad:new String[]{"",feed(""),"<!DOCTYPE rss SYSTEM \"https://invalid.test/x\">"+feed(good),
            feed(item(URL+"?x=1",STAMP)),feed(item(URL.replace("https:","http:"),STAMP)),
            feed(item(URL.replace("gov.cn","gov.cn.example"),STAMP)),feed(item(URL.replace("zxfb",".."),STAMP)),
            feed(item(URL,"2026-12-27 14:32:30")),feed(item(URL,"2026-12-31 08:30:00")),feed(item(URL,"2026-12-29"))}) {
            check(BriefBulletin.collect(DAY,bad,url->{throw new AssertionError("Unexpected article request");},NOW).length()==0);
        }
        ignore(good,HEADER.replace("统计局","测试局"));
        ignore(good,HEADER.replace("示例统计","另一篇"));
        ignore(good,HEADER.replace("15:00","13:00"));
        ignore(item(URL,"2026-12-29 15:00:00"),HEADER.replace("15:00","03:00"));
        ignore(item(URL,"2026-12-30 13:50:59"),HEADER.replace("12/29 15:00","12/30 13:50"));
        ignore(good,HEADER.replace("15:00",""));
        ignore(item(URL,"2026-12-30 03:00:03"),HEADER.replace("12/29","12/30"));
        String missing=URL.replace("1966200","1966201");
        check(BriefBulletin.collect(DAY,feed(item(missing,STAMP)+good),url->{
            if(url.equals(missing))throw new java.io.IOException("offline"); return HEADER;
        },NOW).length()==1);
        JSONArray late=BriefBulletin.collect(DAY,feed(good),url->HEADER,
                Clock.fixed(DAY.atTime(14,0,0,1).atZone(BriefCalendar.ZONE).toInstant(),BriefCalendar.ZONE));
        check(late.getJSONObject(0).getString("verified").endsWith("14:00:01"));
        System.out.println("BriefBulletin offline checks passed.");
        if(args.length>0) {
            JSONArray live=BriefBulletin.fetch(BriefCalendar.today());
            System.out.println("Live verified items: "+live.length());
            for(int i=0;i<live.length();i++){
                JSONObject obj=live.getJSONObject(i);
                check(obj.getString("url").startsWith("https://www.stats.gov.cn/sj/zxfb/"));
                check(obj.getString("published").compareTo(obj.getString("received"))<=0);
                System.out.println(obj.getString("published")+" "+obj.getString("url"));
            }
        }
    }
}
