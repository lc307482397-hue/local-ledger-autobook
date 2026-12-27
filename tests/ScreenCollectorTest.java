package org.localledger.autobook;

import java.util.Arrays;

/** Regression tests for surface heuristics used by the root collector. */
public final class ScreenCollectorTest {
    static void ok(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        int count = 0;
        ok(ScreenCollector.blockedSurface(Arrays.asList("张三", "发送", "按住 说话")), "plain chat blocked");
        count += 2;
        ok(!ScreenCollector.blockedSurface(Arrays.asList("张三", "转账成功", "¥100.00", "发送", "按住 说话")),
                "transfer card inside chat readable");
        count += 2;
        ok(ScreenCollector.blockedSurface(Arrays.asList("账单详情", "交易记录")), "bill detail blocked");
        count += 2;
        ok(!ScreenCollector.blockedSurface(Arrays.asList("支付成功", "¥4.39", "付款给 测试商户")), "success page readable");
        count += 2;
        ok(!ScreenCollector.blockedSurface(Arrays.asList("支付成功", "支付成功", "待 皓澜确认收款",
                "¥0.01", "完成", "完成")), "captured waiting card readable");
        count += 2;

        // A chat screen is no longer rejected outright: WeChat paints its result cards there.
        ok(!ScreenCollector.blockedActivity("com.tencent.mm.ui.chatting.ChattingUI"),
                "chat activity is judged by text, not rejected");
        count++;
        ok(ScreenCollector.chatActivity("com.tencent.mm.ui.chatting.ChattingUI"), "chatting is a chat screen");
        count++;
        ok(ScreenCollector.chatActivity("com.tencent.mm.ui.conversation.ConversationWithCacheUI"),
                "conversation is a chat screen");
        count++;
        ok(ScreenCollector.blockedActivity("com.tencent.mm.ui.LauncherUI"), "launcher blocked");
        count++;
        ok(ScreenCollector.blockedActivity("com.tencent.mm.plugin.bill.ui.BillListUI"), "bill list blocked");
        count++;
        ok(!ScreenCollector.blockedActivity("com.tencent.mm.plugin.remittance.ui.RemittanceResultNewUI"),
                "result activity allowed");
        count++;
        ok(!ScreenCollector.blockedActivity(""), "empty activity allowed");
        count++;

        // Settlement evidence: what makes a chat screen readable.
        ok(ScreenCollector.settlementEvidence(Arrays.asList("支付成功", "待 皓澜确认收款", "¥0.01",
                "完成", "完成")), "waiting card with amount is evidence");
        count++;
        ok(ScreenCollector.settlementEvidence(Arrays.asList("支付成功", "¥4.39", "完成")),
                "completed card with chrome is evidence");
        count++;
        ok(ScreenCollector.settlementEvidence(Arrays.asList("支付成功", "拼多多", "¥0.50", "返回商家")),
                "WeChat completed merchant card with return control is evidence");
        count++;
        ok(!ScreenCollector.settlementEvidence(Arrays.asList("支付成功", "¥4.39")),
                "a quoted success and amount without chrome is not");
        count++;
        ok(!ScreenCollector.settlementEvidence(Arrays.asList("张三", "晚上吃什么", "好")),
                "ordinary chat is not evidence");
        count++;
        ok(!ScreenCollector.settlementEvidence(Arrays.asList("待 皓澜确认收款")),
                "a waiting sentence without an amount is not evidence");
        count++;
        System.out.println("ScreenCollector assertions: " + count);
    }
}
