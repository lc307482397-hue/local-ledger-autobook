package org.localledger.autobook;

import java.util.Arrays;

/** Focused fixtures for newly introduced transfers and Alipay discounted platform rows. */
public final class PaymentParserNewFormatsTest {
    private static int passed, failed;
    private static final String W = PaymentParser.WECHAT, A = PaymentParser.ALIPAY;
    public static void main(String[] args) {
        expect("WeChat merchant receipt from screenshot", W, false, 50, "拼多多",
                PaymentParser.KIND_PAYMENT, false,
                "支付成功", "拼多多", "¥0.50", "返回商家");
        expect("WeChat duplicated success title", W, false, 50, "拼多多",
                PaymentParser.KIND_PAYMENT, false,
                "支付成功", "支付成功", "拼多多", "¥0.50", "返回商家");
        reject("unknown tail never establishes WeChat merchant", W,
                "支付成功", "拼多多", "¥0.50", "额外文本", "返回商家");
        payment("Alipay screenshot split nodes", 794, "拼多多平台商户", false,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26", "付款方式", "网商银行储蓄卡(0000)", "完成");
        payment("Alipay screenshot joined rows", 794, "拼多多平台商户", false,
                "支付成功", "¥7.94", "拼多多平台商户 ¥8.20", "网商银行支付享优惠 -¥0.26");
        payment("platform without discount", 820, "拼多多平台商户", false,
                "支付成功", "¥8.20", "拼多多平台商户", "¥8.20");
        payment("discount with explicit actual", 794, "拼多多平台商户", false,
                "支付成功", "¥8.20", "实付金额: ¥7.94", "拼多多平台商户", "网商银行支付享优惠", "-¥0.26");
        payment("discount mismatch review", 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.20");
        payment("unexplained platform price review", 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20");
        payment("orphan price not hidden by discount", 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26", "¥99.00");
        payment("normal actual supersedes generic", 794, "小店", false,
                "付款成功", "支付金额: 8.20", "优惠: 0.26", "实付: 7.94", "商户: 小店");
        payment("two actual values review", 794, "小店", true,
                "付款成功", "实付: 7.94", "实付: 8.20", "商户: 小店");
        platformSafety();
        for (String pkg : new String[]{W, A}) {
            transfer("explicit recipient", pkg, false, 1230, "张三", false,
                    "转账成功", "¥12.30", "收款人: 张三");
            transfer("split recipient and amount", pkg, false, 1230, "张三", false,
                    "转账完成!", "实际转账金额", "¥", "12.30", "收款人", "张三");
            transfer("direction recipient", pkg, false, 1230, "张三", false,
                    "转账成功", "向张三转账12.30元");
            transfer("pay to recipient field", pkg, false, 1230, "张三", false,
                    "转账成功: ¥12.30", "转账给: 张三");
            transfer("notification always review", pkg, true, 1230, "张三", true,
                    "转账成功", "转账金额: 12.30", "收款人: 张三");
            transfer("missing recipient review", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30");
            transfer("product is not recipient", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "商品: 咖啡");
            transfer("merchant is not recipient", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "商户: 小店");
            transfer("platform suffix is not recipient", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "拼多多平台商户");
            transfer("merchant and product do not conflict with recipient", pkg, false, 1230, "张三", false,
                    "转账成功", "¥12.30", "商品: 咖啡", "商户: 小店", "收款人: 张三");
            transfer("pay direction is not transfer direction", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "向张三付款");
            transfer("recipient transfer-to alias", pkg, false, 1230, "张三", false,
                    "转账成功", "转账金额: 12.30", "转给: 张三");
            transfer("recipient split currency not a person", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "收款人", "¥");
            transfer("missing recipient notification review", pkg, true, 1230, "", true,
                    "转账成功", "¥12.30");
            transfer("recipient conflict", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "收款人: 张三", "收款方: 李四");
            transfer("amount conflict", pkg, false, 1230, "张三", true,
                    "转账成功", "转账金额: 12.30", "转账金额: 13.30", "收款人: 张三");
            reject("mixed strict success", pkg, "转账成功", "支付成功", "¥12.30", "收款人: 张三");
            reject("mixed inline success", pkg, "转账成功: ¥12.30", "付款成功: ¥12.30", "收款人: 张三");
            reject("malformed second payment success", pkg, "转账成功", "¥12.30", "收款人: 张三", "付款成功: ¥12.345");
            reject("malformed second transfer success", pkg, "付款成功", "¥12.30", "商户: 小店", "转账成功: ¥12.345");
            reject("payment with transfer field", pkg, "付款成功", "转账金额: 12.30", "收款人: 张三");
            reject("no transfer success", pkg, "转账", "¥12.30", "收款人: 张三");
            reject("invalid actual no fallback", pkg, "转账成功", "¥12.30", "实际转账金额: -12.30", "收款人: 张三");
            String[] states = {"转账失败", "待收款", "对方已收款", "已收款", "转账处理中", "转账中", "转账未完成",
                "等待收款", "等待对方收款", "转账取消", "转账已取消", "转账撤回", "转账已撤销", "转账被退还", "转账待确认",
                "转账结果未知", "转账进行中", "转账审核中", "转账待处理", "转账未成功", "等待支付", "转账已关闭",
                "转入", "转入金额: 12.30", "转入成功", "他人向你转账", "张三向我转账", "付款人: 李四", "转账人: 李四", "付款方: 李四",
                "聊天", "发送消息", "> 转账成功", "引用消息", "退款成功", "收入", "到账", "收到转账"};
            for (String state : states) reject("unsafe state " + state, pkg,
                    "转账成功", "¥12.30", "收款人: 张三", state);
            transfer("success text not recipient", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "收款人", "转账成功");
            transfer("self recipient ambiguous", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "收款人: 我");
            transfer("recipient cannot be card", pkg, false, 1230, "", true,
                    "转账成功", "¥12.30", "收款人: 银行卡6222020000012345");
            reject("embedded chat lines", pkg, "转账成功\n¥12.30\n收款人: 张三");
            reject("foreign transfer", pkg, "转账成功", "USD12.30", "收款人: 张三");
        }
        System.out.println("PaymentParserNewFormatsTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) throw new AssertionError("New format failures: " + failed);
    }
    private static void platformSafety() {
        payment("split symbols and discount sign", 794, "拼多多平台商户", false,
                "支付成功", "￥", "7.94", "拼多多平台商户", "￥", "8.20", "网商银行支付享优惠", "-", "￥", "0.26");
        payment("fullwidth joined rows", 794, "拼多多平台商户", false,
                "支付成功", "￥７．９４", "拼多多平台商户： ￥８．２０", "网商银行支付享优惠： －￥０．２６");
        expect("discounted notification still review", A, true, 794, "拼多多平台商户", PaymentParser.KIND_PAYMENT, true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26");
        expect("platform fallback Alipay only", W, false, 794, "", PaymentParser.KIND_PAYMENT, true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26");
        payment("arbitrary suffix is not merchant", 794, "", true, "支付成功", "¥7.94", "随便平台商户");
        payment("actual excludes ordinary split discounts", 794, "小店", false,
                "支付成功", "实付金额", "¥7.94", "原价", "¥8.20", "优惠", "¥0.26", "收款方", "小店");
        String[] discounts = {"¥0.26", "+¥0.26", "-¥0.20", "-¥0.261", "-0.26", "-¥0.00", "-¥999999999999.00", "-¥0.27"};
        for (String d : discounts) payment("malformed or mismatch discount " + d, 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", d);
        payment("unknown discount never exempted", 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "随便优惠", "-¥0.26");
        payment("detached discount never exempted", 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "其他字段", "网商银行支付享优惠", "-¥0.26");
        payment("duplicate platform blocks review", 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26", "拼多多平台商户");
        payment("platform merchant conflicts with explicit", 794, "", true,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26", "收款方: 另一店");
        payment("bad joined platform price review", 794, "拼多多平台商户", true,
                "支付成功", "¥7.94", "拼多多平台商户 ¥8.201");
        payment("unknown platform suffix not matched", 794, "", true,
                "支付成功", "¥7.94", "拼多多平台商户冒牌");
        reject("platform row cannot establish payment", A,
                "支付成功", "完成", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26");
        reject("no strict success with discount", A,
                "支付结果", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠", "-¥0.26");
        reject("discount not navigation whitelist", A,
                "支付成功", "¥7.94", "拼多多平台商户", "¥8.20", "网商银行支付享优惠 退款成功", "-¥0.26");
        PaymentParser.Result r = PaymentParser.parse(A, Arrays.asList("支付成功", "¥7.94", "拼多多平台商户", "¥8.20",
                "网商银行支付享优惠", "-¥0.26", "付款方式", "网商银行储蓄卡(0000)"), false);
        check("card description is never persisted", r != null && !r.merchant.contains("卡")
                && !r.orderId.contains("0000") && !r.reason.contains("0000"), r);
    }
    private static void payment(String name, long cents, String merchant, boolean review, String... lines) {
        expect(name, A, false, cents, merchant, PaymentParser.KIND_PAYMENT, review, lines);
    }
    private static void transfer(String name, String pkg, boolean notification, long cents,
            String recipient, boolean review, String... lines) {
        expect(name, pkg, notification, cents, recipient, PaymentParser.KIND_TRANSFER, review, lines);
    }
    private static void expect(String name, String pkg, boolean notification, long cents,
            String merchant, String kind, boolean review, String... lines) {
        PaymentParser.Result r = PaymentParser.parse(pkg, Arrays.asList(lines), notification);
        check(name, r != null && r.cents == cents && merchant.equals(r.merchant)
                && kind.equals(r.kind) && r.review == review && r.reason != null && !r.reason.isEmpty(), r);
    }
    private static void reject(String name, String pkg, String... lines) {
        PaymentParser.Result r = PaymentParser.parse(pkg, Arrays.asList(lines), false);
        check(name, r == null, r);
    }
    private static void check(String name, boolean ok, PaymentParser.Result r) {
        if (ok) passed++; else {
            failed++;
            System.err.println("FAIL " + name + ": " + (r == null ? "null" : r.cents + " / "
                    + r.merchant + " / " + r.kind + " / review=" + r.review + " / " + r.reason));
        }
    }
}
