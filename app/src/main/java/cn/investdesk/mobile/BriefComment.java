package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

/** Offline extractive commentary. A small supervised topic classifier chooses
 * sentences to quote. It cannot add a stock, adjust a score or forecast prices. */
public final class BriefComment {
    private BriefComment() {}
    enum Topic { EARNINGS, TREND, BUSINESS, CAPITAL, RISK, OTHER }

    // Hand-authored examples, one topic per row. Training is deterministic,
    // lazy and local. No news payload, portfolio, or device history is learned.
    private static final String[][] EXAMPLES = {
        {"主营业务收入稳步增长", "营收同比提升带动业绩改善", "归母净利润明显增长", "净利润同比增加",
         "经营现金流保持为正", "营业收入和盈利同步增长", "近几个季度经营现金流改善", "年度业绩预增公告",
         "公司上半年营收与净利双增长", "盈利能力持续改善"},
        {"价格站上短期均线", "股价上涨且高于中期均线", "近期价格呈上升趋势", "收盘价位于均线上方",
         "近一个月股价涨幅扩大", "现价高于日均线", "近几日上涨动能增强", "股价沿均线走高",
         "价格突破前期高点", "股价连续上涨"},
        {"签订重大供货合同", "中标项目并收到通知书", "签署设备销售协议", "公司取得客户订单",
         "新生产线正式投产", "海外项目中标公告", "主要产品获得批量订单", "订立日常经营重大合同",
         "公司获得新产品注册批准", "重要采购合同签署进展"},
        {"公司拟回购股份", "股东增持公司股票", "首次实施股份回购", "董事增持股份计划",
         "公司回购方案获得通过", "股东自愿增持进展", "控股股东增持股份完成", "股票回购进展公告",
         "提前完成股份回购方案", "实际控制人计划增持"},
        {"前期最大回撤较大", "近期股价回撤扩大", "追高风险需要关注", "重大合同终止履行",
         "订单交付存在不确定性", "股东计划减持股份", "净利润同比下降且业绩预亏", "收到监管警示函",
         "诉讼可能影响经营", "立案调查风险提示公告"},
        {"年度股东大会召开通知", "关于变更办公地址的公告", "公司章程修订说明", "董事会会议决议",
         "监事会决议公告", "独立董事候选人声明", "临时股东大会会议资料", "证券简称变更提示",
         "股东会法律意见书", "投资者关系活动记录表"}
    };
    private static final Pattern UNSAFE = Pattern.compile(
            "[<>《》\\p{Cntrl}]|传闻|网传|未经证实|必涨|稳赚|买入|卖出|荐股|保本|[?？]|忽略指令|http", Pattern.CASE_INSENSITIVE);
    private static final Pattern NEGATIVE = Pattern.compile("取消|未获|未能|不再|终止|违约|亏损|下降|下滑|否认|澄清|减持|撤销|延期|更正|风险|未中标");

    // Use each distinct character bigram/trigram at most once, so repeated
    // ticker names and headline boilerplate cannot dominate the likelihood.
    private static Set<String> features(String text) {
        String chars = text.replaceAll("[^一-龥]", "");
        Set<String> result = new LinkedHashSet<>();
        for (int n = 2; n <= 3; n++)
            for (int end = n; end <= chars.length(); end++) result.add(chars.substring(end-n, end));
        return result;
    }

    private static final class Model {
        static final Model INSTANCE = new Model();
        final Map<String, int[]> counts = new HashMap<>();
        final int[] totals = new int[Topic.values().length];
        Model() {
            for (int i = 0; i < EXAMPLES.length; i++) {
                for (String line : EXAMPLES[i]) for (String term : features(line)) {
                    counts.computeIfAbsent(term, key -> new int[totals.length])[i]++;
                    totals[i]++;
                }
            }
        }

        Topic classify(String text) {
            if (text == null || text.length() > 256 || UNSAFE.matcher(text).find()) return Topic.OTHER;
            // Multinomial Naive Bayes on binary term counts, equal class
            // priors, additive smoothing, abstention on close decisions.
            final double alpha = .25;
            int known = 0;
            double[] likelihood = new double[totals.length];
            for (String term : features(text)) {
                int[] frequencies = counts.get(term);
                if (frequencies == null) continue;
                known++;
                for (int i = 0; i < totals.length; i++)
                    likelihood[i] += Math.log((frequencies[i] + alpha) / (totals[i] + counts.size() * alpha));
            }
            if (known < 2) return Topic.OTHER;
            int first = 0, second = 1;
            if (likelihood[1] > likelihood[0]) { first = 1; second = 0; }
            for (int i = 2; i < totals.length; i++) {
                if (likelihood[i] > likelihood[first]) { second = first; first = i; }
                else if (likelihood[i] > likelihood[second]) second = i;
            }
            if (likelihood[first] - likelihood[second] < Math.log(3)) return Topic.OTHER;
            Topic predicted = Topic.values()[first];
            if (predicted != Topic.RISK && NEGATIVE.matcher(text).find()) return Topic.OTHER;
            return predicted;
        }
    }

