package org.localledger.autobook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Dependency-free JVM regression suite; assertions run even without -ea. */
public final class PaymentParserTest {
    private static int passed, failed;
    private static final String W = PaymentParser.WECHAT, A = PaymentParser.ALIPAY;

    public static void main(String[] args) {
        accept("WeChat yen", W, false, 1230, "小店", false, "支付成功", "￥12.30", "商户: 小店");
        accept("Alipay yuan", A, false, 1230, "咖啡店", false, "付款成功", "12.30元", "收款方: 咖啡店");
        accept("split yen", W, false, 1230, "小店", false, "支付成功", "￥", "12.30", "商家: 小店");
        accept("label split yen", A, false, 1230, "小店", false, "付款成功", "实付金额", "￥", "12.30", "收款方", "小店");
        accept("thousands", A, false, 123456, "超市", false, "支付成功", "￥1,234.56", "商户: 超市");
        accept("CNY", W, false, 1230, "小店", false, "支付成功", "CNY 12.30", "商户: 小店");
        accept("RMB", A, false, 1230, "小店", false, "付款成功", "RMB12.30", "商户: 小店");
        accept("Chinese RMB", A, false, 1230, "小店", false, "支付成功", "人民币12.30", "商户: 小店");
        accept("both CNY markers", W, false, 1230, "小店", false, "支付成功", "￥12.30元", "商户: 小店");
        accept("labelled decimal", W, false, 1230, "小店", false, "支付成功", "付款金额: 12.30", "商户: 小店");
        accept("labelled integer", A, false, 1200, "小店", false, "付款成功", "金额: 12", "商户: 小店");
        accept("one decimal", W, false, 1230, "小店", false, "支付成功", "支付金额12.3", "商户: 小店");
        accept("cent exact", W, false, 29, "小店", false, "支付成功", "￥0.29", "商户: 小店");
        accept("minimum", W, false, 1, "小店", false, "支付成功", "￥0.01", "商户: 小店");
        accept("max limit", A, false, 100000000, "超市", false, "付款成功", "￥1,000,000.00", "商户: 超市");
        accept("normalization", W, false, 1230, "小店", false, "  支付成功  ", "￥１２．３０", "商户： 小店");
        accept("inline strict success", A, false, 1230, "小店", false, "支付成功: ￥12.30", "商户: 小店");
        accept("actual over prices", W, false, 1230, "小店", false, "支付成功", "订单金额: 20.00", "原价: 20.00", "优惠: 7.70", "余额: 88.00", "实付金额: 12.30", "商户: 小店");
        accept("actual over generic", A, false, 1230, "小店", false, "付款成功", "支付金额: 20.00", "实付: 12.30", "商户: 小店");
        accept("actual over header", W, false, 1230, "小店", false, "支付成功", "￥20.00", "实付金额: 12.30", "商户: 小店");
        accept("split excluded prices", W, false, 1230, "小店", false, "支付成功", "￥12.30", "原价", "￥", "20.00", "优惠", "7.70元", "余额", "88.00元", "商户: 小店");
        accept("duplicate fields identical", W, false, 1230, "小店", false, "支付成功", "付款金额: 12.30", "付款金额: 12.30", "商户: 小店", "商家: 小店", "订单号: ORD123456", "订单号: ORD123456");
        accept("merchant over product", A, false, 1230, "超市", false, "付款成功", "实付: 12.30", "商品: 饮料", "收款方: 超市");
        accept("product fallback", A, false, 1230, "咖啡", false, "支付成功", "￥12.30", "商品: 咖啡");
        accept("pay-to merchant", W, false, 1230, "小店", false, "支付成功", "￥12.30", "付款给小店");
        accept("direction merchant", A, false, 1230, "小店", false, "付款成功", "向小店付款12.30元");
        accept("direction separate amount", W, false, 1230, "小店", false, "支付成功", "￥12.30", "向 小店 付款");
        accept("notification always review", W, true, 1230, "小店", true, "支付成功", "￥12.30", "商户: 小店");
        accept("Alipay notification review", A, true, 1230, "小店", true, "付款成功", "￥12.30", "商户: 小店");
        accept("missing merchant", W, false, 1230, "", true, "支付成功", "￥12.30");
        accept("unknown merchant", W, false, 1230, "", true, "支付成功", "￥12.30", "商户: 未知商户");
        accept("amount conflict", A, false, 1230, "小店", true, "付款成功", "实付: 12.30", "实付: 13.30", "商户: 小店");
        accept("unlabelled conflict", W, false, 1230, "小店", true, "支付成功", "￥12.30", "￥15.00", "商户: 小店");
        accept("merchant conflict", W, false, 1230, "", true, "支付成功", "￥12.30", "商户: 甲店", "收款方: 乙店");
        accept("order conflict", W, false, 1230, "小店", true, "支付成功", "￥12.30", "商户: 小店", "订单号: ORDER123", "订单号: ORDER456");
        String[] invalidMoney = {"12.30", "1230", "订单号: 202612010012345678901234", "12.345元",
                "￥12.345", "￥1,23.45", "￥12,34", "￥1234,567.89", "￥0.00", "￥-12.30",
                "-12.30元", "-￥12.30", "￥+12.30", "￥(12.30)", "￥12.", "￥.30", "￥01.20",
                "￥1e2", "￥NaN", "￥Infinity", "￥1 234.56", "￥1.234,56", "￥1,000,000.01",
                "￥999999999999999999999999999999", "￥20261201", "2026-12-01", "12:30",
                "8折", "优惠: 12.30元", "余额: 12.30元", "原价: ￥12.30", "订单金额: ￥12.30"};
        for (String amount : invalidMoney) reject("unqualified " + amount, W, false, "支付成功", amount, "商户: 小店");
        String[] disallowed = {"转账成功", "红包", "退款成功", "已退回", "退货", "收入", "收到付款",
                "收款成功", "收款金额: 12.30", "资金到账", "待支付", "待付款", "等待支付", "未付款",
                "付款失败", "支付失败", "交易失败", "支付中", "付款处理中", "支付未完成", "交易关闭",
                "已取消", "已撤销", "充值", "信用卡还款", "提现", "汇款", "账单详情", "交易记录",
                "付款记录", "历史记录", "聊天", "群聊", "文件传输助手", "按住 说话", "发送消息", "转发"};
        for (String marker : disallowed) reject("blocked " + marker, W, false, "支付成功", "￥12.30", "商户: 小店", marker);
        String[] notSuccess = {"支付", "付款", "请支付", "支付完成", "交易成功", "你的支付成功通知",
                "小明: 支付成功", "支付成功请截图", "支付成功了吗", "未支付成功", "支付成功率100%",
                "支付成功: 12.30", "支付成功: 12.345元", "支付成功: 原价12.30元", "支付成功(示例)"};
        for (String marker : notSuccess) reject("not strict success " + marker, W, false, marker, "付款金额: 12.30", "商户: 小店");
        reject("unknown package", "example.fake", false, "支付成功", "￥12.30", "商户: 小店");
        reject("package prefix spoof", W + ".fake", false, "支付成功", "￥12.30", "商户: 小店");
        reject("null package", null, false, "支付成功", "￥12.30", "商户: 小店");
        reject("quote chat", W, false, "支付成功", "￥12.30", "商户: 小店", "> 好友消息");
        reject("unstructured chat", W, true, "好友: 支付成功，付款金额12.30元，商户小店");
        reject("embedded multiline", W, false, "支付成功\n￥12.30\n商户: 小店");
        reject("zero width", W, false, "支\u200b付成功", "￥12.30", "商户: 小店");
        reject("bidi spoof", W, false, "支付成功", "￥12.30", "商户: 小\u202e店");
        reject("negative actual no fallback", W, false, "支付成功", "￥12.30", "实付: -12.30", "商户: 小店");
        reject("invalid actual no fallback", A, false, "付款成功", "￥12.30", "实付: 12.345", "商户: 小店");
        reject("no money but merchant", W, false, "支付成功", "商户: 小店", "订单号: ORD123456");
        reject("unanchored currency", W, false, "支付成功", "商户: 小店", "￥12.30");
        String[] foreign = {"USD12.30", "$12.30", "HKD12.30", "JPY12.30", "EUR12.30", "12.30美元"};
        for (String f : foreign) reject("foreign " + f, A, false, "支付成功", "￥12.30", "商户: 小店", f);
        String[] badMerchants = {"￥12.30", "12.30元", "金额", "付款金额", "订单号", "未知", "个人收款",
                "手机号13800138000", "小店138 0013 8000", "银行卡6222-0200-0000-1234", "支付凭证1234",
                "http://example.invalid", "***", repeat('商', 81)};
        for (String name : badMerchants) accept("unsafe merchant", W, false, 1230, "", true,
                "支付成功", "￥12.30", "商户: " + name);
        accept("blank merchant not consume money", W, false, 1230, "", true,
                "支付成功", "商户", "实付: 12.30");
        navigation();
        orders();
        bounds();
        generated();
        System.out.println("PaymentParserTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) throw new AssertionError("Parser regression failures: " + failed);
    }

    private static void orders() {
        String[] valid = {"ABC123", "orderABC123456", "123456", "2026120122001456789012345678", repeat('A', 63) + "B"};
        for (String id : valid) {
            PaymentParser.Result result = parse(W, false, "支付成功", "￥12.30", "商户: 小店", "订单号: " + id);
            check("explicit valid order", result != null && id.equals(result.orderId) && !result.review);
        }
        String[] invalid = {"12345", repeat('A', 65), "ORD-123", "ORD_123", "13800138000", "6222020000012345",
                "AB13800138000XY", "000000", "AAAAAA", "手机号13800138000", "支付凭证: ABC123"};
        for (String id : invalid) {
            PaymentParser.Result result = parse(W, false, "支付成功", "￥12.30", "商户: 小店", "订单号: " + id);
            check("unsafe order discarded", result != null && result.orderId.isEmpty());
        }
        PaymentParser.Result result = parse(A, false, "付款成功", "￥12.30", "收款方: 小店", "交易单号", "ORD123456");
        check("split order label", result != null && "ORD123456".equals(result.orderId));
        result = parse(W, false, "支付成功", "￥12.30", "商户: 小店", "ORD123456", "银行卡号: 6222020000012345");
        check("unlabelled order/card not stored", result != null && result.orderId.isEmpty());
        result = parse(W, false, "支付成功", "￥12.30", "商户: 小店", "订单号: ORDER123", "订单号: ORDER456");
        check("conflicting order cleared", result != null && result.review && result.orderId.isEmpty());
    }

    private static void navigation() {
        accept("MainActivity self-check fixture", W, false, 1230, "测试咖啡店", false,
                "支付成功", "收款方", "测试咖啡店", "实付金额", "￥12.30");
        String[] buttons = {"查看账单", "申请退款", "退款服务", "对订单有疑问"};
        for (String button : buttons) accept("exact navigation " + button, W, false,
                1230, "测试咖啡店", false, "支付成功", "收款方", "测试咖啡店", "实付金额", "￥12.30", button);
        accept("all navigation buttons", A, false, 1230, "小店", false,
                "付款成功", "￥12.30", "商户: 小店", "查看账单", "申请退款", "退款服务", "对订单有疑问");
        String[] unsafe = {"账单", "账单详情", "退款详情", "已退款", "退款成功", "部分退款", "申请退款中",
                "申请退款成功", "退款服务: 已退款", "查看账单: 已退款", "查看账单详情", "退款服务处理中",
                "申请退款失败", "支付失败", "待付款"};
        for (String status : unsafe) reject("navigation does not hide " + status, W, false,
                "支付成功", "￥12.30", "商户: 小店", "查看账单", status);
        reject("navigation not success", W, false, "查看账单", "申请退款", "￥12.30", "商户: 小店");
    }

    private static void bounds() {
        check("null list", PaymentParser.parse(W, null, false) == null);
        check("empty list", PaymentParser.parse(W, Collections.<String>emptyList(), false) == null);
        accept("null/blank lines ignored", W, false, 1230, "小店", false,
                null, "", "  ", "支付成功", "￥12.30", "商户: 小店");
        reject("long line rejected", W, false, "支付成功", "￥12.30", "商户: 小店", repeat('x', 513));
        List<String> many = new ArrayList<String>();
        for (int i = 0; i < 257; i++) many.add("");
        check("line count bounded", PaymentParser.parse(W, many, false) == null);
        many.clear();
        for (int i = 0; i < 70; i++) many.add(repeat('x', 500));
        check("total characters bounded", PaymentParser.parse(W, many, false) == null);
        accept("merchant 80 boundary", W, false, 1230, repeat('商', 80), false,
                "支付成功", "￥12.30", "商户: " + repeat('商', 80));
        PaymentParser.Result result = parse(W, true, "支付成功", "￥12.30", "商户: 甲店", "商家: 乙店",
                "付款金额: 15.30", "订单号: ORDER123", "订单号: ORDER456");
        check("output bounded", result != null && result.merchant.length() <= 80
                && result.orderId.length() <= 64 && result.channel.length() <= 3 && result.reason.length() <= 160);
        result = parse(W, false, "支付成功", "￥12.30", "商户: 小店", "支付凭证: TOPSECRET123");
        check("raw credential not retained", result != null && !result.reason.contains("TOPSECRET")
                && !result.merchant.contains("TOPSECRET") && result.orderId.isEmpty());
        List<String> immutable = Collections.unmodifiableList(Arrays.asList("支付成功", "￥12.30", "商户: 小店"));
        result = PaymentParser.parse(W, immutable, false);
        check("input not mutated", result != null && immutable.size() == 3 && "￥12.30".equals(immutable.get(1)));
    }

    private static void generated() {
        Random random = new Random(8092026L);
        for (int i = 0; i < 500; i++) {
            long cents = 1 + random.nextInt(99999999);
            String value = (cents / 100) + "." + (cents % 100 < 10 ? "0" : "") + (cents % 100);
            PaymentParser.Result result = parse((i & 1) == 0 ? W : A, false,
                    "支付成功", "实付金额: ￥" + value, "商户: 精确小店");
            check("generated exact cents " + i, result != null && result.cents == cents && !result.review);
        }
        for (int i = 0; i < 100; i++) {
            String value = (i + 1) + ".30";
            reject("generated bare digits " + i, W, false, "支付成功", value, "商户: 小店");
            reject("generated excessive scale " + i, A, false, "支付成功", "￥" + value + "1", "商户: 小店");
            PaymentParser.Result result = parse(W, true, "支付成功", "￥" + value, "商户: 小店");
            check("generated notification review " + i, result != null && result.review);
        }
    }

    private static PaymentParser.Result parse(String pkg, boolean notification, String... lines) {
        return PaymentParser.parse(pkg, Arrays.asList(lines), notification);
    }

    private static void accept(String name, String pkg, boolean notification, long cents,
                               String merchant, boolean review, String... lines) {
        PaymentParser.Result result = parse(pkg, notification, lines);
        String channel = W.equals(pkg) ? "微信" : "支付宝";
        check(name, result != null && result.cents == cents && merchant.equals(result.merchant)
                && result.review == review && channel.equals(result.channel) && result.orderId != null
                && result.reason != null && result.reason.length() > 0);
    }

    private static void reject(String name, String pkg, boolean notification, String... lines) {
        check(name, parse(pkg, notification, lines) == null);
    }

    private static void check(String name, boolean condition) {
        if (condition) passed++;
        else { failed++; System.err.println("FAIL: " + name); }
    }

    private static String repeat(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }
}
