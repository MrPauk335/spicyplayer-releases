package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ImageView;

/** ImageView that always keeps a 1:1 aspect ratio (cover art). */
public class SquareImageView extends ImageView {
    public SquareImageView(Context c) { super(c); }
    public SquareImageView(Context c, AttributeSet a) { super(c, a); }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        int w = getMeasuredWidth();
        setMeasuredDimension(w, w);
    }
}
