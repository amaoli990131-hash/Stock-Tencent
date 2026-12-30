package cn.investdesk.mobile;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** Completed sessions only. Keep the last 120 bars of the financial shortlist,
 * without loading the whole exchange's JSON tree or depending on a WebView. */
final class BriefHistory {
    static final int LENGTH = 120;
    static final Pattern ID = Pattern.compile("(?:sh(?:60[0135]|688)|sz(?:00[0123]|30[012]))[0-9]{3}");
    final int[] days;
    final double[] close, high, low;
    private static final int MAGIC = 0x42483130; // BH10

    BriefHistory(int n) {
        days = new int[n];
        close = new double[n];
        high = new double[n];
        low = new double[n];
    }

    private static void require(boolean good) throws IOException {
        if (!good) throw new IOException("日线数据不完整");
    }

    private static boolean valid(double o, double c, double h, double l, double v) {
        return l > 0 && l <= o && l <= c && h >= o && h >= c && Double.isFinite(h)
                && v > 0 && Double.isFinite(v);
    }

    int last() { return days.length == 0 ? 0 : days[days.length - 1]; }

    // Sohu supplies raw OHLC and that day's exchange reference close. Apply
    // each ex-date ratio backwards, including the join to the previous cache.
    static BriefHistory append(BriefHistory prior, JSONArray rows, int from, int to) throws Exception {
        int count = rows.length(), old = prior == null ? 0 : prior.days.length;
        require(count > 0 && count <= 366 && (old == 0 || prior.last() == from));
        BriefHistory out = new BriefHistory(Math.min(LENGTH, count + old));
        int pos = out.days.length, newer = to + 1;
        double factor = 1;
        for (int i = count - 1; i >= 0 && pos > 0; i--) {
            JSONArray r = rows.getJSONArray(i);
            int day = (int) LocalDate.parse(r.getString(0)).toEpochDay();
            double c = r.getDouble(2), h = r.getDouble(3), l = r.getDouble(4), ref = r.getDouble(6);
            require(r.length() == 7 && day < newer && day > from && (i != count - 1 || day == to)
                    && valid(r.getDouble(1), c, h, l, r.getDouble(5)) && ref > 0 && Double.isFinite(ref));
            newer = day;
            out.days[--pos] = day;
            out.close[pos] = c * factor;
            out.high[pos] = h * factor;
            out.low[pos] = l * factor;
            if (pos > 0) {
                factor *= ref / (i > 0 ? rows.getJSONArray(i - 1).getDouble(2) : prior.close[old - 1]);
                require(factor > 0 && Double.isFinite(factor));
            }
        }
        int start = old - pos;
        for (int i = 0; i < pos; i++) {
            out.days[i] = prior.days[start + i];
            out.close[i] = prior.close[start + i] * factor;
            out.high[i] = prior.high[start + i] * factor;
            out.low[i] = prior.low[start + i] * factor;
        }
        for (int i = 0; i < out.days.length; i++)
            require(valid(out.close[i], out.close[i], out.high[i], out.low[i], 1));
        return out;
    }

