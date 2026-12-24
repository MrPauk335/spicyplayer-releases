package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Тонкая полоска прогресса для мини-плеера (без ползунка). */
public class ThinProgressView extends View {
    private final Paint trackP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private long pos = 0, dur = 0;
    private final float h;

    public ThinProgressView(Context c) {
        super(c);
        h = Math.max(2f, 2.5f * c.getResources().getDisplayMetrics().density);
        trackP.setColor(0x33FFFFFF);
        progP.setColor(0xFFFFFFFF);
    }

    public void setProgress(long posMs, long durMs) {
        pos = Math.max(0, posMs);
        dur = Math.max(0, durMs);
        invalidate();
    }

    public void setColor(int color) {
        progP.setColor(color);
        invalidate();
    }

    @Override protected void onMeasure(int w, int he) {
        setMeasuredDimension(MeasureSpec.getSize(w), Math.round(h));
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float hh = getHeight();
        float rad = hh / 2f;
        r.set(0, 0, w, hh);
        canvas.drawRoundRect(r, rad, rad, trackP);
        float f = dur <= 0 ? 0f : Math.max(0f, Math.min(1f, (float) pos / (float) dur));
        if (f > 0f) {
            r.set(0, 0, Math.max(hh, w * f), hh);
            canvas.drawRoundRect(r, rad, rad, progP);
        }
    }
}
