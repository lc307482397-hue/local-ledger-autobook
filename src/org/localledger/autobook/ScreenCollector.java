package org.localledger.autobook;

import java.util.ArrayList;
import java.util.List;

/** Bounded foreground-node adapter. No Android, logging, persistence or payment actions. */
public final class ScreenCollector {
    public interface Node {
        boolean password(); boolean visible(); boolean editable();
        String text(); String description(); String packageName();
        int childCount(); Node child(int index); void close();
    }
    public static final class Snapshot {
        public final List<String> lines = new ArrayList<String>();
        public int visited, visible, descriptions, chars;
        public boolean editable, password, truncated, foreign;
    }
    private static final java.util.regex.Pattern PRICE =
            java.util.regex.Pattern.compile("^[¥￥]\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?$");

    private ScreenCollector() { }
    public static Snapshot collect(Node root, String expectedPackage) {
        Snapshot out = new Snapshot();
        visit(root, expectedPackage, out, 0);
        return out;
    }
    private static void visit(Node node, String pkg, Snapshot out, int depth) {
        if (node == null || out.password) return;
        if (depth > 40 || out.visited >= 600) { out.truncated = true; return; }
        out.visited++;
        if (node.password()) {
            if (node.visible()) {
                out.password = true;
                out.lines.clear(); out.chars = 0; out.descriptions = 0;
            }
            return; // Never read password text/descendants; visible passwords stop the scan.
        }
        String owner = node.packageName();
        if (owner != null && !owner.isEmpty() && !pkg.equals(owner)) { out.foreign = true; return; }
        if (node.visible()) {
            out.visible++;
            if (node.editable()) { out.editable = true; return; } // Do not read input content.
            String value = node.text();
            if (value == null || value.trim().isEmpty()) {
                value = node.description();
                if (value != null && !value.trim().isEmpty()) out.descriptions++;
            }
            append(value, out);
        }
        int count = node.childCount();
        if (count > 120) out.truncated = true;
        for (int i = 0; i < Math.min(count, 120); i++) {
            if (out.password) break;
            if (out.visited >= 600) { out.truncated = true; break; }
            Node child = node.child(i);
            if (child == null) continue;
            try { visit(child, pkg, out, depth + 1); } finally { child.close(); }
        }
    }
    private static void append(String value, Snapshot out) {
        if (value == null || value.trim().isEmpty()) return;
        if (value.length() > 4096) { out.truncated = true; return; }
        for (String raw : value.split("[\\r\\n]+")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.length() > 512 || out.lines.size() >= 256 || out.chars + line.length() > 32768) {
                out.truncated = true; return;
            }
            out.lines.add(line); out.chars += line.length();
        }
    }
    /**
     * Bill and conversation-list screens are rejected outright: their rows only quote an amount
     * belonging to some other transaction, and no local rule can tell which row is the receipt.
     */
    public static boolean blockedActivity(String activity) {
        String value = activity == null ? "" : activity.toLowerCase(java.util.Locale.ROOT);
        return value.endsWith("launcherui") || value.contains("billlist")
                || value.contains("billdetail") || value.contains("history");
    }
    /**
     * A chat screen is where WeChat paints its transfer and payment result cards, so it cannot
     * be rejected outright. Whether the card is really on screen is decided from the text.
     */
    public static boolean chatActivity(String activity) {
        String value = activity == null ? "" : activity.toLowerCase(java.util.Locale.ROOT);
        return value.contains("chatting") || value.contains("conversation");
    }
    /**
     * Decisive receipt structure. A waiting-transfer card describes itself ("待 X 确认收款" plus
     * one currency-signed amount). A completed one also needs the result chrome around it —
     * "完成" or a merchant/payee row — because a chat can always quote "支付成功" and an amount
     * in two separate bubbles, and that must never be booked as this account paying.
     */
    public static boolean settlementEvidence(List<String> lines) {
        boolean waiting = false, priced = false, success = false, chrome = false;
        for (String s : lines) {
            if (s == null) continue;
            String compact = s.replace(" ", "").replace("\u3000", "");
            if (compact.contains("确认收款")) waiting = true;
            if (PRICE.matcher(s).matches()) priced = true;
            if (SUCCESS_LINE.matcher(s).matches()) success = true;
            if (s.equals("完成") || s.equals("返回商家") || s.equals("查看账单") || s.equals("账单详情")
                    || compact.contains("商户") || compact.contains("收款方")) chrome = true;
        }
        return (waiting && priced) || (success && priced && chrome);
    }
    private static final java.util.regex.Pattern SUCCESS_LINE = java.util.regex.Pattern.compile(
            "^(?:支付成功|付款成功|转账成功|转账完成|交易成功)[!！]?$");
    public static boolean blockedSurface(List<String> lines) {
        // An explicit settlement marker wins over the chat-page heuristics: WeChat draws the
        // transfer/payment result card on top of the chat Activity, so "发送"/"按住 说话"
        // are still present while a real "转账成功"/"支付成功" card is readable.
        for (String s : lines) {
            if (s.contains("支付成功") || s.contains("付款成功")
                    || s.contains("转账成功") || s.contains("已收款") || s.contains("收款成功")) return false;
        }
        // A waiting transfer is drawn over the chat window, so the message box is still in the
        // tree. "待 X 确认收款" plus a currency-signed amount is the result card itself; without
        // that amount the marker alone could be an ordinary chat sentence, so both are required.
        boolean waiting = false, priced = false;
        for (String s : lines) {
            if (s.contains("确认收款")) waiting = true;
            if (PRICE.matcher(s).matches()) priced = true;
        }
        if (waiting && priced) return false;
        for (String s : lines) if (s.equals("发送") || s.equals("按住 说话") || s.equals("聊天信息")
                || s.equals("账单") || s.equals("账单详情") || s.equals("交易详情")
                || s.equals("交易记录") || s.equals("筛选")) return true;
        return false;
    }
}
