package cn.investdesk.mobile;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.regex.Pattern;

/** Blocking worker. This class never publishes a report or touches the archive. */
public final class BriefEngine {
    private BriefEngine() {}
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuuMMddHHmmss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static final Pattern RISK = Pattern.compile("ST|退|停牌|^[NC]", Pattern.CASE_INSENSITIVE);
    private static final LocalTime CLOSE = LocalTime.of(15, 0);
    private static final int MIN_SCORE = 70, MAX_NEWS = 4, MIN_NEWS = -6;
    private static final String RULE = "v1.1 试验版";

    interface News {
        JSONObject check(String id, String name, LocalDate day) throws Exception;
    }

    // Missing the 13:40 warm-up should not leave a negative history budget
    // when the user requests a new snapshot after the scheduled cut-off.
    enum Phase {
        PREPARE, REGULAR, SUPPLEMENT;

        long historyMillis(LocalDate day, LocalDateTime now) {
            LocalDateTime until = this == PREPARE ? day.atTime(BriefCalendar.START)
                    : this == REGULAR ? day.atTime(BriefCalendar.END.minusSeconds(45))
                    : day.plusDays(1).atStartOfDay();
            return Math.max(0, Math.min(Duration.between(now, until).toMillis(),
                    this == PREPARE ? 300000L : 160000L));
        }

        void requireWindow(LocalDate day, LocalDateTime now) throws IOException {
            boolean valid = this == SUPPLEMENT
                    ? BriefCalendar.supplementWindow(now)
                    : this == REGULAR && BriefCalendar.window(now);
            if (!valid || !now.toLocalDate().equals(day))
                throw new IOException(this == SUPPLEMENT ? "请在交易日 14:10 后当日补选" : "当前不在内参出刊时段");
        }
    }

    private static final class Inputs {
        final SortedSet<String> ids = new TreeSet<>();
        final Map<String, BriefHistory> history;
        final JSONObject factors;
        Inputs(Context context, LocalDate day, Phase phase) throws Exception {
            JSONObject stocks = snapshot(context, day, false).getJSONObject("stocks");
            for (Iterator<String> keys = stocks.keys(); keys.hasNext();) ids.add(keys.next());
            JSONObject reports = snapshot(context, day, true);
            factors = reports.getJSONObject("data");
            SortedSet<String> wanted = new TreeSet<>();
            for (String id : ids) {
                if (growth(factors.optJSONObject(id))) wanted.add(id);
            }
            if (wanted.isEmpty()) throw new IOException("未取得可核实的财务数据");
            long budget = phase.historyMillis(day, BriefCalendar.now());
            history = BriefHistory.load(context, wanted, BriefCalendar.previous(day),
                    System.currentTimeMillis() + budget, 100);
            if (history.isEmpty()) throw new IOException("日线尚未补齐");
        }
    }

    // The listing must be from this session. Financial inputs use only the
    // common disclosed period, not today's forecasts or later announcements.
    static boolean usable(JSONObject source, LocalDate day, boolean financial) {
        if (source == null) return false;
        try {
            LocalDate date = LocalDate.parse(source.getString("date"));
            if (financial) {
                LocalDate fetched = LocalDate.parse(source.getString("fetched"));
                return date.equals(Factors.period(day)) && !fetched.isAfter(day) && !fetched.isBefore(date)
                        && source.getJSONObject("data").length() >= 4900;
            }
            JSONObject stocks = source.getJSONObject("stocks");
            if (!date.equals(day) || stocks.length() < 5000 || stocks.length() > 7000) return false;
            for (Iterator<String> i = stocks.keys(); i.hasNext();)
                if (!BriefHistory.ID.matcher(i.next()).matches()) return false;
            return true;
        } catch (Exception invalid) { return false; }
    }

    private static JSONObject read(InputStream stream) throws Exception {
        try (InputStream in = stream; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[16384];
            int count;
            while ((count = in.read(chunk)) != -1) {
                if (bytes.size() + count > 8 * 1024 * 1024) throw new IOException();
                bytes.write(chunk, 0, count);
            }
            return new JSONObject(bytes.toString("UTF-8"));
        }
    }

