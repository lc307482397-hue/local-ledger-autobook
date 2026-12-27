package org.localledger.module;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Typeface;

/**
 * rc60: the classic status-bar capsule, restored from rc50 and drawn once onto the shared
 * compositor layer. It is static — unlike the rc51–rc59 receipt there is no frame loop — so it
 * cannot stutter. The layer stays full-screen (so the warm standby renderer can create it ahead
 * of time); the pill itself is centred just below the status bar and sized to its own text.
 *
 * Every glyph is whitelisted upstream: only a channel code (A/W/N) and a cents-derived amount
 * reach here, so no arbitrary merchant text can enter the compositor buffer.
 */
final class CapsulePainter {
    private CapsulePainter() { }

    /** Draw one capsule near the top-centre of a full-screen, transparent buffer. */
    static void draw(Canvas canvas, int screenWidth, int screenHeight, int statusBarHeight,
                     float density, String text, String icon) {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        Paint font = textPaint(density);
        boolean hasIcon = "A".equals(icon) || "W".equals(icon);
        float iconSize = hasIcon ? 18f * density : 0f;
        float gap = hasIcon ? 6f * density : 0f;
        float padLeft = 10f * density, padRight = 10f * density;
        int margin = Math.round(16f * density);
        int maxWidth = Math.min(Math.round(328f * density), screenWidth - 2 * margin);

        String label = fit(font, text == null ? "" : text,
                maxWidth - padLeft - iconSize - gap - padRight);
        float textWidth = font.measureText(label);
        float used = padLeft + iconSize + gap + textWidth + padRight;
        // Readability floor: a short "已记账" keeps the familiar pill width instead of shrinking.
        int minimum = Math.round(Math.min(Math.round(328f * density),
                screenWidth - 2 * margin) / 3f);
        int capW = Math.max(minimum, Math.min(Math.round(used), maxWidth));
        int capH = Math.round(26f * density);

        int left = (screenWidth - capW) / 2;
        int top = Math.max(statusBarHeight, Math.round(40f * density)) + Math.round(8f * density);
        if (top + capH > screenHeight) return;

        Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
        background.setColor(0xF0222428);
        canvas.drawRoundRect(new RectF(left, top, left + capW, top + capH),
                capH / 2f, capH / 2f, background);

        // Centre the whole content block inside a pill that may be wider than its text.
        float shift = Math.max(0f, (capW - used) / 2f);
        float iconLeft = left + padLeft + shift;
        if (hasIcon) {
            drawIcon(canvas, icon, iconLeft, top + (capH - iconSize) / 2f, iconSize, density);
        }
        centerIn(canvas, label, iconLeft + iconSize + gap, top, capH, font);
    }

    private static Paint textPaint(float density) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // HeadlessFonts.initialize() proved the defaults exist; fall back if a ROM renames the family.
        Typeface face = Typeface.create("sans-serif", Typeface.BOLD);
        if (face == null) face = Typeface.DEFAULT_BOLD;
        if (face != null) paint.setTypeface(face);
        paint.setTextSize(12f * density);
        paint.setColor(Color.WHITE);
        return paint;
    }

    /**
     * Alipay's blue tile with "支" and WeChat's green tile with two bubbles, drawn (never loaded)
     * at 18dp so no payment app resource is read.
     */
    private static void drawIcon(Canvas canvas, String icon, float left, float top, float size,
                                 float density) {
        if (icon == null || "N".equals(icon)) return;
        if (!"A".equals(icon) && !"W".equals(icon)) return;
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor("A".equals(icon) ? 0xFF1677FF : 0xFF07C160);
        float radius = size * 0.30f;
        canvas.drawRoundRect(new RectF(left, top, left + size, top + size), radius, radius, fill);
        Paint mark = textPaint(density);
        if ("A".equals(icon)) {
            mark.setTextSize(size * 0.72f);
            mark.setColor(Color.WHITE);
            String glyph = "支";
            float glyphWidth = mark.measureText(glyph);
            centerIn(canvas, glyph, left + (size - glyphWidth) / 2f, top, size, mark);
            return;
        }
        mark.setColor(Color.WHITE);
        float bigX = left + size * 0.40f, bigY = top + size * 0.43f, bigR = size * 0.25f;
        float smallX = left + size * 0.66f, smallY = top + size * 0.62f, smallR = size * 0.19f;
        canvas.drawCircle(bigX, bigY, bigR, mark);
        // A ring of badge colour cuts the large bubble so the two read as separate at 18dp.
        mark.setColor(0xFF07C160);
        canvas.drawCircle(smallX, smallY, smallR + 1.1f * density, mark);
        mark.setColor(Color.WHITE);
        canvas.drawCircle(smallX, smallY, smallR, mark);
    }

    private static void centerIn(Canvas canvas, String text, float x, float top, float height,
                                 Paint paint) {
        Paint.FontMetrics m = paint.getFontMetrics();
        canvas.drawText(text, x, top + height / 2f - (m.ascent + m.descent) / 2f, paint);
    }

    private static String fit(Paint paint, String text, float available) {
        if (text == null || available <= 0f) return "";
        if (paint.measureText(text) <= available) return text;
        String suffix = "…";
        if (paint.measureText(suffix) > available) return "";
        int count = paint.breakText(text, true, available - paint.measureText(suffix), null);
        if (count > 0 && Character.isHighSurrogate(text.charAt(count - 1))) count--;
        return text.substring(0, count) + suffix;
    }
}
