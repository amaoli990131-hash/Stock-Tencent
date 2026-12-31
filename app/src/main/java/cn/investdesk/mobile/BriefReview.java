package cn.investdesk.mobile;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only completed exchange sessions count. Keep raw reference closes so a
 * corporate action cannot turn an unchanged position into an apparent loss. */
public final class BriefReview {
    private BriefReview() {}
    private static final AtomicBoolean BUSY = new AtomicBoolean();

    static List<String> dates(LocalDate start) {
        List<String> out = new ArrayList<>();
        out.add(start.toString());
        for (int i = 1; out.size() < 8 && i <= 60; i++) {
            LocalDate day = start.plusDays(i);
            if (BriefCalendar.trading(day)) out.add(day.toString());
        }
        return out;
    }

    private static double positive(JSONArray bar, int index) throws JSONException {
        Object value = bar.get(index);
        if (!(value instanceof Number)) throw new JSONException("复盘价格类型不正确");
        double price = ((Number) value).doubleValue();
        if (!Double.isFinite(price) || price <= 0) throw new JSONException("复盘价格无效");
        return price;
    }

    // T0 close is only an adjustment anchor. No T0 high/low is ever counted.
    // Each subsequent row holds [close, high, low, exchange reference close].
    static JSONObject calculate(double entry, List<String> dates, LocalDate through,
                                JSONObject bars) throws JSONException {
        if (!Double.isFinite(entry) || entry <= 0) throw new JSONException("入选价格无效");
        int days = 0, present = 0;
        double last = 0, base = entry, high = 0, low = Double.POSITIVE_INFINITY;
        boolean gap = false;
        for (int i = 0; i < dates.size(); i++) {
            String day = dates.get(i);
            if (day.compareTo(through.toString()) > 0) break;
            days = i;
            if (!bars.has(day)) {
                gap = true;
                continue;
            }
            JSONArray row = bars.getJSONArray(day);
            double c = positive(row, 0), h = positive(row, 1), l = positive(row, 2), prev = positive(row, 3);
            if (row.length() != 4 || h < c || l > c) throw new JSONException("复盘日线无效");
            present++;
            if (gap) continue;
            if (i > 0) {
                base *= prev / last;
                if (!Double.isFinite(base) || base <= 0) throw new JSONException("除权数据无效");
                high = Math.max(high, h / base);
                low = Math.min(low, l / base);
            }
            last = c;
        }
        if (bars.length() != present) throw new JSONException("复盘日期超出范围");
        boolean complete = days == 7 && !gap;
        boolean unknown = dates.size() < 8 && through.isAfter(LocalDate.parse(dates.get(dates.size() - 1)));
        JSONObject result = new JSONObject().put("status", complete ? "done" : days < 7 && !unknown ? "tracking" : "pending")
                .put("days", days).put("bars", bars);
        result.put("high", !gap && days > 0 ? pct(high) : JSONObject.NULL);
        result.put("low", !gap && days > 0 ? pct(low) : JSONObject.NULL);
        result.put("close", complete ? pct(last / base) : JSONObject.NULL);
        return result;
    }

    private static double pct(double ratio) throws JSONException {
        if (!Double.isFinite(ratio)) throw new JSONException("复盘涨跌幅无效");
        return Math.round((ratio - 1) * 100000000.0) / 1000000.0;
    }

    static LocalDate lastClose(LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        // This is an inclusive upper bound. Only the explicitly enumerated
        // trading dates are counted, even beyond the last supported year.
        return now.getHour() >= 15 && BriefCalendar.trading(today) ? today : today.minusDays(1);
    }

    /** Merge only previously missing bars. A stale restore or failed refresh
     * must never replace verified closes or the original selection. */
    static boolean merge(JSONObject current, JSONObject incoming, LocalDate through) throws JSONException {
        JSONArray picks = current.getJSONArray("picks");
        JSONArray other = incoming.getJSONArray("picks");
        if (picks.length() == 0 || picks.length() != other.length()
                || !current.getString("date").equals(incoming.getString("date"))
                || current.optBoolean("supplement") != incoming.optBoolean("supplement")
                || !current.optString("rule").equals(incoming.optString("rule"))) return false;
        for (int i = 0; i < picks.length(); i++) {
            JSONObject a = picks.getJSONObject(i), b = other.getJSONObject(i);
            if (!a.getString("id").equals(b.getString("id")) || a.getDouble("price") != b.getDouble("price")
                    || !a.getString("quoteTime").equals(b.getString("quoteTime"))) return false;
        }
        List<String> sessions = dates(LocalDate.parse(current.getString("date")));
        boolean changed = false;
        for (int i = 0; i < picks.length(); i++) {
            JSONObject pick = picks.getJSONObject(i), review = pick.getJSONObject("review");
            if ("done".equals(review.optString("status"))) continue;
            JSONObject bars = review.getJSONObject("bars"), extra = other.getJSONObject(i)
                    .getJSONObject("review").getJSONObject("bars");
            int before = bars.length();
            for (String date : sessions)
                if (!bars.has(date) && extra.has(date)) bars.put(date, extra.getJSONArray(date));
            JSONObject next = calculate(pick.getDouble("price"), sessions, through, bars);
            if (before != bars.length() || next.getInt("days") != review.getInt("days")
                    || !next.getString("status").equals(review.getString("status"))) {
                pick.put("review", next);
                changed = true;
            }
        }
        return changed;
    }

