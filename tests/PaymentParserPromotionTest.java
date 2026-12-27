package org.localledger.autobook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Closed promotion grammar, hostile concatenations, and unchanged legacy JVM formats. */
public final class PaymentParserPromotionTest {
    private static int passed, failed;
    private static final String A = PaymentParser.ALIPAY, W = PaymentParser.WECHAT;
    private static final String PLATFORM = "拼多多平台商户";
    private static final String[] CORE = {"支付成功", "0.01元", PLATFORM, "0.01元"};
    private static final String[] TAIL = {"支付有礼", "1.83元", "到店支付立减红包"};

    public static void main(String[] args) {
        positives();
        boundaries();
        hostileStates();
        ambiguity();
        normalizationAndBounds();
        unchanged();
        generated();
        System.out.println("PaymentParserPromotionTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) throw new AssertionError("Promotion failures: " + failed);
    }

    private static void positives() {
        accept("observed penny payment", false, 1, PLATFORM, false, join(CORE, TAIL));
        accept("notification still review", true, 1, PLATFORM, true, join(CORE, TAIL));
        accept("optional trailing completion", false, 1, PLATFORM, false,
                join(CORE, TAIL, new String[]{"完成"}));
        accept("core completion", false, 1, PLATFORM, false,
                join(CORE, new String[]{"完成"}, TAIL));
        accept("joined platform price", false, 1, PLATFORM, false,
                join(new String[]{"支付成功", "¥0.01", PLATFORM + " ¥0.01"}, TAIL));
        accept("labelled merchant and actual", false, 1230, "小店", false,
                join(new String[]{"付款成功", "实付金额: 12.30", "收款方: 小店"}, TAIL));
        accept("split fields", false, 1230, "小店", false,
                join(new String[]{"支付成功", "实付金额", "¥", "12.30", "收款方", "小店"}, TAIL));
        accept("inline success", false, 1230, "小店", false,
                join(new String[]{"支付成功: ¥12.30", "商户: 小店"}, TAIL));
        accept("direction merchant", false, 1230, "小店", false,
                join(new String[]{"付款成功", "向小店付款12.30元"}, TAIL));
        accept("split reward currency", false, 1, PLATFORM, false,
                join(CORE, new String[]{"支付有礼", "¥", "1.83", "到店支付立减红包"}));
        accept("discount keeps exact reconciliation", false, 794, PLATFORM, false,
                join(new String[]{"支付成功", "¥7.94", PLATFORM, "¥8.20", "网商银行支付享优惠", "-¥0.26",
                        "付款方式", "网商银行储蓄卡(0000)", "完成"}, TAIL));
        accept("actual and discounted header", false, 794, PLATFORM, false,
                join(new String[]{"支付成功", "¥8.20", "实付金额: ¥7.94", PLATFORM,
                        "网商银行支付享优惠", "-¥0.26"}, TAIL));
        accept("explicit excluded amounts", false, 794, "小店", false,
                join(new String[]{"支付成功", "实付: 7.94", "原价: 8.20", "优惠: 0.26", "商户: 小店"}, TAIL));
        accept("same-value payment evidence", false, 1, PLATFORM, false,
                join(CORE, new String[]{"实付: 0.01", "付款金额: 0.01"}, TAIL));
        for (String navigation : new String[]{"查看账单", "申请退款", "退款服务", "对订单有疑问"})
            accept("exact core navigation " + navigation, false, 1, PLATFORM, false,
                    join(CORE, new String[]{navigation}, TAIL));
        PaymentParser.Result r = parse(A, false, join(CORE, new String[]{"订单号: ORDER123"}, TAIL));
        check("only core order retained", r != null && !r.review && "ORDER123".equals(r.orderId), r);
        r = parse(A, false, join(CORE, TAIL));
        check("reward neither paid nor persisted", r != null && r.cents == 1 && r.orderId.isEmpty()
                && !r.merchant.contains("红包") && !r.reason.contains("1.83"), r);
    }

    private static void boundaries() {
        String[] titles = {"支付有礼: 1.83元", "支付有礼到店支付立减红包", "支付有礼 1.83元", "支付有礼:",
                "支付有礼活动", "支付有礼(广告)", "商户: 支付有礼", "> 支付有礼", "支付有 礼", "支付 有礼"};
        for (String title : titles) reject("not independent complete title " + title, A,
                join(CORE, new String[]{title, "1.83元", "到店支付立减红包"}));
        reject("title before success", A, join(TAIL, CORE));
        reject("title between status and payment", A,
                "支付成功", "支付有礼", "1.83元", "到店支付立减红包", "0.01元", "商户: 小店");
        reject("no core amount", A, join(new String[]{"支付成功", "商户: 小店"}, TAIL));
        reject("reward cannot anchor core", A, "支付成功", "支付有礼", "1.83元", "到店支付立减红包");
        reject("unanchored core price", A, join(new String[]{"支付成功", "商户: 小店", "0.01元"}, TAIL));
        reject("unknown leading page", A, join(new String[]{"其他页面"}, CORE, TAIL));
        reject("title is merchant value not delimiter", A,
                "支付成功", "0.01元", "商户", "支付有礼", "1.83元", "到店支付立减红包");
        reject("missing coupon caption", A, join(CORE, new String[]{"支付有礼", "1.83元"}));
        reject("missing reward", A, join(CORE, new String[]{"支付有礼", "到店支付立减红包"}));
        reject("caption before amount", A, join(CORE, new String[]{"支付有礼", "到店支付立减红包", "1.83元"}));
        reject("duplicate title", A, join(CORE, TAIL, TAIL));
        reject("duplicate caption", A, join(CORE, TAIL, new String[]{"到店支付立减红包"}));
        reject("duplicate completion", A, join(CORE, TAIL, new String[]{"完成", "完成"}));
        reject("different coupon not assumed safe", A,
                join(CORE, new String[]{"支付有礼", "1.83元", "大额支付红包"}));
        reject("joined coupon and amount not observed", A,
                join(CORE, new String[]{"支付有礼", "1.83元 到店支付立减红包"}));
        reject("core coupon not erased", A, join(CORE, new String[]{"到店支付立减红包"}, TAIL));
        for (String price : new String[]{"1.83", "0元", "-1.83元", "+1.83元", "1.831元", "01.83元", "1e2元",
                "USD1.83", "1.83美元", "¥1.83美元", "1,83元", "NaN元", "¥1,000,000.01", "1.83元 2.00元"})
            reject("invalid reward " + price, A,
                    join(CORE, new String[]{"支付有礼", price, "到店支付立减红包"}));
    }

    private static void hostileStates() {
        String[] states = {"支付失败", "付款失败", "交易失败", "退款成功", "已退款", "部分退款", "已退回", "退货",
                "收入", "收到付款", "收款成功", "收款金额: 1.83", "资金到账", "转入", "转入成功", "转账失败",
                "转账处理中", "转账成功", "待支付", "待付款", "等待支付", "支付中", "付款处理中", "支付结果未知",
                "交易关闭", "已取消", "已撤销", "账单详情", "交易记录", "聊天", "群聊", "发送消息", "引用消息",
                "文件传输助手", "> 支付成功", "\"支付成功\"", "“支付成功”", "待测试人确认收款", "确认", "待",
                "付款人: 李四", "付款方: 李四", "转账人: 李四", "他人向你转账", "支付 成功", "支付 失败",
                "退 款成功", "收 入", "转 入", "未知状态", "USD1.83", "申请退款中", "申请退款成功",
                "退款服务: 已退款", "查看账单: 已退款", "查看账单详情", "支付成功: ¥1.831"};
        for (String state : states) {
            reject("unsafe core " + state, A, join(CORE, new String[]{state}, TAIL));
            reject("unsafe suffix " + state, A, join(CORE, TAIL, new String[]{state}));
            reject("unsafe inside card " + state, A,
                    join(CORE, new String[]{"支付有礼", "1.83元", state, "到店支付立减红包"}));
            reject("unsafe joined caption " + state, A,
                    join(CORE, new String[]{"支付有礼", "1.83元", "到店支付立减红包 " + state}));
        }
        for (String state : new String[]{"支付成功", "付款成功", "支付成功!", "支付成功: 0.01元",
                "付款成功: 0.01元", "转账完成", "转账成功: 0.01元"}) {
            reject("second success core " + state, A, join(CORE, new String[]{state}, TAIL));
            reject("second success tail " + state, A, join(CORE, TAIL, new String[]{state}));
        }
        reject("two full same payment blocks", A, join(CORE, CORE, TAIL));
        reject("second full payment after promotion", A, join(CORE, TAIL, CORE));
        reject("duplicate same platform block", A, join(CORE, new String[]{PLATFORM, "0.01元"}, TAIL));
        reject("fragmented refund core", A, join(CORE, new String[]{"退", "款成功"}, TAIL));
        reject("fragmented refund tail", A, join(CORE, TAIL, new String[]{"退", "款成功"}));
        reject("fragmented failure core", A, join(CORE, new String[]{"支付", "失败"}, TAIL));
        for (String navigation : new String[]{"查看账单", "申请退款", "退款服务", "对订单有疑问"})
            reject("navigation after ad not blindly waived", A, join(CORE, TAIL, new String[]{navigation}));
        for (String status : new String[]{"待", "待测试人确认收款", "待 测试人", "确认"})
            reject("pending cannot fall back through promotion", A,
                    join(new String[]{"支付成功", "¥0.01", "商户: 小店", status}, TAIL));
    }

    private static void ambiguity() {
        accept("unknown merchant stays review", false, 1, "", true,
                join(new String[]{"支付成功", "0.01元"}, TAIL));
        accept("product fallback stays review", false, 1, "咖啡", true,
                join(new String[]{"支付成功", "0.01元", "商品: 咖啡"}, TAIL));
        accept("merchant conflict stays review", false, 1, "", true,
                join(CORE, new String[]{"收款方: 另一店"}, TAIL));
        accept("order conflict stays review", false, 1, PLATFORM, true,
                join(CORE, new String[]{"订单号: ORDER123", "订单号: ORDER456"}, TAIL));
        accept("orphan amount conflict", false, 1, PLATFORM, true,
                join(CORE, new String[]{"2.00元"}, TAIL));
        accept("actual cannot erase orphan", false, 1, PLATFORM, true,
                join(CORE, new String[]{"实付: 0.01", "2.00元"}, TAIL));
        accept("actual cannot erase generic conflict", false, 1, PLATFORM, true,
                join(CORE, new String[]{"实付: 0.01", "付款金额: 2.00"}, TAIL));
        accept("actual cannot erase header conflict", false, 1, "小店", true,
                join(new String[]{"支付成功", "2.00元", "实付: 0.01", "商户: 小店"}, TAIL));
        accept("actual amount conflict", false, 1, PLATFORM, true,
                join(CORE, new String[]{"实付: 0.01", "实付: 2.00"}, TAIL));
        accept("unreconciled platform amount", false, 794, PLATFORM, true,
                join(new String[]{"支付成功", "¥7.94", PLATFORM, "¥8.20"}, TAIL));
        accept("bad platform discount stays review", false, 794, PLATFORM, true,
                join(new String[]{"支付成功", "¥7.94", PLATFORM, "¥8.20", "网商银行支付享优惠", "-¥0.20"}, TAIL));
        accept("reconciled platform cannot excuse unrelated header", false, 794, PLATFORM, true,
                join(new String[]{"支付成功", "¥99.00", "实付: 7.94", PLATFORM, "¥8.20",
                        "网商银行支付享优惠", "-¥0.26"}, TAIL));
        accept("reconciled platform cannot excuse generic extra", false, 794, PLATFORM, true,
                join(new String[]{"支付成功", "¥7.94", "实付: 7.94", PLATFORM, "¥8.20",
                        "网商银行支付享优惠", "-¥0.26", "付款金额: 99.00"}, TAIL));
        accept("reconciled platform cannot excuse orphan extra", false, 794, PLATFORM, true,
                join(new String[]{"支付成功", "¥7.94", "实付: 7.94", PLATFORM, "¥8.20",
                        "网商银行支付享优惠", "-¥0.26", "¥99.00"}, TAIL));
        for (String unknown : new String[]{"2.00", "0.001元", "¥-2.00", "1.00元/2.00元", "原价", "付款金额: -1.00",
                "支付金额: 1.001", "实付: 0", "商户: 未知商户", "商户: 13800138000", "订单号: ORD-123",
                "订单号: 13800138000", "商户: 支付有礼", "商户: 完成"})
            reject("unexplained/malformed core " + unknown, A, join(CORE, new String[]{unknown}, TAIL));
        for (String field : new String[]{"实付: 2.00", "商户: 另一店", "收款方: 另一店", "订单号: ORDER456",
                "0.01元", "2.00元", "2.00", PLATFORM})
            reject("tail fields cannot disappear " + field, A, join(CORE, TAIL, new String[]{field}));
        reject("tail merchant cannot fill missing core", A,
                join(new String[]{"支付成功", "0.01元"}, TAIL, new String[]{"商户: 小店"}));
    }

    private static void normalizationAndBounds() {
        accept("normalized fullwidth and whitespace", false, 1, PLATFORM, false,
                " 支付成功 ", "￥０．０１", " " + PLATFORM + " ", "￥０．０１", "\t支付有礼\t",
                "￥１．８３", "到店支付立减红包", " 完成 ");
        accept("blank and null nodes", false, 1, PLATFORM, false,
                null, "", "支付成功", "0.01元", PLATFORM, "0.01元", null, " 支付有礼 ", "", "1.83元", "到店支付立减红包");
        for (String control : new String[]{"\u200b", "\u202e", "\u0000", "\n", "\r"}) {
            reject("hidden tail control " + Integer.toHexString(control.charAt(0)), A,
                    join(CORE, new String[]{"支付有礼", "1.83元", "到店支付立减红包" + control}));
            reject("hidden trailing node " + Integer.toHexString(control.charAt(0)), A,
                    join(CORE, TAIL, new String[]{control}));
        }
        reject("embedded page cannot turn into trusted nodes", A,
                "支付成功\n0.01元\n拼多多平台商户\n0.01元\n支付有礼\n1.83元\n到店支付立减红包");
        reject("overlong tail checked before isolation", A, join(CORE, TAIL, new String[]{repeat('x', 513)}));
        List<String> tooMany = new ArrayList<String>(Arrays.asList(join(CORE, TAIL)));
        while (tooMany.size() < 257) tooMany.add("");
        check("all raw lines bounded", PaymentParser.parse(A, tooMany, false) == null, null);
        List<String> tooLong = new ArrayList<String>(Arrays.asList(join(CORE, TAIL)));
        for (int i = 0; i < 70; i++) tooLong.add(repeat('x', 500));
        check("all raw characters bounded", PaymentParser.parse(A, tooLong, false) == null, null);
        List<String> immutable = Collections.unmodifiableList(Arrays.asList(join(CORE, TAIL)));
        PaymentParser.Result r = PaymentParser.parse(A, immutable, false);
        check("immutable caller input", r != null && !r.review && immutable.size() == 7
                && "支付有礼".equals(immutable.get(4)), r);
    }

    private static void unchanged() {
        reject("WeChat never promotion-isolated", W, join(CORE, TAIL));
        reject("WeChat labelled payment still blocks coupon", W,
                join(new String[]{"支付成功", "0.01元", "商户: 小店"}, TAIL));
        reject("WeChat pending not promotion-isolated", W,
                join(new String[]{"支付成功", "待测试人确认收款", "¥0.01"}, TAIL));
        // A transfer receipt appends the same block as pure advertising, so it is cut off
        // rather than invalidating a receipt whose amount is stated above it.
        acceptTransfer("Alipay transfer cuts the trailing promotion block", 1, "张三",
                join(new String[]{"转账成功", "¥0.01", "收款人: 张三"}, TAIL));
        reject("transfer with a coupon before the block stays rejected", A,
                "转账成功", "¥0.01", "收款人: 张三", "红包抵扣 ¥0.50");
        reject("payment success with transfer fields", A,
                join(new String[]{"支付成功", "¥0.01", "转账金额: 0.01", "收款人: 张三"}, TAIL));
        reject("spoofed Alipay package", A + ".fake", join(CORE, TAIL));
        for (String forbidden : new String[]{"红包", "退款成功", "交易失败", "收入", "聊天", "转入"})
            reject("without recognized boundary still forbidden " + forbidden, A, join(CORE, new String[]{forbidden}));
        accept("old whole-page precedence unchanged", false, 794, "小店", false,
                "付款成功", "支付金额: 8.20", "优惠: 0.26", "实付: 7.94", "商户: 小店");
        PaymentParser.Result w = parse(W, false, "支付成功", "¥1.00", "商户: 小店", "支付有礼", "¥2.00");
        check("WeChat orphan still causes review", w != null && w.review && w.cents == 100, w);
    }

    private static void generated() {
        for (int i = 1; i <= 100; i++) {
            String value = (i / 100) + "." + (i % 100 < 10 ? "0" : "") + (i % 100);
            String reward = (i + 10) + ".83元";
            accept("generated exact cents " + i, false, i, PLATFORM, false,
                    "支付成功", value + "元", PLATFORM, value + "元", "支付有礼", reward, "到店支付立减红包");
            reject("generated tail status " + i, A,
                    "支付成功", value + "元", PLATFORM, value + "元", "支付有礼", reward, "到店支付立减红包", "交易失败");
            accept("generated explicit actual with orphan " + i, false, i, PLATFORM, true,
                    "支付成功", value + "元", PLATFORM, value + "元", "实付: " + value, reward,
                    "支付有礼", reward, "到店支付立减红包");
        }
    }

    private static PaymentParser.Result parse(String pkg, boolean notification, String... lines) {
        return PaymentParser.parse(pkg, Arrays.asList(lines), notification);
    }

    private static void acceptTransfer(String name, long cents, String merchant, String... lines) {
        PaymentParser.Result r = parse(A, false, lines);
        check(name, r != null && r.cents == cents && merchant.equals(r.merchant) && !r.review
                && "支付宝".equals(r.channel) && PaymentParser.KIND_TRANSFER.equals(r.kind), r);
    }

    private static void accept(String name, boolean notification, long cents, String merchant,
                               boolean review, String... lines) {
        PaymentParser.Result r = parse(A, notification, lines);
        check(name, r != null && r.cents == cents && merchant.equals(r.merchant) && r.review == review
                && "支付宝".equals(r.channel) && PaymentParser.KIND_PAYMENT.equals(r.kind)
                && r.reason != null && !r.reason.isEmpty() && r.orderId != null, r);
    }

    private static void reject(String name, String pkg, String... lines) {
        PaymentParser.Result r = parse(pkg, false, lines);
        check(name, r == null, r);
    }

    private static void check(String name, boolean ok, PaymentParser.Result r) {
        if (ok) passed++;
        else {
            failed++;
            System.err.println("FAIL " + name + ": " + (r == null ? "null" : r.cents + " / "
                    + r.merchant + " / review=" + r.review + " / " + r.reason));
        }
    }

    private static String[] join(String[]... parts) {
        List<String> lines = new ArrayList<String>();
        for (String[] part : parts) lines.addAll(Arrays.asList(part));
        return lines.toArray(new String[lines.size()]);
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }
}
