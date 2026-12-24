package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.View;

/**
 * Одна строка текста в стиле Bloom-рендера Spicy Lyrics (Mixed.css + LyricsAnimator.ts):
 *  - текст всегда белый, никакой зелёной заливки;
 *  - активная строка: тусклая подложка (alpha 0.4, как --gradient-alpha-end) и белая заливка,
 *    которая идёт слева направо с мягким краем шириной 0.882em (--SLR_FadeWidth): слева от края
 *    белый 1.0, справа 0.4, между ними плавный переход;
 *  - блюм: белое свечение вокруг края пения (как text-shadow у поющейся буквы: blur 4..16px,
 *    opacity до 100 %, GlowRange 0 → 1 к 15 % → 1 до 60 % → 0 к концу строки);
 *  - активная строка чуть крупнее (scale 1.05 в оригинале).
 */
final class KaraokeLine extends View {

    private static final float FADE_EM = 0.882f;      // --SLR_FadeWidth
    private static final float ACTIVE_SCALE = 1.045f; // .line.Active { scale: 1.05 }

    private final TextPaint basePaint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private final TextPaint fillPaint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private StaticLayout baseLayout, fillLayout;
    private String text = " ";
    private float progress = 0f;
    private int padV;
    private int builtWidth = -1;
    private float textPx;
    private final float density;
    private boolean active = false;
    private float glow = 0f;

    KaraokeLine(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
    }

    /** Задаёт текст/шрифт/отступы. Цвета — через {@link #setColors}, заливку — через {@link #setFill}. */
    void setLine(String text, float sizeSp, Typeface tf, int padVDp) {
        this.text = (text == null || text.isEmpty()) ? " " : text;
        textPx = sizeSp * getResources().getDisplayMetrics().scaledDensity;
        basePaint.setTypeface(tf);
        basePaint.setTextSize(textPx);
        fillPaint.setTypeface(tf);
        fillPaint.setTextSize(textPx);
        padV = Math.round(padVDp * density);
        builtWidth = -1;
        requestLayout();
        invalidate();
    }

    void setColors(int baseColor, int fillColor) {
        if (basePaint.getColor() == baseColor && fillPaint.getColor() == fillColor) return;
        basePaint.setColor(baseColor);
        fillPaint.setColor(fillColor);
        invalidate();
    }

    /** Включает/выключает режим активной строки (мягкая градиентная заливка + блюм). */
    void setActive(boolean on) {
        if (active == on) return;
        active = on;
        if (on) {
            basePaint.setColor(0x66FFFFFF);   // 0.4 — непропетая часть активной строки
            fillPaint.setColor(0xFFFFFFFF);
            glow = glowAt(progress);
        }
        invalidate();
    }

    /** Доля пропетой строки 0..1 (заливка идёт слева направо). */
    void setFill(float p) {
        p = Math.max(0f, Math.min(1f, p));
        if (Math.abs(p - progress) < 0.002f) return;
        progress = p;
        if (active) glow = glowAt(p);
        invalidate();
    }

    /**
     * Сила блюма по ходу строки (по мотивам GlowRange из LyricsAnimator.ts): быстро разгорается
     * в начале, держится почти до конца строки (на скриншотах Spicy горит вся активная строка)
     * и притухает в самом конце, перед переходом в Sung.
     */
    private static float glowAt(float p) {
        if (p <= 0f) return 0f;
        if (p < 0.12f) return smooth(p / 0.12f);
        if (p <= 0.88f) return 1f;
        return 1f - 0.65f * smooth((p - 0.88f) / 0.12f);
    }

    private static float smooth(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3f - 2f * t);
    }

    private void build(int w) {
        if (w <= 0 || builtWidth == w) return;
        baseLayout = StaticLayout.Builder.obtain(text, 0, text.length(), basePaint, w)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1f)
                .setIncludePad(true)
                .build();
        fillLayout = StaticLayout.Builder.obtain(text, 0, text.length(), fillPaint, w)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1f)
                .setIncludePad(true)
                .build();
        builtWidth = w;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        build(w);
        int h = (baseLayout != null ? baseLayout.getHeight() : 0) + padV * 2;
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (baseLayout == null || fillLayout == null) return;
        canvas.save();
        canvas.translate(0, padV);

        if (!active) {
            // обычные строки: просто белый текст, яркость — через alpha самого View
            if (progress >= 0.999f) fillLayout.draw(canvas);
            else baseLayout.draw(canvas);
            canvas.restore();
            return;
        }

        final float w = baseLayout.getWidth();
        final float em = textPx;
        final float fade = FADE_EM * em;
        // край заливки: в начале полностью слева от строки, в конце — справа
        final float edge = -fade * 0.5f + progress * (w + fade);
        final float h = baseLayout.getHeight();

        if (ACTIVE_SCALE != 1f) canvas.scale(ACTIVE_SCALE, ACTIVE_SCALE, 0f, h * 0.5f);

        // 1) тусклая непропетая строка (0.4)
        baseLayout.draw(canvas);

        // 2) пропетая часть: белая заливка с мягким краем (1.0 → 0.4 на ширине 0.882em) и блюмом —
        //    белой размытой тенью под глифами (как text-shadow у Spicy Lyrics: blur 4..16px,
        //    opacity до 100 %). Тень строится по альфе заливки, поэтому светится именно пропетая часть.
        if (progress > 0.001f) {
            fillPaint.setShader(new LinearGradient(edge - fade * 0.5f, 0f, edge + fade * 0.5f, 0f,
                    0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            fillPaint.setAlpha(255);
            if (glow > 0.02f) {
                float blur = (4f + 12f * glow) * 0.6f * density;   // 4..16 CSS px → dp → px
                int sa = (int) (Math.min(1f, glow * 1.85f) * 0.85f * 255f);
                fillPaint.setShadowLayer(blur, 0f, 0f, (sa << 24) | 0xFFFFFF);
            }
            fillLayout.draw(canvas);
            fillPaint.setShadowLayer(0f, 0f, 0f, 0);
        }
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        canvas.restore();
    }
}
