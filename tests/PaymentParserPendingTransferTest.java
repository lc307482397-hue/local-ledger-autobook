package org.localledger.autobook;

import java.util.Arrays;
import java.util.Collections;

/**
 * A waiting WeChat transfer is money already out of this account: the screen path books it as
 * an expense immediately. Only a notification-sourced copy stays a review candidate.
 */
public final class PaymentParserPendingTransferTest {
    private static int passed, failed;
    private static final String W = PaymentParser.WECHAT, A = PaymentParser.ALIPAY;
    private static final String NAME = "测试收款人";
    private static final String REASON = "转账已发出，按支出记账";
    private static final String REVIEW_REASON = "已付款但待对方确认收款，须核对官方记录";

    public static void main(String[] args) {
        candidate("observed screenshot, anonymized", false, 100,
                "支付成功", "待 测试收款人 确认收款", "¥1.00", "完成");
        candidate("compact status", false, 100, "支付成功", "待测试收款人确认收款", "¥1.00");
        candidate("split recipient", false, 100, "支付成功", "待", NAME, "确认收款", "¥1.00", "完成");
        candidate("split status suffix", false, 100, "支付成功", "待 测试收款人", "确认收款", "¥1.00");
        candidate("split status prefix", false, 100, "支付成功", "待", "测试收款人 确认收款", "¥1.00");
        candidate("split currency", false, 100, "支付成功", "待", NAME, "确认收款", "¥", "1.00", "完成");
        candidate("single status and amount row", false, 100,
                "支付成功", "待 测试收款人 确认收款 ¥1.00", "完成");
        candidate("split suffix with amount", false, 100,
                "支付成功", "待 测试收款人", "确认收款 ¥1.00", "完成");
        candidate("normalized width", false, 100, " 支付成功 ", "待 测试收款人 确认收款", "￥１．００", "完成");
        candidate("smallest CNY candidate", false, 1, "支付成功", "待测试收款人确认收款", "¥0.01");
        candidate("thousands CNY candidate", false, 123456, "支付成功", "待测试收款人确认收款", "¥1,234.56");
        candidate("maximum CNY candidate", false, 100000000, "支付成功", "待测试收款人确认收款", "¥1,000,000.00");
        candidate("empty/null nodes ignored", false, 100, null, " ", "支付成功", "待测试收款人确认收款", "¥1.00", "完成");
        candidate("notification never automatic", true, 100,
                "支付成功", "待 测试收款人 确认收款", "¥1.00", "完成");
        for (String amount : new String[]{"人民币1.00", "RMB1.00", "CNY 1.00", "1.00元", "￥1.00元"})
            candidate("explicit CNY " + amount, false, 100, "支付成功", "待测试收款人确认收款", amount);
        for (String pkg : new String[]{A, W + ".fake", "COM.TENCENT.MM", "example.fake", "", null})
            reject("exact WeChat package only", pkg, "支付成功", "待测试收款人确认收款", "¥1.00", "完成");
        // WeChat prints "转账成功" above the waiting card: the money left this account and the
        // payee has not accepted yet. "付款成功" would contradict the waiting state.
        candidate("transfer sent, waiting for the payee", false, 100,
                "转账成功", "待测试收款人确认收款", "¥1.00");
        candidate("transfer done, waiting for the payee", false, 100,
                "转账完成", "待测试收款人确认收款", "¥1.00");
        for (String success : new String[]{"付款成功", "支付完成", "支付成功了吗",
                "支付成功: ¥1.00", "好友: 支付成功", "支付成功!", "支付成功 待测试收款人确认收款 ¥1.00"})
            reject("only standalone observed success", W, success, "待测试收款人确认收款", "¥1.00");
        candidateAnon("anonymous counterparty card", 100, "支付成功", "待对方确认收款", "¥1.00", "完成");
        for (String status : new String[]{"待确认收款", "待 确认收款", "待我确认收款",
                "待你确认收款", "待您确认收款", "待本人确认收款", "待自己确认收款", "待未知确认收款",
                "待手机号13800138000确认收款", "待测试138 0013 8000确认收款", "待测试138-0013-8000确认收款",
                "待测试１２３确认收款", "待测试1确认收款", "待银行卡6222020000012345确认收款",
                "待测试\t收款人确认收款", "待测试\u200b收款人确认收款", "待测试\u202e收款人确认收款",
                "待测试\n收款人确认收款", "待测试\r收款人确认收款", "待测试\u0000收款人确认收款",
                "待测试支付成功确认收款", "待测试转账确认收款", "待https://example.invalid确认收款"})
            reject("unsafe/ambiguous recipient", W, "支付成功", status, "¥1.00", "完成");
        for (String amount : new String[]{"1.00", "0", "¥0.00", "¥-1.00", "¥+1.00", "¥1.001", "¥01.00",
                "¥1,00.00", "¥1,000,000.01", "¥1e2", "¥NaN", "USD1.00", "$1.00", "HKD1.00", "¥1.00美元"})
            reject("unqualified pending amount", W, "支付成功", "待测试收款人确认收款", amount);
        // The real card has no "支付成功" headline; the amount sits above the heading and
        // unrelated nodes (title bar, balance, transfer note) surround it. Those shapes are
        // accepted, but every contradictory value below still fails.
        candidate("real card without a success headline", false, 100,
                "待测试收款人确认收款", "¥1.00");
        candidate("amount above the heading", false, 100,
                "¥1.00", "待测试收款人确认收款");
        candidate("unknown title bar above the card", false, 100,
                "其他页面", "待测试收款人确认收款", "¥1.00");
        candidate("unrelated node after the card", false, 100,
                "待测试收款人确认收款", "¥1.00", "其他字段");
        candidate("two completion buttons", false, 100,
                "待测试收款人确认收款", "¥1.00", "完成", "完成");
        reject("missing amount", W, "支付成功", "待测试收款人确认收款", "完成");
        reject("labelled amount unknown layout", W, "支付成功", "待测试收款人确认收款", "转账金额: 1.00");
        reject("split bare amount not currency", W, "支付成功", "待", NAME, "确认收款", "1.00");
        reject("detached currency number", W, "支付成功", "待测试收款人确认收款", "¥", "其他字段", "1.00");
        reject("unknown status fragmentation", W, "支付成功", "待测试", "收款人", "确认收款", "¥1.00");
        // Two currency values on one screen: the amount is not established.
        reject("two different currency values", W, "¥1.00", "待测试收款人确认收款", "¥2.00");
        // A labelled amount that disagrees with the headline cannot be reconciled.
        reject("labelled amount disagrees", W, "¥1.00", "待测试收款人确认收款", "实付金额: 2.00");
        // A merchant field proves this is a payment page quoting the waiting phrase.
        reject("merchant field on a waiting card", W, "待测试收款人确认收款", "¥1.00", "商户: 测试商店");
        for (String extra : new String[]{"支付失败", "付款失败", "转账失败", "转账处理中", "退款成功", "已退款",
                "已退回", "已取消", "待付款", "等待收款", "待收款", "对方已收款", "已收款", "转入",
                "他人向你转账", "付款人: 测试付款人", "付款方: 测试付款人", "转账人: 测试付款人", "收款成功",
                "聊天", "引用消息", "> 支付成功", "历史记录", "交易记录", "账单详情", "查看账单: 已退款",
                "USD1.00", "￥2.00", "￥1.00", "实付金额: 2.00", "实付金额: -1.00", "转账成功", "支付成功",
                "待另一个测试人确认收款", "收款人: 另一个测试人", "手机号13800138000"})
            reject("unsafe/contradictory state", W, "支付成功", "待测试收款人确认收款", "¥1.00", extra);
        for (String pkg : new String[]{W, A}) {
            reject("merchant name is not a pending/paid transaction", pkg,
                    "支付成功", "¥1.00", "商户: 待确认收款便利店");
            reject("pending text cannot fall back to ordinary payment", pkg,
                    "支付成功", "¥1.00", "商户: 测试商店", "待测试收款人确认收款");
            reject("split unknown pending cannot fall back", pkg,
                    "支付成功", "¥1.00", "商户: 测试商店", "待", NAME, "确认", "收款");
            reject("detached confirmation cannot fall back", pkg,
                    "支付成功", "¥1.00", "商户: 测试商店", "确认", "其他字段", "收款");
            reject("spaced confirmation cannot fall back", pkg,
                    "支付成功", "¥1.00", "商户: 测试商店", "待 测试收款人 确认 收款");
            reject("unknown waiting only cannot fall back", pkg,
                    "支付成功", "¥1.00", "商户: 测试商店", "待", NAME, "未知状态");
            reject("old transfer pending negative stays rejected", pkg,
                    "转账成功", "¥1.00", "收款人: 测试人", "待收款");
            reject("transfer-success waiting recipient never auto", pkg,
                    "转账成功", "¥1.00", "收款人: 测试人", "待测试收款人确认收款");
        }
        PaymentParser.Result r = PaymentParser.parse(W, Collections.unmodifiableList(Arrays.asList(
                "支付成功", "待测试收款人确认收款", "¥1.00", "完成")), false);
        check("immutable input", valid(r, 100));
        for (int i = 1; i <= 100; i++) {
            String money = "¥" + (i / 100) + "." + (i % 100 < 10 ? "0" : "") + i % 100;
            candidate("generated exact cents/review " + i, (i & 1) == 0, i,
                    "支付成功", "待测试收款人确认收款", money, "完成");
        }
        System.out.println("PaymentParserPendingTransferTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) throw new AssertionError("Pending transfer failures: " + failed);
    }

    private static boolean valid(PaymentParser.Result r, long cents) {
        return r != null && r.cents == cents && NAME.equals(r.merchant) && r.orderId.isEmpty()
                && "微信".equals(r.channel) && PaymentParser.KIND_TRANSFER.equals(r.kind)
                && !r.review && REASON.equals(r.reason);
    }
    private static boolean reviewOnly(PaymentParser.Result r, long cents) {
        return r != null && r.cents == cents && NAME.equals(r.merchant) && r.orderId.isEmpty()
                && "微信".equals(r.channel) && PaymentParser.KIND_TRANSFER.equals(r.kind)
                && r.review && REVIEW_REASON.equals(r.reason);
    }
    private static void candidateAnon(String name, long cents, String... lines) {
        PaymentParser.Result r = PaymentParser.parse(W, Arrays.asList(lines), false);
        check(name, r != null && r.cents == cents && r.merchant.isEmpty() && !r.review
                && "微信".equals(r.channel) && PaymentParser.KIND_TRANSFER.equals(r.kind)
                && REASON.equals(r.reason));
    }
    private static void candidate(String name, boolean notification, long cents, String... lines) {
        PaymentParser.Result r = PaymentParser.parse(W, Arrays.asList(lines), notification);
        check(name, notification ? reviewOnly(r, cents) : valid(r, cents));
    }
    private static void reject(String name, String pkg, String... lines) {
        check(name, PaymentParser.parse(pkg, Arrays.asList(lines), false) == null);
    }
    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.err.println("FAIL: " + name); }
    }
}
