package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Read-only announcement index. The provider's display time is not an
 * exchange publication certificate. A targeted query sends just one public
 * stock code. It never requests a PDF or sends any account information. */
public final class BriefDisclosure {
    private BriefDisclosure() {}
    private static final String HOST = "https://np-anotice-stock.eastmoney.com/api/security/ann";
    private static final int SIZE = 100, MAX_PAGES = 60, MAX_BYTES = 1024 * 1024;
    private static final int HISTORY_DAYS = 60;
    private static final Pattern ART = Pattern.compile("AN[0-9]{18}");
    private static final Pattern SH = Pattern.compile("(?:60[0135]|688)[0-9]{3}");
    private static final Pattern SZ = Pattern.compile("(?:00[0123]|30[012])[0-9]{3}");
    private static final Pattern TITLE_LETTER = Pattern.compile("\\p{L}");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static long next;

    interface Pages { JSONObject page(int number) throws Exception; }

    private static void require(boolean ok) throws IOException {
        if (!ok) throw new IOException("公告索引不完整或已变化");
    }

    public static JSONObject fetch(LocalDate day) throws Exception {
        if (!day.equals(BriefCalendar.today()) || !BriefCalendar.trading(day))
            throw new IOException("仅可核对本交易日的公告索引");
        if (!BUSY.compareAndSet(false,true)) throw new IOException("正在核对公告索引");
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
            return collect(day, number -> get(day, day.plusDays(1), null, number, deadline), Clock.system(BriefCalendar.ZONE));
        } catch (JSONException | DateTimeException malformed) {
            throw new IOException("公告索引格式或日期异常");
        } finally { BUSY.set(false); }
    }

    // Include enough history to positively identify a quiet issuer, and the
    // next trading day because nominal dates can be later than display_time.
    // 'at' is a start time, never a timestamp to assign to new evidence.
    static JSONObject individual(String id, LocalDateTime at) throws Exception {
        Clock clock=Clock.system(BriefCalendar.ZONE);
        if (!BUSY.compareAndSet(false,true)) throw new IOException("正在核对公告索引");
        try {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
            LocalDate day=at.toLocalDate();
            JSONObject snapshot=individual(id,at,
                    page -> get(day.minusDays(HISTORY_DAYS), BriefCalendar.next(day), id, page, deadline), clock);
            require(System.nanoTime()<deadline);
            return snapshot;
        } catch (JSONException | DateTimeException malformed) {
            throw new IOException("个股公告索引格式或日期异常");
        } finally { BUSY.set(false); }
    }

    static JSONObject individual(String id, LocalDateTime at, Pages source, Clock clock) throws Exception {
        LocalDate day=at.toLocalDate();
        LocalDateTime now=LocalDateTime.now(clock);
        require(id!=null && id.length()==8 && (id.startsWith("sh") && SH.matcher(id.substring(2)).matches()
                || id.startsWith("sz") && SZ.matcher(id.substring(2)).matches()));
        require(now.toLocalDate().equals(day) && !now.isBefore(at) && BriefCalendar.trading(day)
                && BriefCalendar.next(day)!=null);
        return collect(day, source, clock, id, now);
    }

    private static JSONObject get(LocalDate start, LocalDate end, String id, int page, long deadline) throws Exception {
        long wait = next - System.nanoTime();
        if (wait > 0) {
            if (wait > TimeUnit.SECONDS.toNanos(2)) throw new IOException("公告索引暂时限制访问");
            TimeUnit.NANOSECONDS.sleep(wait);
        }
        long now = System.nanoTime();
        if (now >= deadline) throw new IOException("公告核对超时");
        next = now + TimeUnit.SECONDS.toNanos(1);
        URL url = new URL(HOST + "?sr=-1&page_size=" + SIZE + "&page_index=" + page
                + "&ann_type=A" + (id==null ? "" : "&stock_list="+id.substring(2))
                + "&begin_time=" + start + "&end_time=" + end);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setConnectTimeout(id==null ? 4500 : 2500);
            connection.setReadTimeout(id==null ? 6500 : 3500);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "InvestDesk/1.0 (Android)");
            connection.setRequestProperty("Accept", "application/json");
            int status = connection.getResponseCode();
            if (status == 403 || status == 429) {
                next = System.nanoTime() + TimeUnit.HOURS.toNanos(24);
                throw new IOException("公告索引拒绝访问或限流，已停止请求");
            }
            if (status != 200 || connection.getContentLengthLong() > MAX_BYTES)
                throw new IOException("公告索引无法读取");
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream data = new ByteArrayOutputStream()) {
                int n;
                byte[] buf = new byte[16384];
                while ((n = in.read(buf)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    require(data.size()+n <= MAX_BYTES && System.nanoTime() < deadline);
                    data.write(buf,0,n);
                }
                String text = new String(data.toByteArray(), StandardCharsets.UTF_8);
                require(!text.contains("\uFFFD"));
                return new JSONObject(text);
            }
        } finally { connection.disconnect(); }
    }

    private static int integer(JSONObject obj, String field) throws IOException {
        String value = obj.optString(field,"");
        require(value.matches("[0-9]{1,7}"));
        return Integer.parseInt(value);
    }

    private static JSONObject checkedPage(JSONObject result, int index, int expected) throws Exception {
        require(result != null && (Boolean.TRUE.equals(result.opt("success")) || "1".equals(result.optString("success"))));
        JSONObject page = result.getJSONObject("data");
        int count = integer(page,"total_hits");
        require(count > 0 && count <= SIZE * MAX_PAGES && (expected < 0 || count == expected)
                && integer(page,"page_index") == index && integer(page,"page_size") == SIZE
                && page.getJSONArray("list").length() == Math.min(SIZE, count - (index - 1)*SIZE));
        return page;
    }

    // optString would turn a malformed JSON object, number or boolean into
    // apparent evidence. Recheck cached and manually supplied titles as well.
    static String titleText(Object raw) {
        if (!(raw instanceof String)) return "";
        String text = ((String)raw).trim();
        if (text.length() > 512 || !TITLE_LETTER.matcher(text).find() || CONTROL.matcher(text).find()
                || (text.startsWith("{") && text.endsWith("}"))
                || (text.startsWith("[") && text.endsWith("]"))
                || "null".equalsIgnoreCase(text) || "true".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text))
            return "";
        return text;
    }

    private static LocalDateTime displayTime(String time) {
        try {
            if (time.length()==19) return LocalDateTime.parse(time,BriefCalendar.STAMP);
            if (time.length()!=23 || !time.substring(19).matches("[:.][0-9]{3}")) return null;
            return LocalDateTime.parse(time.substring(0,19), BriefCalendar.STAMP)
                    .plusNanos(Integer.parseInt(time.substring(20))*1000000L);
        } catch (DateTimeException invalid) { return null; }
    }

    private static Set<String> symbols(JSONArray codes, Set<String> unknown) throws Exception {
        require(codes.length()>0 && codes.length()<=128);
        Set<String> found = new LinkedHashSet<>();
        for (int i=0; i<codes.length(); i++) {
            JSONObject code = codes.getJSONObject(i);
            String kind = code.optString("ann_type","");
            // Some A-share listings also contain index entries such as
            // Shanghai's 000001. It must never be mapped to Shenzhen 000001.
            if (Arrays.asList(kind.split(",")).contains("Index")) continue;
            String raw = code.optString("stock_code","");
            String market = code.optString("market_code","");
            if (!kind.isEmpty() && !Arrays.asList(kind.split(",")).contains("A")) continue;
            // This feed mixes WA identifiers (e.g. A22350) into ann_type=A.
            // They cannot identify a listed six-digit SH/SZ share. Still check
            // all other symbols attached to this same announcement.
            if (Arrays.asList(kind.split(",")).contains("WA") && raw.matches("A[0-9]{5}")) continue;
            require(raw.matches("[0-9]{6}"));
            boolean sh = SH.matcher(raw).matches();
            if (!sh && !SZ.matcher(raw).matches()) {
                // Beijing A-shares and other boards excluded by Universe.
                require(raw.matches("(?:[48][0-9]{5}|920[0-9]{3}|689[0-9]{3})"));
                continue;
            }
            String id = (sh ? "sh" : "sz") + raw;
            if (!(sh ? "1" : "0").equals(market)) unknown.add(id);
            else found.add(id);
        }
        return found;
    }

    private static String stamp(LocalDateTime date) {
        // Do not backdate a receipt at 14:00:00.001 to the decision cutoff.
        if (date.getHour()==14 && date.getMinute()==0 && date.getSecond()==0 && date.getNano()>0)
            date = date.plusSeconds(1);
        return date.format(BriefCalendar.STAMP);
    }

    // The index can move display_time by milliseconds on repeated reads, even
    // across a second boundary. Never tolerate a change in owner, order, title,
    // or eligibility. Retain the first observation and its original timestamp.
    private static boolean stableHead(String saved,JSONArray rows,LocalDateTime since,LocalDateTime received)
            throws JSONException {
        JSONArray prior=new JSONArray(saved);
        if(prior.length()!=rows.length())return false;
        for(int i=0;i<rows.length();i++){
            JSONObject a=prior.getJSONObject(i), b=rows.getJSONObject(i);
            String old=a.optString("display_time",""), fresh=b.optString("display_time","");
            if(!old.equals(fresh)){
                LocalDateTime first=displayTime(old), second=displayTime(fresh);
                if(first==null || second==null || first.isAfter(since)!=second.isAfter(since)
                        || first.isAfter(received)!=second.isAfter(received)
                        || Duration.between(first,second).abs().compareTo(Duration.ofSeconds(1))>=0)return false;
                a.put("display_time",fresh);
            }
            if(!a.toString().equals(b.toString()))return false;
        }
        return true;
    }

    static JSONObject collect(LocalDate day, Pages source, Clock clock) throws Exception {
        return collect(day, source, clock, null, null);
    }

    // Stock-specific queries can include investor relations records (INV).
    // They may contribute risk information, but cannot by themselves establish
    // that the provider returned the requested A-share announcement index.
    private static boolean issuer(JSONArray codes, String id) throws Exception {
        require(codes.length()>0 && codes.length()<=128);
        boolean found=false, share=false;
        for (int i=0; i<codes.length(); i++) {
            JSONObject code=codes.getJSONObject(i);
            if (!id.substring(2).equals(code.opt("stock_code"))) continue;
            List<String> types=Arrays.asList(code.optString("ann_type","").split(","));
            if (types.contains("Index")) continue;
            require((id.startsWith("sh") ? "1" : "0").equals(code.optString("market_code",""))
                    && (types.contains("A") || types.contains("INV")));
            found=true;
            share |= types.contains("A");
        }
        require(found);
        return share;
    }

    private static JSONObject collect(LocalDate day, Pages source, Clock clock, String target, LocalDateTime started) throws Exception {
        LocalDateTime since = BriefCalendar.previous(day).atTime(14,0);
        LocalDate start = target==null ? day : day.minusDays(HISTORY_DAYS);
        LocalDate end = target==null ? day.plusDays(1) : BriefCalendar.next(day);
        boolean issuerConfirmed=false;
        LocalDateTime last = started, firstReceived = null;
        int count = -1, pages = 1;
        String anchor = null;
        Set<String> ids = new HashSet<>(), unknown = new TreeSet<>();
        JSONArray events = new JSONArray();
        for (int k = 1; k <= pages; k++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            JSONObject page = checkedPage(source.page(k), k, count);
            LocalDateTime received = LocalDateTime.now(clock);
            require(received.toLocalDate().equals(day) && (last==null || !received.isBefore(last)));
            last = received;
            JSONArray rows = page.getJSONArray("list");
            if (k == 1) {
                count = integer(page,"total_hits");
                // A partial first page can never prove the absence of notices.
                if (target!=null) require(count<=SIZE);
                pages = (count + SIZE - 1) / SIZE;
                if (pages > 1) { anchor=rows.toString(); firstReceived=received; }
            }
            for (int i=0; i<rows.length(); i++) {
                JSONObject item = rows.getJSONObject(i);
                String art = item.optString("art_code","");
                require(ART.matcher(art).matches() && ids.add(art));
                LocalDate.parse(art.substring(2,10),DateTimeFormatter.BASIC_ISO_DATE);
                String nominal = item.optString("notice_date","");
                require(nominal.length()==10 || (nominal.length()==19 && nominal.endsWith(" 00:00:00")));
                LocalDate notice = LocalDate.parse(nominal.substring(0,10));
                require(!notice.isBefore(start) && !notice.isAfter(end));
                LocalDateTime published = displayTime(item.optString("display_time",""));
                if (target!=null) {
                    issuerConfirmed |= issuer(item.getJSONArray("codes"),target);
                    require(published!=null && !published.isAfter(received));
                }
                if (published != null && !published.isAfter(since)) continue;
                Set<String> affected = target==null ? symbols(item.getJSONArray("codes"),unknown) : Collections.singleton(target);
                String title = titleText(item.opt("title_ch"));
                if (title.isEmpty()) title = titleText(item.opt("title"));
                if (published==null || published.isAfter(received) || title.isEmpty()) {
                    unknown.addAll(affected);
                    continue;
                }
                for (String id : affected) {
                    require(events.length()<12000);
                    String link = "https://data.eastmoney.com/notices/detail/" + id.substring(2) + "/" + art + ".html";
                    events.put(new JSONObject().put("id",id).put("provider","东方财富公告索引")
                            .put("title",title).put("url",link).put("published",stamp(published)).put("received",stamp(received)));
                }
            }
        }
        require(ids.size()==count);
        if (pages>1) {
            // A new disclosure can shift offsets even when the total remains
            // unchanged. Verify the head again. Never return a partial batch.
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            JSONObject first = checkedPage(source.page(1),1,count);
            require(stableHead(anchor,first.getJSONArray("list"),since,firstReceived));
        }
        LocalDateTime verified = LocalDateTime.now(clock);
        require(verified.toLocalDate().equals(day) && !verified.isBefore(last));
        String through = stamp(verified);
        for (int i=0; i<events.length(); i++) events.getJSONObject(i).put("verified",through);
        JSONObject index = new JSONObject().put("date",day.toString()).put("through",through)
                .put("events",events).put("unknown",new JSONArray(unknown));
        if (target!=null) {
            require(issuerConfirmed && unknown.isEmpty());
            index.put("individual",target).put("checkedRows",count);
        }
        return index;
    }
}