    private static synchronized JSONObject snapshot(Context c, LocalDate day, boolean financial) throws Exception {
        String name = financial ? "factors.json" : "universe.json";
        File file = new File(c.getCacheDir(), "brief-" + name);
        for (int i = 0; i < 2; i++) {
            try {
                JSONObject saved = read(i == 0 ? new FileInputStream(file) : c.getAssets().open(name));
                if (usable(saved, day, financial)) return saved;
            } catch (Exception ignored) { /* Rebuild a missing or malformed cache. */ }
        }
        String body = financial ? Factors.load() : Universe.load();
        JSONObject fresh = new JSONObject(body);
        if (!usable(fresh, day, financial))
            throw new IOException(financial ? "本期财务数据不足" : "当日沪深股票名单未核实");
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            Files.write(tmp.toPath(), body.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) { /* This scan can use the verified in-memory snapshot. */ }
        return fresh;
    }

    public static void prepare(Context context) throws Exception {
        LocalDate day = BriefCalendar.today();
        if (!BriefCalendar.trading(day)) return;
        Inputs input = new Inputs(context, day, Phase.PREPARE);
        LocalDateTime at = BriefCalendar.now();
        if (at.isBefore(day.atTime(13,40)) || !at.isBefore(day.atTime(13,59))) return;
        // These prices are used only to prioritise early disclosure checks.
        // The 14:00 scan still starts from scratch across the entire universe.
        JSONArray quotes = new JSONObject(Market.scan(String.join(",",new TreeSet<>(input.history.keySet()))))
                .optJSONArray("quotes");
        if (quotes == null) return;
        List<JSONObject> candidates = new ArrayList<>();
        for (int i=0;i<quotes.length();i++) {
            JSONObject q=quotes.getJSONObject(i);
            String id=q.optString("id");
            JSONObject p=score(q,input.factors.optJSONObject(id),input.history.get(id));
            if (p!=null && day.toString().equals(p.optString("quoteDate")) && p.optDouble("baseScore")>=64)
                candidates.add(p);
        }
        candidates.sort(ranking("baseScore"));
        List<String> ids=new ArrayList<>();
        for (int i=0;i<Math.min(32,candidates.size());i++) ids.add(candidates.get(i).getString("id"));
        BriefNews.prepareCandidates(context,day,ids);
    }

    public static JSONObject scan(Context context) throws Exception {
        return scan(context, Phase.REGULAR, null);
    }

    public static JSONObject scanSupplement(Context context, BriefNews.Batch news) throws Exception {
        return scan(context, Phase.SUPPLEMENT, news);
    }

    private static JSONObject scan(Context context, Phase phase, BriefNews.Batch news) throws Exception {
        LocalDateTime began = BriefCalendar.now();
        LocalDate day = began.toLocalDate();
        phase.requireWindow(day, began);
        if (phase == Phase.SUPPLEMENT && (news == null || !day.equals(news.day) || news.through == null
                || !day.equals(news.through.toLocalDate()) || news.through.isAfter(began)
                || !BriefCalendar.supplementWindow(news.through)))
            throw new IOException("补选公告资料尚未核实");
        Inputs input = new Inputs(context, day, phase);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        LocalDateTime requested = BriefCalendar.now();
        phase.requireWindow(day, requested);
        JSONObject market = new JSONObject(Market.scan(String.join(",", input.ids)));
        LocalDateTime observed = BriefCalendar.now();
        phase.requireWindow(day, observed);
        if (requested.isBefore(began) || observed.isBefore(requested))
            throw new IOException("手机时间发生变化，请重新核实行情");
        JSONObject report = select(input.ids, market, input.factors, input.history, observed, (id,name,d) -> {
            String industry = input.factors.getJSONObject(id).optString("industry","");
            return phase == Phase.SUPPLEMENT ? news.checkCandidate(id,name,d,industry)
                    : BriefNews.check(id,name,d,industry);
        }, phase);
        LocalDateTime finished = BriefCalendar.now();
        phase.requireWindow(day, finished);
        if (finished.isBefore(observed)) throw new IOException("手机时间发生变化，请重新核实行情");
        verifyFresh(market, report, observed, finished);
        if (phase==Phase.SUPPLEMENT && news.individualThrough!=null)
            report.put("individualThrough",news.individualThrough.format(CLOCK));
        return report.put("quoteRequested",requested.format(CLOCK)).put("quoteReceived",observed.format(CLOCK))
                .put("reportPeriod",Factors.period(day).toString());
    }

