package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Portable, versioned backup. Digest detects corruption, not authorship.
 * Treat the contents as untrusted even after checksum verification. */
final class BriefArchive {
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private static final int MAX_LINE = 256 * 1024, MAX_BYTES = 32 * 1024 * 1024;
    private static final String PREFIX = "InvestDesk-Brief-1 ";
    final List<JSONObject> entries = new ArrayList<>();
    String from = "", to = "", created, digest;

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder();
        for (byte b : bytes) s.append(Integer.toHexString((b & 255) | 256).substring(1));
        return s.toString();
    }
    private static void check(boolean ok) throws IOException {
        if (!ok) throw new IOException("内参数据格式错误、版本不受支持或文件损坏");
    }
    private static String text(JSONObject o, String field, int max) throws IOException {
        Object v = o.opt(field);
        check(v instanceof String && !((String)v).trim().isEmpty() && ((String)v).length() <= max);
        return (String)v;
    }
    private static double number(JSONObject o, String field) throws IOException {
        check(o.opt(field) instanceof Number && Double.isFinite(o.optDouble(field)));
        return o.optDouble(field);
    }
    private static LocalTime clock(JSONObject o, String field) throws IOException {
        String value = text(o, field, 8);
        check(value.length() == 8);
        return LocalTime.parse(value);
    }
    private static LocalTime validateSupplement(JSONObject issue, LocalDate date, LocalTime completed,
                                                 LocalDateTime now) throws JSONException, IOException {
        LocalTime started = clock(issue, "started");
        LocalTime through = clock(issue, "newsThrough");
        LocalTime requested = clock(issue, "quoteRequested");
        LocalTime received = clock(issue, "quoteReceived");
        check(!started.isBefore(BriefCalendar.END) && !through.isBefore(started) && !requested.isBefore(through)
                && !received.isBefore(requested) && !completed.isBefore(received));
        if (issue.has("individualThrough")) {
            LocalTime checked = clock(issue, "individualThrough");
            check(!checked.isBefore(received) && !checked.isAfter(completed));
        }
        boolean closed = completed.getHour() >= 15;
        check((received.getHour() >= 15) == closed && (closed ? "close" : "live").equals(issue.opt("quoteBasis")));
        if (issue.has("original")) {
            JSONObject original = issue.getJSONObject("original");
            // Only an actual prior failure for this date is permitted here.
            // failedIssue also rules out nested restore chains.
            check(BriefStore.failedIssue(original) && date.toString().equals(original.opt("date"))
                    && !clock(original, "completed").isAfter(completed));
            validate(original, now);
        }
        return received;
    }
    static void validate(JSONObject issue, LocalDateTime now) throws JSONException, IOException {
        LocalDate date = LocalDate.parse(text(issue, "date", 10));
        check(!date.isAfter(now.toLocalDate()) && BriefCalendar.trading(date) && !issue.optBoolean("demo")
                && "trial".equals(issue.opt("mode")));
        String status = text(issue, "status", 20);
        check(Arrays.asList("published","empty","insufficient","missed","timeout").contains(status));
        text(issue, "reason", 4096);
        check(!issue.has("supplement") || issue.opt("supplement") instanceof Boolean);
        boolean supplement = issue.optBoolean("supplement");
        boolean finished = status.equals("published") || status.equals("empty");
        check((!supplement || finished) && (supplement || (!issue.has("original") && !issue.has("individualThrough"))));
        LocalTime time = supplement ? clock(issue, "completed") : LocalTime.parse(text(issue, "completed", 8));
        LocalTime observed = supplement ? validateSupplement(issue, date, time, now) : time;
        JSONArray picks = issue.getJSONArray("picks");
        check(picks.length() <= 2 && ((picks.length() > 0) == status.equals("published")));
        if (finished) {
            text(issue, "rule", 128);
            check((supplement || (time.getHour() == 14 && time.getMinute() < 10)) && !date.atTime(time).isAfter(now));
            for (String field : new String[]{"total","valid","eligible","excluded"}) {
                double count = number(issue,field);
                check(count >= 0 && count <= 100000 && count == Math.rint(count));
            }
            check(issue.getInt("total") > 0 && issue.getInt("valid") <= issue.getInt("total")
                    && issue.getInt("eligible") <= issue.getInt("valid")
                    && picks.length() == Math.min(2, issue.getInt("eligible")));
        }
        boolean preview = issue.has("preview");
        JSONArray rows = preview ? issue.getJSONArray("preview") : picks;
        if (preview) {
            check(picks.length() == 0 && rows.length() <= 2);
            if (!supplement && issue.has("quoteReceived")) {
                observed = clock(issue, "quoteReceived");
                check(!observed.isAfter(time));
            }
            check(!date.atTime(observed).isAfter(now));
        }
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject p = rows.getJSONObject(i);
            String id = text(p,"id",8);
            check(id.matches("(?:sh(?:60[0135]|688)|sz(?:00[0123]|30[012]))[0-9]{3}") && ids.add(id));
            text(p,"name",64); text(p,"reason",4096); text(p,"risk",4096);
            LocalTime quote = preview ? clock(p,"quoteTime") : LocalTime.parse(text(p,"quoteTime",8));
            check((!supplement && !preview && !p.has("quoteDate")) || date.toString().equals(p.opt("quoteDate")));
            check(!quote.isAfter(observed));
            if (supplement) {
                check(time.getHour() >= 15 ? quote.getHour() >= 15
                        : quote.getHour() == 14 && !quote.isBefore(time.minusSeconds(120)));
            } else check(quote.getHour() == 14 && quote.getMinute() < 10);
            double price = number(p,"price"), score = number(p,preview ? "baseScore" : "score");
            check(price > 0 && score >= 0 && score <= 100);
            if (preview) {
                // A screening observation has no publication or performance record.
                text(p,"previewReason",4096);
                check(!p.has("score") && !p.has("sources") && !p.has("review"));
                continue;
            }
            text(p,"board",64);
            check(number(p,"low") > 0 && number(p,"high") >= p.getDouble("low"));
            JSONArray sources = p.getJSONArray("sources");
            check(sources.length() <= 128);
            for (int j = 0; j < sources.length(); j++) {
                JSONObject s = sources.getJSONObject(j);
                text(s,"title",2048);
                String url = s.optString("url", "");
                check(url.isEmpty() || (url.length() < 4096 && url.matches("https?://[^\\s<>]+")));
            }
            JSONObject r = p.getJSONObject("review");
            // Derived performance fields are never trusted on restore.
            p.put("review", BriefReview.calculate(price, BriefReview.dates(date),
                    BriefReview.lastClose(now), r.getJSONObject("bars")));
        }
        check(issue.toString().getBytes(StandardCharsets.UTF_8).length < MAX_LINE);
    }

    static String write(OutputStream out, JSONArray entries, LocalDateTime now) throws IOException {
        MessageDigest md = sha();
        int total = 0;
        for (int i = -1; i < entries.length(); i++) {
            String line = i < 0 ? PREFIX + now.format(STAMP) : entries.optJSONObject(i).toString();
            byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            total += bytes.length;
            if (total > MAX_BYTES - 65 || bytes.length > MAX_LINE) throw new IOException("内参备份超过支持的大小");
            out.write(bytes);
            md.update(bytes);
        }
        String digest = hex(md.digest());
        out.write((digest + "\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return digest;
    }

    // Limit nesting before JSONTokener recurses on an imported document.
    private static void depth(String s) throws IOException {
        int level = 0;
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quoted && c == '\\') { i++; continue; }
            if (c == '"') quoted = !quoted;
            if (quoted) continue;
            if (c == '[' || c == '{') check(++level <= 12);
            if (c == ']' || c == '}') check(--level >= 0);
            check(c != '/' && c != '\'' && c != '#');
        }
        check(level == 0 && !quoted);
    }

    static BriefArchive read(InputStream source, LocalDateTime now) throws IOException {
        BriefArchive file = new BriefArchive();
        BufferedInputStream in = new BufferedInputStream(source);
        MessageDigest md = sha();
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int total = 0, value;
        try {
            while ((value = in.read()) >= 0) {
                check(++total <= MAX_BYTES && line.size() < MAX_LINE);
                if (value != 10) { line.write(value); continue; }
                byte[] bytes = line.toByteArray();
                line.reset();
                String s = new String(bytes, StandardCharsets.UTF_8);
                check(Arrays.equals(bytes, s.getBytes(StandardCharsets.UTF_8)));
                if (file.created == null) {
                    check(s.startsWith(PREFIX));
                    file.created = s.substring(PREFIX.length());
                    LocalDateTime.parse(file.created, STAMP);
                } else if (s.startsWith("{")) {
                    depth(s);
                    JSONObject issue = new JSONObject(s);
                    validate(issue, now);
                    String d = issue.getString("date");
                    check(file.from.isEmpty() || d.compareTo(file.from) < 0);
                    if (file.to.isEmpty()) file.to = d;
                    file.from = d;
                    file.entries.add(issue);
                } else {
                    check(!file.entries.isEmpty() && in.read() == -1 && s.equals(hex(md.digest())));
                    file.digest = s;
                    return file;
                }
                md.update(bytes);
                md.update((byte)10);
            }
        } catch (JSONException | RuntimeException e) { throw new IOException("无法识别备份中的内参记录", e); }
        throw new IOException("备份文件不完整，未导入");
    }
}