    static void collect(JSONObject bars, JSONArray history, JSONObject quote, List<String> sessions,
                        LocalDate today, LocalDate through) throws JSONException {
        if (history != null) for (int i = 0; i < history.length(); i++) {
            JSONArray row = history.getJSONArray(i);
            String date = row.getString(0);
            if (date.compareTo(today.toString()) >= 0 || !sessions.contains(date) || bars.has(date)) continue;
            bars.put(date, new JSONArray().put(row.getDouble(2)).put(row.getDouble(3))
                    .put(row.getDouble(4)).put(row.getDouble(6)));
        }
        if (quote == null || !through.equals(today) || !sessions.contains(today.toString())) return;
        String stamp = quote.optString("time");
        if (!stamp.startsWith(today.format(DateTimeFormatter.BASIC_ISO_DATE))
                || stamp.length() != 14 || stamp.substring(8).compareTo("150000") < 0) return;
        if (!bars.has(today.toString())) bars.put(today.toString(),
                new JSONArray().put(quote.getDouble("price")).put(quote.getDouble("high"))
                        .put(quote.getDouble("low")).put(quote.getDouble("prev")));
    }

    public static void update(Context context) throws IOException {
        if (!BUSY.compareAndSet(false, true)) return;
        boolean changed = false;
        try {
            LocalDateTime now = BriefCalendar.now();
            LocalDate today = now.toLocalDate(), through = lastClose(now);
            JSONArray waiting = BriefStore.waiting(context);
            for (int n = 0; n < waiting.length() && !Thread.currentThread().isInterrupted(); n++) {
                JSONObject issue = waiting.getJSONObject(n);
                LocalDate start = LocalDate.parse(issue.getString("date"));
                if (start.isAfter(through)) continue;
                List<String> sessions = dates(start);
                LocalDate end = LocalDate.parse(sessions.get(sessions.size() - 1));
                LocalDate historic = today.minusDays(1);
                if (historic.isAfter(end)) historic = end;
                JSONArray picks = issue.getJSONArray("picks");
                Set<String> prior = new LinkedHashSet<>(), current = new LinkedHashSet<>();
                for (int i = 0; i < picks.length(); i++) {
                    JSONObject pick = picks.getJSONObject(i);
                    JSONObject bars = pick.getJSONObject("review").getJSONObject("bars");
                    for (String day : sessions) if (!bars.has(day)) {
                        if (day.compareTo(historic.toString()) <= 0) prior.add(pick.getString("id"));
                        if (through.equals(today) && day.equals(today.toString())) current.add(pick.getString("id"));
                    }
                }
                JSONObject past = prior.isEmpty() ? new JSONObject() : new JSONObject(Daily.fill(
                        String.join(",", prior), start.minusDays(1).toString(), historic.toString())).getJSONObject("data");
                JSONObject close = new JSONObject();
                if (!current.isEmpty()) {
                    JSONArray quotes = new JSONObject(Market.fetch(String.join(",", current))).getJSONArray("quotes");
                    for (int i = 0; i < quotes.length(); i++) {
                        JSONObject q = quotes.getJSONObject(i);
                        close.put(q.getString("id"), q);
                    }
                }
                for (int i = 0; i < picks.length(); i++) {
                    JSONObject pick = picks.getJSONObject(i);
                    String id = pick.getString("id");
                    collect(pick.getJSONObject("review").getJSONObject("bars"), past.optJSONArray(id),
                            close.optJSONObject(id), sessions, today, through);
                }
                changed |= BriefStore.review(context, issue, through);
            }
        } catch (JSONException | RuntimeException bad) {
            throw new IOException("七日复盘暂未完成，请稍后重试", bad);
        } finally {
            BUSY.set(false);
        }
        if (changed) BriefBackup.backup(context);
    }

    public static JSONObject summary(JSONArray issues) throws IOException {
        int done = 0, tracking = 0, pending = 0, up = 0, hit = 0, valid = 0, empty = 0, supplements = 0;
        double sum = 0, worst = Double.POSITIVE_INFINITY;
        try {
            for (int i = 0; i < issues.length(); i++) {
                JSONObject issue = issues.getJSONObject(i);
                boolean noPicks = "empty".equals(issue.optString("status"));
                if (!noPicks && !"published".equals(issue.optString("status"))) continue;
                valid++;
                if (issue.optBoolean("supplement")) supplements++;
                if (noPicks) { empty++; continue; }
                JSONArray picks = issue.getJSONArray("picks");
                for (int j = 0; j < picks.length(); j++) {
                    JSONObject r = picks.getJSONObject(j).optJSONObject("review");
                    if (r == null || "tracking".equals(r.optString("status"))) { tracking++; continue; }
                    if (!"done".equals(r.optString("status")) || r.optInt("days") != 7
                            || !Double.isFinite(r.optDouble("close")) || !Double.isFinite(r.optDouble("high"))
                            || !Double.isFinite(r.optDouble("low"))) { pending++; continue; }
                    done++;
                    if (r.getDouble("close") > 0) up++;
                    if (r.getDouble("high") > 0) hit++;
                    sum += r.getDouble("close");
                    worst = Math.min(worst, r.getDouble("low"));
                }
            }
            return new JSONObject().put("done", done).put("tracking", tracking).put("pending", pending)
                    .put("count", done + tracking + pending).put("up", up).put("hit", hit)
                    .put("validDays", valid).put("emptyDays", empty).put("failedDays",issues.length()-valid)
                    .put("supplements", supplements)
                    .put("avg", done > 0 ? sum / done : JSONObject.NULL)
                    .put("worst", done > 0 ? worst : JSONObject.NULL);
        } catch (JSONException e) {
            throw new IOException("七日统计数据不完整", e);
        }
    }
}
