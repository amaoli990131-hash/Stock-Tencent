package cn.investdesk.mobile;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Fetch a complete exchange directory off the UI thread. No JS evaluation or disk writes. */
public final class Universe {
    private Universe() {}

    private static final String SH = "https://www.sse.com.cn/js/common/ssesuggestdata.js";
    private static final String SZ = "https://www.szse.cn/api/report/ShowReport?SHOWTYPE=xlsx&CATALOGID=1110&TABKEY=tab1";
    private static final Pattern ENTRY = Pattern.compile(
            "val:\"((?:60[0135]|688)[0-9]{3})\",val2:\"([^\"\\r\\n]{1,40})\"");
    private static final Pattern SZ_CODE = Pattern.compile("(?:00[0123]|30[012])[0-9]{3}");
    private static final Pattern NAME = Pattern.compile("[\\p{L}0-9*-]{1,24}");
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern CELL = Pattern.compile(
            "<c r=\"([EFG])([0-9]{1,6})\"[^>]{0,100}><is><t[^>]{0,40}>([^<]{1,50})</t></is></c>");

    /** Empty object signals failure. The caller can keep a previous complete snapshot. */
    public static String load() {
        try {
            LocalDate today = LocalDate.now(ZoneOffset.ofHours(8));
            Map<String, String> stocks = new TreeMap<>();
            byte[] sh = get(SH, "https://www.sse.com.cn/assortment/stock/list/share/", 512 * 1024);
            shanghai(new String(sh, StandardCharsets.UTF_8), stocks);
            byte[] sz = get(SZ, "https://www.szse.cn/market/product/stock/list/index.html", 2 * 1024 * 1024);
            shenzhen(worksheet(sz), today, stocks);
            if (stocks.size() < 5000 || stocks.size() > 7000) return "{}";
            return new JSONObject().put("date", today.toString())
                    .put("source", "上海证券交易所、深圳证券交易所")
                    .put("stocks", new JSONObject(stocks)).toString();
        } catch (Exception invalidOrUnavailable) {
            return "{}";
        }
    }

    private static byte[] get(String url, String referrer, int limit) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(7000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) InvestDesk/1.0");
            connection.setRequestProperty("Referer", referrer);
            if (connection.getResponseCode() != 200 || connection.getContentLengthLong() > limit)
                throw new IOException("Unexpected exchange response");
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (bytes.size() + n > limit) throw new IOException("Directory over limit");
                    bytes.write(buffer, 0, n);
                }
                return bytes.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void add(Map<String, String> stocks, String id, String raw) throws IOException {
        String name = SPACES.matcher(Normalizer.normalize(raw, Normalizer.Form.NFKC)).replaceAll("");
        if (!NAME.matcher(name).matches() || stocks.put(id, name) != null)
            throw new IOException("Unexpected or duplicate listing");
    }

    private static void shanghai(String suggestionFile, Map<String, String> stocks) throws IOException {
        int main = 0, star = 0;
        Matcher m = ENTRY.matcher(suggestionFile);
        while (m.find()) {
            String code = m.group(1);
            add(stocks, "sh" + code, m.group(2));
            if (code.startsWith("688")) star++; else main++;
        }
        if (main < 1500 || star < 500 || !suggestionFile.contains("return _t;"))
            throw new IOException("Incomplete SSE directory");
    }

    // Keep only the first worksheet in memory. Charge *all* expanded entries
    // against the budget, including those we ignore. Never extract to disk.
    private static String worksheet(byte[] xlsx) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
            int entries = 0, remaining = 10 * 1024 * 1024;
            byte[] buffer = new byte[16384];
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > 64) throw new IOException("Too many ZIP entries");
                boolean wanted = "xl/worksheets/sheet1.xml".equals(entry.getName());
                ByteArrayOutputStream sheet = wanted ? new ByteArrayOutputStream() : null;
                int n;
                while ((n = zip.read(buffer)) != -1) {
                    remaining -= n;
                    if (remaining < 0) throw new IOException("Expanded XLSX over limit");
                    if (wanted) sheet.write(buffer, 0, n);
                }
                if (wanted) return sheet.toString("UTF-8");
            }
        }
        throw new IOException("No worksheet");
    }

    // SZSE currently uses inline strings in columns E, F, G. Require the
    // header and every row to match so a format change cannot silently remove stocks.
    private static void shenzhen(String xml, LocalDate today, Map<String, String> stocks) throws IOException {
        int main = 0, growth = 0, row = 0, column = 0;
        String[] cells = new String[3];
        Matcher match = CELL.matcher(xml);
        while (match.find()) {
            if (match.group(1).charAt(0) != 'E' + column || Integer.parseInt(match.group(2)) != row + 1)
                throw new IOException("Missing SZSE cells");
            cells[column++] = match.group(3);
            if (column < 3) continue;
            column = 0;
            if (++row == 1) {
                if (!"A股代码".equals(cells[0]) || !"A股简称".equals(cells[1]) || !"A股上市日期".equals(cells[2]))
                    throw new IOException("Unknown SZSE columns");
                continue;
            }
            if (!SZ_CODE.matcher(cells[0]).matches()) throw new IOException("Unexpected SZSE code");
            if (LocalDate.parse(cells[2]).isAfter(today)) continue;
            add(stocks, "sz" + cells[0], cells[1]);
            if (cells[0].startsWith("30")) growth++; else main++;
        }
        if (main < 1300 || growth < 1350 || column != 0 || !xml.contains("</sheetData>")
                || !xml.startsWith("<row r=\"" + row + "\"", xml.lastIndexOf("<row ")))
            throw new IOException("Incomplete SZSE directory");
    }
}