    static Map<String, BriefHistory> binary(InputStream stream, Set<String> wanted, int to) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream, 65536));
        require(in.readInt() == 0x49444231); // IDB1
        byte[] date = new byte[10], code = new byte[8];
        in.readFully(date);
        int until = (int) LocalDate.parse(new String(date, StandardCharsets.US_ASCII)).toEpochDay();
        int count = Short.toUnsignedInt(Short.reverseBytes(in.readShort()));
        require(count > 0 && count <= 7000 && until <= to);
        Map<String, BriefHistory> result = new HashMap<>();
        Set<String> seen = new HashSet<>();
        ByteBuffer block = ByteBuffer.allocate(260 * 26).order(ByteOrder.LITTLE_ENDIAN);
        for (int k = 0; k < count; k++) {
            in.readFully(code);
            String id = new String(code, StandardCharsets.US_ASCII);
            int n = Short.toUnsignedInt(Short.reverseBytes(in.readShort()));
            require(ID.matcher(id).matches() && seen.add(id) && n > 0 && n <= 260);
            in.readFully(block.array(), 0, n * 26);
            if (!wanted.contains(id)) continue;
            BriefHistory bars = new BriefHistory(Math.min(n, LENGTH));
            block.position((n - bars.days.length) * 26);
            int last = 0;
            for (int i = 0; i < bars.days.length; i++) {
                int day = Short.toUnsignedInt(block.getShort());
                double o = Integer.toUnsignedLong(block.getInt()) / 10000.0;
                double c = Integer.toUnsignedLong(block.getInt()) / 10000.0;
                double h = Integer.toUnsignedLong(block.getInt()) / 10000.0;
                double l = Integer.toUnsignedLong(block.getInt()) / 10000.0;
                require(day > last && day <= until && valid(o,c,h,l,block.getDouble()));
                bars.days[i] = last = day;
                bars.close[i] = c;
                bars.high[i] = h;
                bars.low[i] = l;
            }
            result.put(id, bars);
        }
        require(in.read() == -1);
        return result;
    }

    static Map<String, BriefHistory> json(InputStream stream, Set<String> wanted, int to) throws Exception {
        // history.py writes one full symbol per line. The APK may have already
        // expanded history.gz to the asset named "history".
        BufferedReader in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8), 65536);
        String header = in.readLine();
        require(header != null && header.endsWith("{"));
        int until = (int) LocalDate.parse(new JSONObject(header + "}}").getString("date")).toEpochDay();
        require(until <= to);
        Map<String, BriefHistory> result = new HashMap<>();
        Set<String> seen = new HashSet<>();
        Map<String,Integer> dates = new HashMap<>();
        String line;
        while ((line = in.readLine()) != null && !line.equals("}}")) {
            require(line.length() > 12 && line.length() <= 65536 && line.startsWith("\"")
                    && line.startsWith("\":[", 9));
            String id = line.substring(1, 9);
            require(ID.matcher(id).matches() && seen.add(id) && seen.size() <= 7000);
            if (!wanted.contains(id)) continue;
            JSONArray rows = new JSONArray(line.substring(11, line.length() - (line.endsWith(",") ? 1 : 0)));
            int n = rows.length();
            require(n > 0 && n <= 260);
            BriefHistory bars = new BriefHistory(Math.min(n, LENGTH));
            int last = 0;
            for (int i = 0; i < bars.days.length; i++) {
                JSONArray r = rows.getJSONArray(n - bars.days.length + i);
                int day = dates.computeIfAbsent(r.getString(0), d -> (int) LocalDate.parse(d).toEpochDay());
                double c = r.getDouble(2), h = r.getDouble(3), l = r.getDouble(4);
                require(day > last && day <= until && valid(r.getDouble(1),c,h,l,r.getDouble(5)));
                bars.days[i] = last = day;
                bars.close[i] = c;
                bars.high[i] = h;
                bars.low[i] = l;
            }
            result.put(id, bars);
        }
        require(line != null && in.readLine() == null);
        return result;
    }

    static void save(File file, Map<String, BriefHistory> map) throws IOException {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(MAGIC);
            out.writeInt(map.size());
            for (Map.Entry<String, BriefHistory> e : map.entrySet()) {
                BriefHistory bars = e.getValue();
                out.writeUTF(e.getKey());
                out.writeInt(bars.days.length);
                for (int i = 0; i < bars.days.length; i++) {
                    out.writeInt(bars.days[i]);
                    out.writeDouble(bars.close[i]);
                    out.writeDouble(bars.high[i]);
                    out.writeDouble(bars.low[i]);
                }
            }
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static Map<String, BriefHistory> restore(File file, int to) throws IOException {
        Map<String, BriefHistory> map = new HashMap<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            require(in.readInt() == MAGIC);
            int count = in.readInt();
            require(count >= 0 && count <= 7000);
            for (int k = 0; k < count; k++) {
                String id = in.readUTF();
                int n = in.readInt();
                require(ID.matcher(id).matches() && !map.containsKey(id) && n > 0 && n <= LENGTH);
                BriefHistory b = new BriefHistory(n);
                int last = 0;
                for (int i = 0; i < n; i++) {
                    int day = in.readInt();
                    double c = in.readDouble(), h = in.readDouble(), l = in.readDouble();
                    require(day > last && day <= to && valid(c,c,h,l,1));
                    b.days[i] = last = day;
                    b.close[i] = c;
                    b.high[i] = h;
                    b.low[i] = l;
                }
                map.put(id, b);
            }
            require(in.read() == -1);
        }
        return map;
    }

    private static Map<String, BriefHistory> assets(Context c, Set<String> ids, int to) {
        for (String name : new String[]{"history.bin", "history", "history.gz"}) {
            try (InputStream stream = c.getAssets().open(name)) {
                if (name.endsWith(".bin")) return binary(stream, ids, to);
                if (!name.endsWith(".gz")) return json(stream, ids, to);
                try (GZIPInputStream gzip = new GZIPInputStream(stream, 65536)) { return json(gzip,ids,to); }
            } catch (Exception unavailable) { /* Try the next format, then the daily service. */ }
        }
        return Collections.emptyMap();
    }

    static synchronized Map<String, BriefHistory> load(Context context, Set<String> ids, LocalDate target,
                                                       long deadline, int maxCalls) throws Exception {
        int to = (int) target.toEpochDay();
        File file = new File(context.getCacheDir(), "brief-history.dat");
        Map<String, BriefHistory> cache;
        try { cache = restore(file, to); } catch (IOException missing) { cache = new HashMap<>(); }
        Set<String> missing = new HashSet<>(ids);
        missing.removeAll(cache.keySet());
        boolean changed = false;
        // Do not decode the entire bundled stream on every retry for a new
        // listing that did not yet exist when the APK was built.
        if (!missing.isEmpty() && (cache.isEmpty() || missing.size() > 20)) {
            Map<String, BriefHistory> seed = assets(context, missing, to);
            cache.putAll(seed);
            changed = !seed.isEmpty();
        }
        Map<Integer,List<String>> requests = new TreeMap<>(Comparator.reverseOrder());
        for (String id : ids) {
            BriefHistory old = cache.get(id);
            if (old != null && old.last() == to) continue;
            int from = old != null && old.last() >= to - 235 ? old.last() : to - 235;
            requests.computeIfAbsent(from, key -> new ArrayList<>()).add(id);
        }
        int failed = 0;
        outer: for (Map.Entry<Integer,List<String>> group : requests.entrySet()) {
            int from = group.getKey(), batch = Math.min(60, 3600 / (to - from + 5));
            List<String> list = group.getValue();
            for (int i = 0; i < list.size(); i += batch) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (maxCalls-- <= 0 || failed >= 3 || System.currentTimeMillis() >= deadline) break outer;
                List<String> part = list.subList(i, Math.min(i + batch, list.size()));
                JSONObject data = new JSONObject(Daily.fill(String.join(",", part),
                        LocalDate.ofEpochDay(from).toString(), target.toString())).optJSONObject("data");
                boolean any = false;
                for (String id : part) {
                    JSONArray rows = data == null ? null : data.optJSONArray(id);
                    if (rows == null || rows.length() == 0) continue;
                    BriefHistory old = cache.get(id);
                    try {
                        cache.put(id, append(old != null && old.last() == from ? old : null, rows, from, to));
                        any = changed = true;
                    } catch (Exception badRow) { /* Only drop the affected ticker. */ }
                }
                failed = any ? 0 : failed + 1;
            }
        }
        if (cache.size() > 7000) cache.keySet().retainAll(ids);
        if (changed) {
            try { save(file, cache); } catch (IOException ignored) { /* Still usable this run. */ }
        }
        cache.entrySet().removeIf(e -> !ids.contains(e.getKey()) || e.getValue().last() != to);
        return cache;
    }
}