    // Never let a tick that was in the future at observation time replace a
    // stale one in the coverage count while announcements are being checked.
    static void verifyFresh(JSONObject market, JSONObject report, LocalDateTime observed,
                            LocalDateTime finished) throws IOException, JSONException {
        JSONArray rows = market.getJSONArray("quotes"), selected = report.getJSONArray("picks");
        int count = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject q = rows.getJSONObject(i);
            if (current(q, observed) && current(q, finished)) count++;
        }
        if (count * 100 < report.getInt("total") * 95) throw new IOException("核对期间有效行情已不足 95%");
        if (selected.length()==0 && report.has("preview")) selected=report.getJSONArray("preview");
        for (int i = 0; i < selected.length(); i++) {
            LocalTime time = LocalTime.parse(selected.getJSONObject(i).getString("quoteTime"), CLOCK);
            if (!current(observed.toLocalDate().atTime(time), finished))
                throw new IOException("候选行情已过期");
        }
        report.put("valid", count);
    }

    private static boolean finite(JSONObject data, String... keys) {
        if (data == null) return false;
        for (String key : keys) if (!Double.isFinite(data.optDouble(key))) return false;
        return true;
    }

    static boolean growth(JSONObject f) {
        return finite(f, "rev", "profit", "roe", "flowTTM") && f.optDouble("rev") >= 10
                && f.optDouble("profit") >= 15 && f.optDouble("roe") > 0 && f.optDouble("flowTTM") > 0;
    }

    static boolean current(JSONObject q, LocalDateTime now) {
        if (!finite(q, "price", "prev", "amount") || q.optDouble("price") <= 0
                || q.optDouble("prev") <= 0 || q.optDouble("amount") <= 0) return false;
        try {
            return current(LocalDateTime.parse(q.optString("time"), STAMP), now);
        } catch (DateTimeException invalid) { return false; }
    }

    private static boolean current(LocalDateTime tick, LocalDateTime now) {
        if (!tick.toLocalDate().equals(now.toLocalDate()) || tick.isAfter(now)) return false;
        // After the close, never carry over a 14:59 tick even for a few seconds.
        if (!now.toLocalTime().isBefore(CLOSE)) return !tick.toLocalTime().isBefore(CLOSE);
        return !tick.toLocalTime().isBefore(BriefCalendar.START) && !tick.isBefore(now.minusSeconds(120));
    }

    static List<JSONObject> quotes(Set<String> ids, JSONObject market, LocalDateTime now) throws IOException {
        JSONArray quotes = market.optJSONArray("quotes");
        if (quotes == null || ids.isEmpty() || market.optInt("received") != ids.size()
                || market.optInt("total") != ids.size()) throw new IOException("市场名单未全部响应");
        Set<String> seen = new HashSet<>();
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < quotes.length(); i++) {
            JSONObject q = quotes.optJSONObject(i);
            String id = q == null ? "" : q.optString("id");
            if (!ids.contains(id) || !seen.add(id)) throw new IOException("行情代码重复或不在当日名单");
            if (current(q, now)) out.add(q);
        }
        if (out.size() * 100 < ids.size() * 95) {
            int ahead=0;
            for(int i=0;i<quotes.length();i++){
                try{
                    LocalDateTime stamp=LocalDateTime.parse(quotes.optJSONObject(i).optString("time"),STAMP);
                    if(stamp.isAfter(now))ahead++;
                }catch(DateTimeException invalid){ /* Excluded above. */ }
            }
            if(ahead*100>ids.size()*5)
                throw new IOException("部分行情时间晚于手机时间，请检查手机是否已自动校时后重试。");
            String basis=now.toLocalTime().isBefore(CLOSE)?"近两分钟的有效行情":"当日收盘行情";
            throw new IOException(basis+"仅 "+out.size()+" 只，覆盖不足 95%，请稍后重试。");
        }
        out.sort(Comparator.comparing(q -> q.optString("id")));
        return out;
    }

    private static double scaled(double value, double cap) {
        return Math.min(1, Math.max(0, value / cap));
    }
    private static double round(double value) { return Math.round(value * 100.0) / 100.0; }
    private static String board(String id) {
        if (id.startsWith("sh688")) return "科创板";
        if (id.startsWith("sz30")) return "创业板";
        if (id.startsWith("sh")) return "沪市主板";
        if (id.startsWith("sz")) return "深市主板";
        return "虚构示例";
    }

    /** History is already aligned to the previous completed session. Rebase
     * that session to today's exchange reference before computing the range. */
    static JSONObject score(JSONObject q, JSONObject f, BriefHistory h) throws JSONException {
        if (!growth(f) || h == null || h.days.length != BriefHistory.LENGTH
                || !finite(q, "price", "prev", "amount", "pe", "pct")) return null;
        String id = q.optString("id"), name = q.optString("name", "").trim();
        double price = q.optDouble("price"), amount = q.optDouble("amount"), pe = q.optDouble("pe");
        if (name.isEmpty() || RISK.matcher(name.replaceAll("\\s","")).find() || price <= 0
                || amount < 1e8 || pe <= 0 || pe > 60 || Math.abs(q.optDouble("pct")) >= 7) return null;
        int n = h.days.length;
        double scale = q.optDouble("prev") / h.close[n - 1], peak = 0, drawdown = 0;
        if (!Double.isFinite(scale) || scale <= 0) return null;
        double ma20 = price, ma60 = price, low = Double.POSITIVE_INFINITY, high = 0;
        for (int i = 0; i <= n; i++) {
            double value = i == n ? price : h.close[i] * scale;
            if (!(value > 0) || !Double.isFinite(value)) return null;
            peak = Math.max(value, peak);
            drawdown = Math.max(drawdown, (1 - value / peak) * 100);
            if (i == n) break;
            if (i >= n - 19) ma20 += value;
            if (i >= n - 59) ma60 += value;
            if (i >= n - 20) {
                low = Math.min(low, h.low[i] * scale);
                high = Math.max(high, h.high[i] * scale);
            }
        }
        ma20 /= 20;
        ma60 /= 60;
        double r20 = (price / (h.close[n - 20] * scale) - 1) * 100;
        double r60 = (price / (h.close[n - 60] * scale) - 1) * 100;
        if (!(price > ma20 && ma20 > ma60 && r20 > 0 && r20 <= 20 + 1e-9 && r60 > 0 && r60 <= 50 + 1e-9
                && drawdown <= 30 + 1e-9 && low > 0 && high >= low && Double.isFinite(high))) return null;
        double rev = f.optDouble("rev"), profit = f.optDouble("profit"), roe = f.optDouble("roe");
        double base = 15 * scaled(rev, 40) + 15 * scaled(profit, 60) + 10 * scaled(roe, 15)
                + 10 * scaled(amount, 1e9) + 10 * (1 - pe / 60) + 10 * scaled(r20, 10)
                + 10 * scaled(r60, 25) + 10 * (1 - drawdown / 30);
        String reason = String.format(Locale.CHINA,
                "营收同比增长 %.1f%%，净利润同比增长 %.1f%%，近四季经营现金流为正。现价高于 20 日均线，近 20 日上涨 %.1f%%。", rev, profit, r20);
        String risk = String.format(Locale.CHINA, "近 120 日最大回撤 %.1f%%。%s历史区间不代表未来涨跌范围。", drawdown,
                price > high ? "现价已超过前 20 日最高价，注意追高风险。" : "");
        LocalDateTime tick = LocalDateTime.parse(q.optString("time"), STAMP);
        return new JSONObject().put("id", id).put("name", name).put("board", board(id))
                .put("industry", f.optString("industry", "")).put("price", price)
                .put("quoteTime", tick.format(CLOCK)).put("quoteDate", tick.toLocalDate().toString())
                .put("amount", amount).put("baseScore", base).put("low", round(low)).put("high", round(high))
                .put("rev", rev).put("profit", profit).put("roe", roe).put("pe", pe).put("flowTTM", f.optDouble("flowTTM"))
                .put("ma20", round(ma20)).put("ma60", round(ma60)).put("r20", round(r20)).put("r60", round(r60))
                .put("drawdown", round(drawdown)).put("reason", reason).put("risk", risk);
    }

    private static boolean complete(BriefHistory h, int[] sessions) {
        if (h == null || h.days.length != BriefHistory.LENGTH) return false;
        for (int i = 0; i < sessions.length; i++)
            if (h.days[h.days.length - i - 1] != sessions[i]) return false;
        return true;
    }

    private static Comparator<JSONObject> ranking(String field) {
        return Comparator.comparingDouble((JSONObject p) -> p.optDouble(field)).reversed()
                .thenComparing(Comparator.comparingDouble((JSONObject p) -> p.optDouble("amount")).reversed())
                .thenComparing(p -> p.optString("id"));
    }

    static JSONObject select(Set<String> ids, JSONObject market, JSONObject factors, Map<String, BriefHistory> history,
                             LocalDateTime now, News news) throws Exception {
        return select(ids, market, factors, history, now, news, Phase.REGULAR);
    }

    static JSONObject select(Set<String> ids, JSONObject market, JSONObject factors, Map<String, BriefHistory> history,
                             LocalDateTime now, News news, Phase phase) throws Exception {
        LocalDate day = now.toLocalDate();
        phase.requireWindow(day, now);
        List<JSONObject> rows = quotes(ids, market, now), eligible = new ArrayList<>();
        int[] sessions = new int[20];
        LocalDate date = day;
        for (int i = 0; i < sessions.length; i++) {
            date = BriefCalendar.previous(date);
            sessions[i] = (int) date.toEpochDay();
        }
        int missing = 0, unchecked = 0, vetoed = 0, reviewed = 0;
        List<JSONObject> candidates = new ArrayList<>();
        for (JSONObject q : rows) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String id = q.getString("id"), name = q.optString("name", "").trim();
            if (RISK.matcher(name.replaceAll("\\s", "")).find() || q.optDouble("amount") < 1e8
                    || Math.abs(q.optDouble("pct")) >= 7 || q.optDouble("pe") <= 0 || q.optDouble("pe") > 60) continue;
            JSONObject f = factors.optJSONObject(id);
            if (name.isEmpty() || !finite(q, "pe", "pct") || !finite(f, "rev", "profit", "roe", "flowTTM")) {
                missing++;
                continue;
            }
            if (!growth(f)) continue;
            BriefHistory h = history.get(id);
            if (!complete(h, sessions)) {
                missing++;
                continue;
            }
            JSONObject p = score(q,f,h);
            if (p != null && p.getDouble("baseScore") + MAX_NEWS >= MIN_SCORE) candidates.add(p);
        }
        // Check strongest candidates first, without changing the final
        // news-adjusted ranking. A veto never enters either list.
        candidates.sort(ranking("baseScore"));
        JSONArray preview=new JSONArray();
        for (JSONObject p : candidates) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            String id=p.getString("id"), name=p.getString("name");
            JSONObject info;
            try { info = news.check(id, name, day); }
            catch (InterruptedException interrupted) { throw interrupted; }
            catch (Exception unavailable) { info = null; }
            if (info == null || !Boolean.TRUE.equals(info.opt("verified")) || !(info.opt("veto") instanceof Boolean)
                    || !finite(info, "delta") || info.optDouble("delta") > MAX_NEWS || info.optDouble("delta") < MIN_NEWS
                    || info.optJSONArray("sources") == null) {
                unchecked++;
                if (preview.length()<2 && (info==null || (!info.optBoolean("blocked") && !info.optBoolean("veto"))))
                    preview.put(p.put("previewReason","公告未核实，暂不入选"));
                continue;
            }
            reviewed++;
            if (info.optBoolean("veto")) { vetoed++; continue; }
            // Keep full precision through the cutoff and both tie breakers.
            double delta = info.getDouble("delta"), score = p.getDouble("baseScore") + delta;
            for (String key : new String[]{"reason", "risk"}) {
                String extra = info.optString(key, "").trim();
                if (!extra.isEmpty()) p.put(key, p.getString(key) + " " + extra);
            }
            if (score < MIN_SCORE) {
                if(preview.length()<2) preview.put(p.put("previewReason","核查后未达 70 分"));
                continue;
            }
            p.put("score", score).put("delta", delta).put("sources", info.getJSONArray("sources"));
            eligible.add(p);
        }
        eligible.sort(ranking("score"));
        JSONArray picks = new JSONArray();
        for (int i = 0; i < Math.min(2, eligible.size()); i++) picks.put(eligible.get(i));
        boolean published = picks.length() > 0, insufficient = !published && (unchecked > 0 || missing > 0);
        String reason = published ? "通过筛选 " + eligible.size() + " 只，入选 " + picks.length() + " 只。"
                : insufficient ? "本次没有通过全部核查的股票。" : "今日没有股票通过全部筛选条件。";
        if (unchecked > 0) reason += "关键公告无法核实 " + unchecked + " 只。";
        if (missing > 0) reason += "必要指标不足 " + missing + " 只。";
        JSONObject report = new JSONObject().put("date", day.toString()).put("rule", RULE)
                .put("status", published ? "published" : insufficient ? "insufficient" : "empty")
                .put("total", ids.size()).put("valid", rows.size()).put("eligible", eligible.size())
                .put("excluded", unchecked + missing + vetoed).put("missing", missing)
                .put("unchecked", unchecked).put("vetoed", vetoed).put("reviewed", reviewed)
                .put("reason", reason).put("picks", picks);
        if (!published) report.put("preview",preview);
        if (phase == Phase.SUPPLEMENT)
            report.put("quoteBasis", now.toLocalTime().isBefore(CLOSE) ? "live" : "close");
        return report;
    }

    public static JSONObject demo() {
        try {
            LocalDate day = LocalDate.of(2026,12,30);
            String id = "demo0001";
            BriefHistory h = new BriefHistory(120);
            LocalDate d = day;
            for (int i = 119; i >= 0; i--) {
                d = BriefCalendar.previous(d);
                h.days[i] = (int) d.toEpochDay();
                h.close[i] = 10 + i * 0.06;
                h.low[i] = h.close[i] - 0.22;
                h.high[i] = h.close[i] + 0.24;
            }
            JSONObject q = new JSONObject().put("id", id).put("name", "示例智造").put("time","20261230140025")
                    .put("price", 17.65).put("prev", h.close[119]).put("pe", 22).put("amount", 1.2e9).put("pct", 2.98);
            JSONObject f = new JSONObject().put("rev", 42).put("profit", 58).put("roe", 16).put("flowTTM", 2e8);
            // Exercise the same per-stock check as a live run, without using a real ticker.
            String incomplete = "demo0002";
            JSONObject other = new JSONObject(q.toString()).put("id",incomplete).put("name","待核样本");
            JSONObject market = new JSONObject().put("received",2).put("total",2)
                    .put("quotes",new JSONArray().put(q).put(other));
            Map<String,BriefHistory> history = new HashMap<>();
            history.put(id,h);
            history.put(incomplete,h);
            JSONObject demo = select(history.keySet(), market, new JSONObject().put(id,f).put(incomplete,f),
                    history, day.atTime(14, 0, 30), (code, name, date) -> !id.equals(code) ? null : new JSONObject()
                            .put("verified",true).put("veto",false).put("delta", 3).put("sources",new JSONArray())
                            .put("reason","虚构公告显示公司签订了新订单。").put("risk","订单交付进度仍需跟踪。"));
            return demo.put("reason","2 只虚构股票通过初筛，1 只因关键公告无法核实被剔除，另 1 只入选。").put("demo", true);
        } catch (Exception impossible) { throw new IllegalStateException("无法生成内参示例", impossible); }
    }
}
