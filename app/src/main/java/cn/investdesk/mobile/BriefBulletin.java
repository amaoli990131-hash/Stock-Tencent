package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.SAXParserFactory;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;

/** Optional public industry news. This is never an issuer disclosure check.
 * The feed can represent 15:00 as 03:00. Require the original article's
 * 24-hour PubDate and matching title/source before using a release. */
public final class BriefBulletin {
    private BriefBulletin() {}
    private static final String FEED = "https://www.stats.gov.cn/sj/zxfb/rss.xml";
    private static final String SOURCE = "国家统计局";
    private static final Pattern ARTICLE = Pattern.compile(
            "https://www\\.stats\\.gov\\.cn/sj/zxfb/[0-9]{6}/t[0-9]{8}_[0-9]{1,12}\\.html");
    private static final Pattern META = Pattern.compile(
            "<meta\\s+name=\"(ArticleTitle|ContentSource|PubDate)\"\\s+content=\"([^\"<>]{1,256})\"\\s*/?>");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final int FEED_LIMIT = 256 * 1024, HEADER_LIMIT = 8192, LIMIT = 10;

    interface Header { String read(String url) throws Exception; }

    public static JSONArray fetch(LocalDate day) throws Exception {
        if (!day.equals(BriefCalendar.today())) return new JSONArray();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(18);
        String rss = prefix(FEED, FEED_LIMIT, deadline);
        return collect(day, rss, url -> prefix(url, HEADER_LIMIT, deadline), Clock.system(BriefCalendar.ZONE));
    }

    // Do not fetch a full multi-MB back catalogue or any embedded resources.
    private static String prefix(String url, int bytes, long deadline) throws Exception {
        if (!FEED.equals(url) && !ARTICLE.matcher(url).matches()) throw new IOException("资讯地址不匹配");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (left < 1) throw new IOException("统计局订阅超时");
        HttpURLConnection c = (HttpURLConnection)new URL(url).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout((int)Math.min(left, 4000));
            c.setReadTimeout((int)Math.min(left, 4500));
            c.setRequestProperty("User-Agent","InvestDesk/1.0 (Android)");
            if (c.getResponseCode() != 200) throw new IOException("统计局订阅暂不可用");
            try (InputStream in = c.getInputStream()) {
                byte[] block = new byte[bytes];
                int used = 0;
                while (used < bytes) {
                    int n = in.read(block, used, bytes-used);
                    if (n < 0) break;
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (System.nanoTime() >= deadline) throw new IOException("统计局订阅超时");
                    used += n;
                }
                return new String(block,0,used,StandardCharsets.UTF_8);
            }
        } finally { c.disconnect(); }
    }

    private static final class Feed extends DefaultHandler {
        final List<Map<String,String>> items = new ArrayList<>();
        Map<String,String> item;
        final StringBuilder value = new StringBuilder();
        int depth;
        @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("不允许引用外部文档");
        }
        @Override public void startElement(String uri,String local,String tag,Attributes attrs) throws SAXException {
            if (++depth > 12 || (depth == 1 && !"rss".equals(tag)) || (depth == 2 && !"channel".equals(tag)))
                throw new SAXException("订阅结构异常");
            if (depth == 3 && "item".equals(tag)) item = new HashMap<>();
            if (depth == 4) value.setLength(0);
        }
        @Override public void characters(char[] buf,int start,int len) {
            if (item != null && depth == 4 && value.length() < 512) value.append(buf,start,Math.min(len,512));
        }
        @Override public void endElement(String uri,String local,String tag) {
            if (item != null && depth == 4 && ("link".equals(tag) || "title".equals(tag) || "pubDate".equals(tag))) {
                if (item.put(tag,value.toString().trim()) != null) item = null;
            }
            if (depth == 3 && item != null) { items.add(item); item = null; }
            depth--;
        }
    }

    private static List<Map<String,String>> readItems(String rss) throws Exception {
        // Input is bounded and explicitly decoded UTF-8. Reject declarations
        // before dispatching to either Android's Expat or a desktop parser.
        int end = rss.lastIndexOf("</item>");
        if (rss.length()>FEED_LIMIT || end < 0 || rss.contains("<!DOCTYPE") || rss.contains("<!ENTITY"))
            return Collections.emptyList();
        String items = rss.substring(0,end+7)+"</channel></rss>";
        if (items.indexOf('\uFFFD') >= 0) return Collections.emptyList();
        Feed feed = new Feed();
        SAXParserFactory parser = SAXParserFactory.newInstance();
        parser.setValidating(false);
        parser.newSAXParser().parse(new InputSource(new StringReader(items)), feed);
        return feed.items;
    }

    private static LocalDateTime published(String header,String title,LocalDateTime rss) {
        Map<String,String> fields = new HashMap<>();
        Matcher m = META.matcher(header);
        while (m.find()) if (fields.put(m.group(1),m.group(2).trim()) != null) return null;
        if (!SOURCE.equals(fields.get("ContentSource")) || !title.equals(fields.get("ArticleTitle"))) return null;
        LocalDateTime exact = LocalDateTime.parse(fields.getOrDefault("PubDate",""),DATE);
        if (!rss.toLocalDate().equals(exact.toLocalDate())
                || !(rss.getHour()==exact.getHour() || (rss.getHour()<12 && rss.getHour()+12==exact.getHour()))
                || rss.getMinute()!=exact.getMinute() || exact.toLocalTime().equals(LocalTime.MIDNIGHT)) return null;
        return exact;
    }

    private static String stamp(LocalDateTime t) {
        if (t.getHour()==14 && t.getMinute()==0 && t.getSecond()==0 && t.getNano()>0) t=t.plusSeconds(1);
        return t.format(BriefCalendar.STAMP);
    }

    static JSONArray collect(LocalDate day,String rss,Header article,Clock clock) throws Exception {
        JSONArray result = new JSONArray();
        Set<String> urls = new HashSet<>();
        for (Map<String,String> item : readItems(rss)) {
            String url = item.getOrDefault("link",""), title = item.getOrDefault("title","");
            if (title.isEmpty() || title.length()>256 || !ARTICLE.matcher(url).matches() || urls.contains(url)) continue;
            try {
                LocalDateTime feed = LocalDateTime.parse(item.getOrDefault("pubDate",""),BriefCalendar.STAMP);
                if (feed.toLocalDate().isBefore(day.minusDays(2)) || feed.toLocalDate().isAfter(day)) continue;
                if (urls.size()>=LIMIT) break;
                urls.add(url);
                String header = article.read(url);
                LocalDateTime received = LocalDateTime.now(clock);
                LocalDateTime time = published(header,title,feed);
                LocalDateTime verified = LocalDateTime.now(clock);
                if (time==null || time.isAfter(received) || feed.isAfter(received) || verified.isBefore(received)
                        || !day.equals(received.toLocalDate()) || !day.equals(verified.toLocalDate())) continue;
                result.put(new JSONObject().put("provider",SOURCE).put("title",title).put("url",url)
                        .put("published",stamp(time)).put("received",stamp(received)).put("verified",stamp(verified)));
            } catch (DateTimeException | IOException unavailable) {
                // A single missing or ambiguous article cannot suppress other verified releases.
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            }
        }
        return result;
    }
}
