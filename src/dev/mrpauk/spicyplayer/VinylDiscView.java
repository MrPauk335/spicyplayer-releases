package dev.mrpauk.spicyplayer;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Реалистичная виниловая пластинка для макета «Винил»:
 *  - вращающийся диск с концентрическими канавками, дорожками-паузами и круглой обложкой-яблоком по центру;
 *  - неподвижный световой блик (отражение лампы на вращающемся виниле);
 *  - центральное отверстие под шпиндель с фаской.
 */
final class VinylDiscView extends FrameLayout {

    private final FrameLayout rotatingGroup;
    private final ImageView labelArt;
    private final ObjectAnimator spinAnim;
    private boolean wantSpin = false;

    VinylDiscView(Context c, int sizePx) {
        super(c);
        setClipChildren(false);
        setClipToPadding(false);

        int labelPx = Math.max(1, Math.round(sizePx * 0.43f));
        float density = c.getResources().getDisplayMetrics().density;

        // Круглая тень прямо под самой пластинкой (без дочернего чёрного View, чтобы не перекрывать Z-order)
        setElevation(14f * density);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });

        // Вращающийся слой: чёрный винил + канавки + обложка-яблоко по центру
        rotatingGroup = new FrameLayout(c);
        rotatingGroup.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        rotatingGroup.addView(new GroovesView(c), new LayoutParams(sizePx, sizePx, Gravity.CENTER));

        labelArt = new ImageView(c);
        labelArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        labelArt.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        labelArt.setClipToOutline(true);
        labelArt.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        rotatingGroup.addView(labelArt, new LayoutParams(labelPx, labelPx, Gravity.CENTER));
        addView(rotatingGroup, new LayoutParams(sizePx, sizePx, Gravity.CENTER));

        // Неподвижный слой сверху: блик на канавках + ободок яблока + отверстие шпинделя
        addView(new StaticFinishView(c, labelPx / (float) sizePx), new LayoutParams(sizePx, sizePx, Gravity.CENTER));

        spinAnim = ObjectAnimator.ofFloat(rotatingGroup, View.ROTATION, 0f, 360f);
        spinAnim.setDuration(18000L);
        spinAnim.setInterpolator(new LinearInterpolator());
        spinAnim.setRepeatCount(ValueAnimator.INFINITE);
        spinAnim.setRepeatMode(ValueAnimator.RESTART);
    }

    ImageView labelView() {
        return labelArt;
    }

    void clearArt() {
        labelArt.setImageDrawable(null);
        labelArt.setBackgroundColor(UiKit.ART_PLACEHOLDER);
    }

    void setSpinning(boolean play) {
        if (wantSpin == play && (!play || spinAnim.isStarted())) {
            if (play && spinAnim.isPaused()) spinAnim.resume();
            return;
        }
        wantSpin = play;
        if (!isAttachedToWindow()) {
            if (!play && spinAnim.isStarted()) spinAnim.pause();
            return;
        }
        if (play) {
            if (!spinAnim.isStarted()) spinAnim.start();
            else if (spinAnim.isPaused()) spinAnim.resume();
        } else {
            if (spinAnim.isRunning()) spinAnim.pause();
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (wantSpin) {
            if (!spinAnim.isStarted()) spinAnim.start();
            else if (spinAnim.isPaused()) spinAnim.resume();
        }
    }

    @Override protected void onDetachedFromWindow() {
        if (spinAnim.isRunning() || spinAnim.isPaused()) spinAnim.pause();
        super.onDetachedFromWindow();
    }

    /** Чёрный винил, концентрические канавки, дорожки-разделители и мёртвая зона (run-out groove). */
    private static final class GroovesView extends View {
        private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint groovePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelBasePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;

        GroovesView(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            groovePaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStyle(Paint.Style.STROKE);
            labelBasePaint.setColor(0xFF0E0E10);
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f;
            if (r <= 0) return;
            bodyPaint.setShader(new RadialGradient(
                    cx, cy, r,
                    new int[]{0xFF0B0B0D, 0xFF141418, 0xFF0D0D10, 0xFF18181D, 0xFF0A0A0C},
                    new float[]{0f, 0.48f, 0.68f, 0.90f, 1f},
                    Shader.TileMode.CLAMP));
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f;
            if (r <= 2f) return;

            // Тело пластинки
            canvas.drawCircle(cx, cy, r - 0.5f * d, bodyPaint);

            // Концентрические микроканавки (между run-out 0.49R и внешним краем 0.96R)
            int rings = 30;
            for (int i = 0; i < rings; i++) {
                float t = i / (float) (rings - 1);
                float rr = r * (0.495f + t * 0.46f);
                // Две широкие «паузы» между треками на LP
                boolean trackGap = (i == 9 || i == 19);
                if (trackGap) {
                    groovePaint.setStrokeWidth(2.4f * d);
                    groovePaint.setColor(0x66000000);
                } else {
                    groovePaint.setStrokeWidth(0.75f * d);
                    groovePaint.setColor((i % 2 == 0) ? 0x1AFFFFFF : 0x38000000);
                }
                canvas.drawCircle(cx, cy, rr, groovePaint);
            }

            // Глянцевая зона run-out вокруг этикетки
            rimPaint.setStrokeWidth(1.2f * d);
            rimPaint.setColor(0x22FFFFFF);
            canvas.drawCircle(cx, cy, r * 0.48f, rimPaint);

            // Подложка под этикетку (чуть шире обложки для аккуратного канта)
            canvas.drawCircle(cx, cy, r * 0.445f, labelBasePaint);

            // Внешняя фаска диска
            rimPaint.setStrokeWidth(1.5f * d);
            rimPaint.setColor(0x2EFFFFFF);
            canvas.drawCircle(cx, cy, r - 1.2f * d, rimPaint);
        }
    }

    /** Неподвижный слой поверх вращения: перелив света на канавках + кант яблока + отверстие. */
    private static final class StaticFinishView extends View {
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint holePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float labelRatio;
        private final float d;

        StaticFinishView(Context c, float labelRatio) {
            super(c);
            this.labelRatio = labelRatio;
            this.d = c.getResources().getDisplayMetrics().density;
            sheenPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStyle(Paint.Style.STROKE);
            holePaint.setStyle(Paint.Style.FILL);
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f;
            if (r <= 2f) return;
            // Два симметричных блика (эффект «бабочки» на реальной пластинке)
            SweepGradient sg = new SweepGradient(cx, cy,
                    new int[]{
                            0x00FFFFFF, 0x26FFFFFF, 0x05FFFFFF, 0x00FFFFFF,
                            0x00FFFFFF, 0x22FFFFFF, 0x05FFFFFF, 0x00FFFFFF
                    },
                    new float[]{0.00f, 0.11f, 0.22f, 0.34f, 0.50f, 0.61f, 0.72f, 0.84f});
            Matrix m = new Matrix();
            m.setRotate(-32f, cx, cy);
            sg.setLocalMatrix(m);
            sheenPaint.setShader(sg);
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f;
            if (r <= 2f) return;

            // Световой блик строго по канавкам (не перекрывает обложку-яблоко)
            float inner = r * (labelRatio + 0.06f);
            float outer = r * 0.97f;
            sheenPaint.setStrokeWidth(outer - inner);
            canvas.drawCircle(cx, cy, (inner + outer) / 2f, sheenPaint);

            // Тонкий ободок вокруг круглой обложки
            float lr = r * labelRatio;
            ringPaint.setStrokeWidth(1.6f * d);
            ringPaint.setColor(0x55000000);
            canvas.drawCircle(cx, cy, lr + 0.8f * d, ringPaint);
            ringPaint.setStrokeWidth(0.8f * d);
            ringPaint.setColor(0x33FFFFFF);
            canvas.drawCircle(cx, cy, lr + 0.4f * d, ringPaint);

            // Небольшая тень вокруг центрального отверстия
            float holeR = Math.max(4f * d, r * 0.052f);
            holePaint.setColor(0x66000000);
            canvas.drawCircle(cx, cy, holeR + 2.2f * d, holePaint);

            // Центральное отверстие под шпиндель
            holePaint.setColor(0xFF0A0A0C);
            canvas.drawCircle(cx, cy, holeR, holePaint);

            // Металлическая/белая внутренняя фаска отверстия
            ringPaint.setStrokeWidth(1.0f * d);
            ringPaint.setColor(Color.argb(115, 255, 255, 255));
            canvas.drawCircle(cx, cy, holeR - 0.5f * d, ringPaint);
        }
    }
}
