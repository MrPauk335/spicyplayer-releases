package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Minimal wrapping layout for chips. */
public class FlowLayout extends ViewGroup {
    private final int hGap, vGap;

    public FlowLayout(Context c, int hGapPx, int vGapPx) {
        super(c);
        this.hGap = hGapPx;
        this.vGap = vGapPx;
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int maxW = widthMode == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : widthSize;
        int x = 0, y = 0, rowH = 0, maxRowW = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View ch = getChildAt(i);
            if (ch.getVisibility() == GONE) continue;
            measureChild(ch, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int cw = ch.getMeasuredWidth();
            int chh = ch.getMeasuredHeight();
            if (x > 0 && x + cw > maxW) {
                y += rowH + vGap;
                x = 0;
                rowH = 0;
            }
            x += cw + hGap;
            rowH = Math.max(rowH, chh);
            maxRowW = Math.max(maxRowW, x - hGap);
        }
        int totalH = y + rowH;
        int w = widthMode == MeasureSpec.EXACTLY ? widthSize : Math.min(maxRowW, maxW);
        setMeasuredDimension(w, totalH);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int maxW = getWidth();
        int x = 0, y = 0, rowH = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View ch = getChildAt(i);
            if (ch.getVisibility() == GONE) continue;
            int cw = ch.getMeasuredWidth();
            int chh = ch.getMeasuredHeight();
            if (x > 0 && x + cw > maxW) {
                y += rowH + vGap;
                x = 0;
                rowH = 0;
            }
            ch.layout(x, y, x + cw, y + chh);
            x += cw + hGap;
            rowH = Math.max(rowH, chh);
        }
    }
}