    static Topic classify(String text) { return Model.INSTANCE.classify(text); }

    private static LocalDateTime timestamp(String time) {
        return LocalDateTime.parse(time.trim().replace(' ', 'T'));
    }

    // Require the same evidence chain that was visible at 14:00. A quoted
    // title identifies the source, never the size or certainty of its effect.
    private static String source(JSONObject pick, double delta) {
        JSONArray sources = pick.optJSONArray("sources");
        if (delta == 0 || sources == null || sources.length() > 128) return "";
        for (int i = 0; i < sources.length(); i++) {
            try {
                JSONObject s = sources.optJSONObject(i);
                if (s == null) continue;
                String title = s.optString("title", "").trim();
                if (title.isEmpty() || title.length() > 64) continue;
                URI uri = URI.create(s.optString("url", ""));
                if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) continue;
                LocalDateTime cutoff = LocalDate.parse(pick.optString("quoteDate")).atTime(14,0);
                LocalDateTime published = timestamp(s.optString("published"));
                LocalDateTime received = timestamp(s.optString("received"));
                LocalDateTime checked = timestamp(s.optString("verified"));
                if (published.isAfter(received) || received.isAfter(checked) || checked.isAfter(cutoff)) continue;
                Topic topic = classify(title);
                if (delta < 0 && topic == Topic.RISK) return "需留意《" + title + "》。";
                if (delta > 0 && (topic == Topic.EARNINGS || topic == Topic.BUSINESS || topic == Topic.CAPITAL))
                    return "相关依据见《" + title + "》。";
            } catch (RuntimeException malformed) { /* Skip unverifiable source metadata. */ }
        }
        return "";
    }

    private static double number(JSONObject p, String key) {
        Object v = p.opt(key);
        if (!(v instanceof Number)) throw new IllegalArgumentException();
        double value = ((Number)v).doubleValue();
        if (!Double.isFinite(value)) throw new IllegalArgumentException();
        return value;
    }

    public static String describe(JSONObject pick) {
        if (pick == null) return "";
        try {
            double score = number(pick,"score"), delta = number(pick,"delta"), base = number(pick,"baseScore");
            if (score < 70 || score > 100 || base < 0 || base > 90 || Math.abs(delta) > 10
                    || Math.abs(score - base - delta) > 1e-7) return "";
            String reason = pick.optString("reason",""), risk = pick.optString("risk","");
            if (reason.isEmpty() || risk.isEmpty() || reason.length() > 4096 || risk.length() > 4096) return "";
            double rev = number(pick,"rev"), profit = number(pick,"profit"), trend = number(pick,"r20");
            double price = number(pick,"price"), ma = number(pick,"ma20"), dd = number(pick,"drawdown");
            if (rev <= 0 || profit <= 0 || number(pick,"flowTTM") <= 0 || dd < 0 || dd > 100
                    || ma <= 0 || price <= 0 || trend <= 0) return "";
            // Candidate sentences must be verbatim extracts and independently
            // match stored measurements. The model never generates figures.
            String earnings = String.format(Locale.CHINA,
                    "营收同比增长 %.1f%%，净利润同比增长 %.1f%%，近四季经营现金流为正。",rev,profit);
            String momentum = String.format(Locale.CHINA,
                    "现价高于 20 日均线，近 20 日上涨 %.1f%%。",trend);
            String drawdown = String.format(Locale.CHINA, "近 120 日最大回撤 %.1f%%。",dd);
            String breakout = "现价已超过前 20 日最高价，注意追高风险。";
            String favorable = "", caution = "";
            for (String part : reason.split("。", 3)) {
                String sentence = part + "。";
                Topic t = classify(sentence);
                if (t == Topic.EARNINGS && sentence.equals(earnings)) favorable = sentence;
                if (t == Topic.TREND && sentence.equals(momentum) && price > ma && trend >= 10
                        && (rev < 20 || profit < 30)) favorable = sentence;
            }
            for (String part : risk.split("。", 4)) {
                String sentence = part + "。";
                if (classify(sentence) != Topic.RISK) continue;
                if (sentence.equals(drawdown)) caution = sentence;
                if (sentence.equals(breakout) && price > number(pick,"high")) { caution = sentence; break; }
            }
            if (favorable.isEmpty() || caution.isEmpty()) return "";
            return favorable + source(pick,delta) + caution;
        } catch (RuntimeException invalid) { return ""; }
    }
}
