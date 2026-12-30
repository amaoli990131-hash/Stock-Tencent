package cn.investdesk.mobile;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;

/** All text is synthetic. The held-out cases are separate from the examples
 * in the production classifier, and do not measure market prediction. */
public final class BriefCommentTest {
    private static int checks;
    private static void check(boolean pass, String label) {
        if (!pass) throw new AssertionError(label);
        checks++;
    }
    private static JSONObject pick() throws Exception {
        return BriefEngine.demo().getJSONArray("picks").getJSONObject(0);
    }
    private static JSONObject evidence(String title) throws Exception {
        return new JSONObject().put("title",title).put("url","https://example.org/filing")
                .put("published","2026-12-30 10:10:00").put("received","2026-12-30 13:58:02")
                .put("verified","2026-12-30 14:00:00");
    }
    private static String summarize(JSONObject source) throws Exception {
        return BriefComment.describe(pick().put("sources",new JSONArray().put(source)));
    }
    private static void topics() {
        String[][] examples = {
            {"前三季度公司净利润同比增长","企业营业收入实现增长","本年度经营现金流转为正值",
             "半年度业绩预增说明","净利润同比增加的原因"},
            {"本周股价上涨幅度扩大","近期股价突破前期高点","股价位于均线上方运行",
             "近二十日价格上涨明显","股价连续上涨三日"},
            {"关于公司中标项目的提示","客户批量订单已交付","签订海外供货合同公告",
             "生产线建成并正式投产","设备销售协议签署公告"},
            {"首次回购公司股份公告","控股股东增持股份的进展","员工增持公司股票",
             "股份回购方案已通过","实际控制人增持计划完成"},
            {"关于收到监管警示函的说明","重大诉讼影响生产经营","近期最大回撤明显扩大",
             "股票交易存在追高风险","关于立案调查的风险提示"},
            {"股东大会会议通知","修订公司章程部分内容","变更办公地址及电话",
             "监事会会议决议","独立董事候选人简历"}
        };
        int matched = 0, total = 0;
        for (int i=0;i<examples.length;i++) {
            for (String text : examples[i]) {
                BriefComment.Topic actual = BriefComment.classify(text);
                if (actual.ordinal()==i) matched++;
                else System.out.println("Held out " + text + " -> " + actual);
                total++;
            }
        }
        System.out.println("Held-out topic matches " + matched + "/" + total);
        check(matched>=26,"held-out topics");
    }
    public static void main(String[] args) throws Exception {
        topics();
        JSONObject p = pick();
        String original = p.toString();
        String comment = BriefComment.describe(p);
        check(comment.contains("营收同比增长") && comment.contains("追高风险"),"growth and risk");
        check(comment.equals(BriefComment.describe(p)) && p.toString().equals(original),"deterministic and read-only");
        check(!comment.contains("新订单"),"unverified phrases never quoted");
        check(BriefComment.describe(null).isEmpty(),"missing pick");
        check(BriefComment.describe(new JSONObject()).isEmpty(),"empty pick");
        check(BriefComment.describe(pick().put("reason","")).isEmpty(),"missing reasoning");
        check(BriefComment.describe(pick().put("risk","")).isEmpty(),"missing risk");
        check(BriefComment.describe(pick().put("score",69)).isEmpty(),"below threshold");
        check(BriefComment.describe(pick().put("delta",4)).isEmpty(),"inconsistent points");
        check(BriefComment.describe(pick().put("rev","42")).isEmpty(),"non-numeric metric");
        check(BriefComment.describe(pick().put("reason","大幅增长 300%，稳赚。")).isEmpty(),"unsupported claim");
        check(BriefComment.describe(pick().put("flowTTM",-1)).isEmpty(),"contradictory operating cash flow");
        check(BriefComment.describe(pick().put("profit",101)).isEmpty(),"mismatched earnings");
        check(BriefComment.describe(pick().put("risk","请买入")).isEmpty(),"unsubstantiated risk");
        check(BriefComment.describe(pick().put("high",100)).contains("最大回撤"),"no unsupported breakout");
        check(BriefComment.describe(pick().put("risk","近 120 日最大回撤 99.9%。")).isEmpty(),"mismatched drawdown");
        JSONObject trend = pick().put("rev",15).put("profit",20);
        trend.put("reason",String.format(Locale.CHINA,
                "营收同比增长 15.0%%，净利润同比增长 20.0%%，近四季经营现金流为正。现价高于 20 日均线，近 20 日上涨 %.1f%%。",trend.getDouble("r20")));
        check(BriefComment.describe(trend).contains("均线"),"stronger trend chosen");
        String title = "签订设备供货合同公告";
        check(summarize(evidence(title)).contains("《"+title+"》"),"verified title at cutoff");
        check(!summarize(evidence(title).put("verified","2026-12-30 14:00:01")).contains(title),"late check");
        check(!summarize(evidence(title).put("received","2026-12-30 14:00:05")).contains(title),"late receipt");
        check(!summarize(evidence(title).put("published","2026-12-30")).contains(title),"missing publication time");
        check(!summarize(evidence(title).put("url","file:///private")).contains(title),"local URI");
        check(!summarize(evidence(title).put("url","https://example.org@localhost")).contains(title),"ambiguous origin");
        check(!summarize(evidence("网传公司签订供货合同")).contains("网传"),"rumor");
        check(!summarize(evidence("重大供货合同终止公告")).contains("合同"),"no positive inference from termination");
        check(!summarize(evidence("中标项目公告<script>")).contains("script"),"unsafe title");
        check(!summarize(evidence("股东大会会议通知")).contains("股东大会"),"administrative title");
        check(!summarize(evidence("不相关文本")).contains("不相关"),"no known topic");
        JSONObject negative = pick().put("delta",-1).put("score",p.getDouble("baseScore")-1)
                .put("sources",new JSONArray().put(evidence("收到监管警示函公告")));
        check(BriefComment.describe(negative).contains("监管警示函"),"negative signal shows verified risk");
        check(BriefComment.classify(null)==BriefComment.Topic.OTHER,"classifier abstains");
        System.out.println("Brief comment checks passed: " + checks);
    }
}
