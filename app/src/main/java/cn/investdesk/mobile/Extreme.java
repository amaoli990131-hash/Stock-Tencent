package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** The public Eastmoney stock screener defines these two flags as since-listing signals.
 * This class does not derive historical extrema from the local rolling chart. */
public final class Extreme {
    private Extreme() {}
    private static final Pattern SH = Pattern.compile("(?:60[0135]|688)[0-9]{3}");
    private static final Pattern SZ = Pattern.compile("(?:00[0123]|30[012])[0-9]{3}");
    private static final String HI = "NOW_NEWHIGH", LO = "NOW_NEWLOW";
    private static final String URL_BASE =
            "https://datacenter-web.eastmoney.com/wstock/selection/api/data/get"
            + "?type=RPTA_PCNEW_STOCKSELECT&sty=SECURITY_CODE%2CNEW_PRICE%2CNOW_NEWHIGH%2CNOW_NEWLOW%2CMAX_TRADE_DATE"
            + "&source=SELECT_SECURITIES&client=WEB&st=SECURITY_CODE&sr=1";

    public static String load() {
        try {
            Set<String> high = new TreeSet<>(), low = new TreeSet<>();
            String day = read(HI, high, null);
            day = read(LO, low, day);
            // An empty screen is a legitimate outcome. Anchor it to the same provider's trading date.
            if (day == null) {
                JSONObject anchor = request(URL_BASE + "&p=1&ps=1");
                day = anchor.getJSONArray("data").getJSONObject(0).getString("MAX_TRADE_DATE");
            }
            LocalDate date = LocalDate.parse(day), today = LocalDate.now(ZoneOffset.ofHours(8));
            if (date.isAfter(today) || date.isBefore(today.minusDays(15))) return "{}";
            return new JSONObject().put("date", day).put("high", new JSONArray(high))
                    .put("low", new JSONArray(low)).put("source", "东方财富选股器")
                    .put("rule", "取东方财富选股器“今日创历史新高/低”沪深A股名单。上市以来的极值按该平台口径，可能与前复权K线不同。")
                    .toString();
        } catch (Exception invalidOrUnavailable) {
            return "{}";
        }
    }

    private static String read(String flag, Set<String> ids, String day) throws Exception {
        String url = URL_BASE + "&filter=" + URLEncoder.encode("(" + flag + "=\"1\")", "UTF-8") + "&ps=500&p=";
        for (int page = 1; page <= 16; page++) {
            JSONObject result = request(url + page);
            if (result.getInt("currentpage") != page) throw new IOException("Unexpected result page");
            JSONArray rows = result.getJSONArray("data");
            day = collect(rows, flag, ids, day);
            if (!result.getBoolean("nextpage")) return day;
            if (rows.length() == 0) throw new IOException("Missing result page");
        }
        throw new IOException("Incomplete screen");
    }

    static String collect(JSONArray rows, String flag, Set<String> ids, String day) throws Exception {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String code = row.getString("SECURITY_CODE");
            String ticker = row.getString("SECUCODE");
            if (day == null) day = row.getString("MAX_TRADE_DATE");
            if (!day.equals(row.getString("MAX_TRADE_DATE")) || row.getInt(flag) != 1)
                throw new IOException("Mismatched trading date or signal");
            String id;
            if (SH.matcher(code).matches() && ticker.equals(code + ".SH")) id = "sh" + code;
            else if (SZ.matcher(code).matches() && ticker.equals(code + ".SZ")) id = "sz" + code;
            else continue;
            if (!(row.optDouble("NEW_PRICE") > 0) || !ids.add(id))
                throw new IOException("Invalid or duplicate stock");
        }
        return day;
    }

    private static JSONObject request(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "InvestDesk/1.0 (Android)");
            if (c.getResponseCode() != 200) throw new IOException("Screen unavailable");
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (out.size() + n > 512 * 1024) throw new IOException("Screen too large");
                    out.write(buffer, 0, n);
                }
                JSONObject json = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
                if (!json.getBoolean("success")) throw new IOException("Unavailable screen");
                return json.getJSONObject("result");
            }
        } finally {
            c.disconnect();
        }
    }
}
