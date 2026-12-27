package com.localledger.autobook;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.os.Build;
import android.content.res.ColorStateList;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Companion viewer: fixed read-only root commands, no screen scanning or auto-start. */
public final class MainActivity extends Activity {
    private static final int GREEN = Color.rgb(36, 92, 66);
    private static final int INK = Color.rgb(23, 43, 35);
    private static final int MUTED = Color.rgb(104, 119, 110);
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout page, facts, entries;
    private TextView statusText, countText;
    private Button refresh;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        immersiveBars();
        buildUi();
        refreshData();
    }

    private void immersiveBars() {
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.setFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        View decor = w.getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 26) flags |= 0x10; // SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        decor.setSystemUiVisibility(flags);
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), 0, dp(20), dp(28));
        page.setBackgroundColor(Color.rgb(248, 250, 247));
        scroll.addView(page);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 20) {
            page.setOnApplyWindowInsetsListener((v, insets) -> {
                int top = insets.getSystemWindowInsetTop();
                int bottom = insets.getSystemWindowInsetBottom();
                v.setPadding(dp(20), top + dp(18), dp(20), bottom + dp(24));
                return insets;
            });
            page.requestApplyInsets();
        }

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView brand = text("自动记账", 29, INK, true);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = new Button(this);
        refresh.setText("刷新");
        refresh.setTextColor(Color.WHITE);
        refresh.setBackground(round(GREEN, 26));
        refresh.setOnClickListener(v -> refreshData());
        header.addView(refresh, new LinearLayout.LayoutParams(dp(84), dp(46)));
        page.addView(header);
        TextView subtitle = text("本机模块状态与账本 · 仅读取本地数据", 14, MUTED, false);
        LinearLayout.LayoutParams subLp = params(-1, -2);
        subLp.topMargin = dp(5);
        page.addView(subtitle, subLp);

        LinearLayout statusCard = card();
        statusText = text("正在连接模块…", 19, INK, true);
        statusCard.addView(statusText);
        facts = new LinearLayout(this);
        facts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams factsLp = params(-1, -2);
        factsLp.topMargin = dp(12);
        statusCard.addView(facts, factsLp);
        LinearLayout.LayoutParams cardLp = params(-1, -2);
        cardLp.topMargin = dp(24);
        page.addView(statusCard, cardLp);

        LinearLayout ledgerCard = card();
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("最近账目", 19, INK, true);
        row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        countText = text("—", 13, MUTED, false);
        row.addView(countText);
        ledgerCard.addView(row);
        entries = new LinearLayout(this);
        entries.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams entryLp = params(-1, -2);
        entryLp.topMargin = dp(12);
        ledgerCard.addView(entries, entryLp);
        LinearLayout.LayoutParams ledgerLp = params(-1, -2);
        ledgerLp.topMargin = dp(16);
        page.addView(ledgerCard, ledgerLp);

        LinearLayout note = card();
        TextView noteText = text("App 仅查询模块状态和账本，不会启动或停止采集，也不会扫描支付页面。首次读取时系统可能提示授权 Root。", 13, MUTED, false);
        note.addView(noteText);
        LinearLayout.LayoutParams noteLp = params(-1, -2);
        noteLp.topMargin = dp(16);
        page.addView(note, noteLp);
    }

    private void refreshData() {
        refresh.setEnabled(false);
        statusText.setText("正在读取本机模块…");
        worker.execute(() -> {
            try {
                JSONObject status = new JSONObject(runRoot("sh /data/adb/modules/localledger_autobook/control.sh status"));
                String ledgerRaw = runRoot("sh /data/adb/modules/localledger_autobook/control.sh ledger");
                JSONObject ledger = new JSONObject(ledgerRaw);
                runOnUiThread(() -> render(status, ledger));
            } catch (Exception ex) {
                final String message = safeError(ex);
                runOnUiThread(() -> {
                    statusText.setText("无法读取模块状态");
                    facts.removeAllViews();
                    facts.addView(text(message, 14, MUTED, false));
                    entries.removeAllViews();
                    entries.addView(text("请确认模块已安装，并在 Root 管理器中允许本 App。", 14, MUTED, false));
                    countText.setText("—");
                    refresh.setEnabled(true);
                });
            }
        });
    }

    private String runRoot(String fixedCommand) throws Exception {
        // Callers pass only the two compile-time allow-listed control.sh commands above.
        Process process = new ProcessBuilder("su", "-c", fixedCommand).redirectErrorStream(true).start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (InputStream in = process.getInputStream()) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (output.size() + n > 512 * 1024) throw new IllegalStateException("返回数据超出上限");
                output.write(buffer, 0, n);
            }
        }
        if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Root 命令超时");
        }
        String result = new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
        if (process.exitValue() != 0) throw new IllegalStateException("Root 命令失败");
        return result;
    }

    private void render(JSONObject status, JSONObject ledger) {
        boolean enabled = status.optBoolean("enabled", false);
        boolean running = status.optBoolean("running", false);
        statusText.setText(running ? "● 正在运行" : enabled ? "● 已启用 · 未运行" : "● 未启用");
        statusText.setTextColor(running ? Color.rgb(35, 119, 76) : enabled ? Color.rgb(165, 104, 15) : MUTED);
        facts.removeAllViews();
        addFact("自动启动", enabled ? "已启用" : "未启用");
        addFact("采集状态", running ? "运行中" : "未运行");
        JSONObject snapshot = status.optJSONObject("state");
        if (snapshot != null) {
            addFact("后端版本", snapshot.optString("version", "未知"));
            addFact("扫描阶段", snapshot.optString("scanStage", snapshot.optString("phase", "未知")));
            addFact("最近更新", formatTime(snapshot.optLong("updated", 0)));
            addFact("当前状态", snapshot.optString("state", "未知"));
            addFact("错误类别", snapshot.optString("error", "未知"));
        } else addFact("诊断", "暂无状态快照");

        JSONArray rows = ledger.optJSONArray("entries");
        entries.removeAllViews();
        if (rows == null) rows = new JSONArray();
        countText.setText("最近 " + rows.length() + " 笔");
        if (rows.length() == 0) entries.addView(text("暂无账目", 14, MUTED, false));
        for (int i = 0; i < rows.length(); i++) {
            JSONObject item = rows.optJSONObject(i);
            if (item == null) continue;
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.VERTICAL);
            line.setPadding(0, dp(12), 0, dp(12));
            if (i > 0) line.setBackgroundColor(Color.TRANSPARENT);
            TextView merchant = text(item.optString("merchant", "未命名"), 16, INK, true);
            line.addView(merchant);
            String kind = item.optString("kind", "");
            String channel = item.optString("channel", "");
            String stateLabel = item.optString("status", "");
            String stamp = formatTime(item.optLong("stamp", item.optLong("created", 0)));
            TextView detail = text(channel + " · " + kind + " · " + stateLabel + " · " + stamp, 12, MUTED, false);
            line.addView(detail);
            long cents = item.optLong("cents", 0);
            TextView amount = text(String.format(java.util.Locale.ROOT, "¥%d.%02d", cents / 100, Math.abs(cents % 100)), 16, GREEN_COLOR, true);
            line.addView(amount);
            entries.addView(line);
            if (i + 1 < rows.length()) {
                View divider = new View(this);
                divider.setBackgroundColor(Color.rgb(228, 233, 228));
                entries.addView(divider, params(-1, dp(1)));
            }
        }
        refresh.setEnabled(true);
    }

    private static final int GREEN_COLOR = Color.rgb(36, 92, 66);
    private void addFact(String name, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView left = text(name, 14, MUTED, false);
        TextView right = text(value, 14, INK, true);
        right.setGravity(Gravity.RIGHT);
        row.addView(left, new LinearLayout.LayoutParams(0, dp(34), 1));
        row.addView(right);
        facts.addView(row);
    }
    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(18), dp(18), dp(18));
        box.setBackground(round(Color.WHITE, 22));
        return box;
    }
    private TextView text(String value, int sp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }
    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }
    private LinearLayout.LayoutParams params(int width, int height) { return new LinearLayout.LayoutParams(width, height); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String formatTime(long millis) {
        if (millis <= 0) return "—";
        return android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", millis).toString();
    }
    private String safeError(Exception e) {
        String message = e.getMessage();
        if (message == null || message.isEmpty()) return "Root 管理器拒绝访问或模块命令不可用。";
        return message.replaceAll("[\\r\\n\\t]", " ");
    }
    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
