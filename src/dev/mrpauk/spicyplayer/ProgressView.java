package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Spotify-style thin progress bar with drag-to-seek. */
public class ProgressView extends View {

    public interface Listener {
        void onSeek(long posMs);
        void onScrub(long posMs, boolean active);
    }

    private final Paint trackP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float barH, thumbR;
    private long posMs = 0, durMs = 30000;
    private boolean dragging = false;
    private float dragFrac = 0f;
    private Listener listener;

    public ProgressView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        barH = 4f * d;
        thumbR = 6f * d;
        trackP.setColor(0x4DFFFFFF);
        progP.setColor(0xFFFFFFFF);
        thumbP.setColor(0xFFFFFFFF);
        setPadding(0, 0, 0, 0);
    }

    public void setListener(Listener l) { this.listener = l; }

    public void setProgress(long pos, long dur) {
        if (dragging) return;
        posMs = Math.max(0, pos);
        if (dur > 0) durMs = dur;
        invalidate();
    }

    private float frac() {
        if (dragging) return dragFrac;
        if (durMs <= 0) return 0f;
        return Math.max(0f, Math.min(1f, (float) posMs / (float) durMs));
    }

    @Override protected void onMeasure(int w, int h) {
        int hh = (int) (32 * getResources().getDisplayMetrics().density);
        setMeasuredDimension(MeasureSpec.getSize(w), resolveSize(hh, h));
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float cx = w / 2f;
        float cy = getHeight() / 2f;
        float half = barH / 2f;
        rect.set(0, cy - half, w, cy + half);
        canvas.drawRoundRect(rect, half, half, trackP);
        float f = frac();
        float px = w * f;
        if (px > barH) {
            rect.set(0, cy - half, px, cy + half);
            canvas.drawRoundRect(rect, half, half, progP);
        }
        float tx = Math.max(thumbR, Math.min(w - thumbR, px));
        canvas.drawCircle(tx, cy, dragging ? thumbR * 1.3f : thumbR * 0.85f, thumbP);
    }

    private void updateDrag(float x) {
        float w = Math.max(1, getWidth());
        dragFrac = Math.max(0f, Math.min(1f, x / w));
        if (listener != null) listener.onScrub((long) (dragFrac * durMs), true);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                updateDrag(e.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) updateDrag(e.getX());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    float f = dragFrac;
                    dragging = false;
                    if (listener != null) {
                        listener.onScrub((long) (f * durMs), false);
                        if (e.getActionMasked() == MotionEvent.ACTION_UP) listener.onSeek((long) (f * durMs));
                    }
                    invalidate();
                }
                return true;
        }
        return super.onTouchEvent(e);
    }
}
