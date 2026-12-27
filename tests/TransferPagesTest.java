import org.localledger.autobook.PaymentParser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Transfer receipts. Alipay appends a promotion block and marketing chips to the same screen;
 * WeChat states that the counterparty has not accepted yet. Both used to be dropped.
 */
public final class TransferPagesTest {
    private static final String ALIPAY = "com.eg.android.AlipayGphone";
    private static final String WECHAT = "com.tencent.mm";
    private static int checks;

    public static void main(String[] args) {
        // The real Alipay transfer receipt: transfer headline, amount, payee, method, chips, ads.
        List<PaymentParser.Result> alipay = parse(ALIPAY,
                "转账成功", "¥0.01", "收款方  袁木澍(邵敏)", "付款方式  网商银行储蓄卡(6645)",
                "充值金+15  账单贴纸+1  一键领", "支付有礼",
                "缴费立减 无门槛 0.18元 免费领0.18元缴费红包 缴水电燃费直接抵扣 立即领",
                "广告", "酒店好价来袭 快来5折囤房", "飞猪旅行 快来5折囤房！", "去看看", "完成");
        ok(alipay.size() == 1, "Alipay transfer yields one entry, got " + alipay.size());
        check("Alipay transfer amount", alipay.get(0).cents == 1);
        check("Alipay transfer payee", "袁木澍(邵敏)".equals(alipay.get(0).merchant));
        check("Alipay transfer kind", PaymentParser.KIND_TRANSFER.equals(alipay.get(0).kind));
        check("Alipay transfer books automatically", !alipay.get(0).review);

        // WeChat states the money left but the counterparty has not accepted. The money is
        // already out of this account, so it books as an expense immediately.
        List<PaymentParser.Result> wechat = parse(WECHAT,
                "支付成功", "待 皓澜确认收款", "¥ 0.01", "完成");
        ok(wechat.size() == 1, "WeChat pending transfer yields one entry, got " + wechat.size());
        check("WeChat pending amount", wechat.get(0).cents == 1);
        check("WeChat pending payee", "皓澜".equals(wechat.get(0).merchant));
        check("WeChat pending kind", PaymentParser.KIND_TRANSFER.equals(wechat.get(0).kind));
        check("WeChat pending books automatically", !wechat.get(0).review);

        // "付款方式" starts with "付款方" but is not a payer label.
        List<PaymentParser.Result> methodOnly = parse(ALIPAY,
                "转账成功", "¥8.80", "收款方  张三", "付款方式  余额宝");
        check("payment method is not a payer label", methodOnly.size() == 1
                && methodOnly.get(0).cents == 880 && !methodOnly.get(0).review);

        // Safety: a real payer label means the current account received the money.
        ok(parse(ALIPAY, "转账成功", "¥8.80", "收款方  张三", "付款方  李四").isEmpty(),
                "a payer label still rejects the page");

        // Safety: a bill list must not book even when it carries a success-looking headline.
        ok(parse(ALIPAY, "支付成功", "¥8.80", "商户: 小店", "账单").isEmpty(),
                "an Alipay bill headline is still rejected");

        // Safety: a refund anywhere before the advertisement block invalidates the page.
        ok(parse(ALIPAY, "转账成功", "¥8.80", "收款方  张三", "退款").isEmpty(),
                "a refund marker still rejects the page");

        // The phone's service-message list labels the same trailing ad block "支付奖励"
        // instead of "支付有礼". A transfer card must still book just its own amount.
        List<PaymentParser.Result> reward = parse(ALIPAY,
                "转账成功", "¥0.01", "查看详情",
                "付款方式  网商银行储蓄卡(6645)", "对方账户  昌(*昌) 120****@qq.com",
                "转账凭证", "支付奖励", "199积分+42.9元可兑PINGU马克杯", "去看看");
        ok(reward.size() == 1, "transfer with 支付奖励 yields one entry, got " + reward.size());
        check("reward tail amount ignored", reward.get(0).cents == 1);
        check("reward tail kind", PaymentParser.KIND_TRANSFER.equals(reward.get(0).kind));

        // Exactly what the phone captured: the waiting card repeats its headline ("支付成功",
        // "完成") across parent and child nodes. Two identical rows are still one card.
        List<PaymentParser.Result> repeated = parse(WECHAT,
                "支付成功", "支付成功", "待 皓澜确认收款", "¥0.01", "完成", "完成");
        ok(repeated.size() == 1, "repeated card chrome still yields one entry, got " + repeated.size());
        check("repeated chrome amount", repeated.get(0).cents == 1);
        check("repeated chrome payee", "皓澜".equals(repeated.get(0).merchant));
        check("repeated chrome books automatically", !repeated.get(0).review);

        // Safety: a second success row BELOW the waiting heading means the card already settled
        // and this parser is reading two different moments.
        ok(parse(WECHAT, "待 皓澜确认收款", "¥0.01", "支付成功").isEmpty(),
                "a success line below the waiting heading still rejects");

        // rc47: the standalone WeChat payment-success screen appends a "摇一摇，有优惠"
        // marketing row between the amount and 返回商家. It must not break the receipt core.
        List<PaymentParser.Result> decorated = parse(WECHAT,
                "支付成功", "国家电网", "¥10.00", "摇一摇，有优惠", "返回商家");
        ok(decorated.size() == 1, "decorated success page yields one entry, got " + decorated.size());
        check("decorated page amount", decorated.get(0).cents == 1000);
        check("decorated page merchant", "国家电网".equals(decorated.get(0).merchant));
        check("decorated page books automatically", !decorated.get(0).review);
        // Safety: a real status/refund row inside the decoration area is never swallowed.
        ok(parse(WECHAT, "支付成功", "国家电网", "¥10.00", "摇一摇 有优惠 退款", "返回商家").isEmpty(),
                "refund hidden in a decoration-like row still rejects");
        ok(parse(WECHAT, "支付成功", "国家电网", "¥10.00", "退款", "返回商家").isEmpty(),
                "refund footer still rejects");

        System.out.println("TransferPagesTest: " + checks + " of " + checks + " passed");
        if (checks != 28) throw new AssertionError("expected 28 checks, ran " + checks);
    }

    private static List<PaymentParser.Result> parse(String pkg, String... lines) {
        return PaymentParser.parseAll(pkg, new ArrayList<String>(Arrays.asList(lines)), false);
    }

    private static void ok(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        checks++;
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        checks++;
    }
}
