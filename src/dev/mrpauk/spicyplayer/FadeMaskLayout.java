package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.widget.FrameLayout;

/**
 * Контейнер с плавным затуханием содержимого у верхнего и нижнего края — как mask-image у
 * .LyricsContent в Spicy Lyrics (transparent 0 → 16px → непрозрачно к 64px): строки текста
 * не обрезаются жёстко под шапкой и над кнопками управления, а растворяются в фоне.
 *
 * Маска рисуется через saveLayer + PorterDuff.Mode.DST_OUT: градиент вычитает альфу уже
 * нарисованного содержимого (самого текста), не трогая фон под контейнером.
 */
final class FadeMaskLayout extends FrameLayout {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int fadeTop, fadeBottom;

    FadeMaskLayout(Context c, int fadeTopPx, int fadeBottomPx) {
        super(c);
        fadeTop = Math.max(0, fadeTopPx);
        fadeBottom = Math.max(0, fadeBottomPx);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) {
            super.dispatchDraw(canvas);
            return;
        }
        final int save = canvas.saveLayer(0, 0, w, h, null);
        super.dispatchDraw(canvas);
        if (fadeTop > 0) {
            paint.setShader(new LinearGradient(0, 0, 0, fadeTop, 0xFF000000, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, fadeTop, paint);
        }
        if (fadeBottom > 0) {
            paint.setShader(new LinearGradient(0, h - fadeBottom, 0, h, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
            canvas.drawRect(0, h - fadeBottom, w, h, paint);
        }
        paint.setShader(null);
        canvas.restoreToCount(save);
    }
}
