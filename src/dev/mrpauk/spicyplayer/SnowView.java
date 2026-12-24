package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * Снег поверх размытого фона экрана текста — порт эффекта из Spicy Lyrics
 * (src/components/DynamicBG/Seasonal/WinterSnow.ts + WinterSnow.css).
 *
 * Что взято из оригинала:
 *  - спрайт снежинки: радиальный градиент 64x64 (белое ядро, голубовато-серая кайма);
 *  - глубина снежинки: depth = rand^2, radius = 2.5 + depth*5, скорость 14 + depth*46,
 *    покачивание 6 + depth*18 (скорость 0.3..1.0), прозрачность 0.4 + depth*0.4;
 *  - плотность: 240 штук на 1920x1080 при 100 % слайдера (= 60), у нас чуть плотнее (110 %);
 *  - плавное появление слоя за 1.2 с и растворение новых снежинок за 0.8 с;
 *  - общий медленный ветер sin(t * 0.00009) * 15 px/с, усиленный для близких снежинок;
 *  - скорость падает до 0.15, когда трек на паузе (реакция на музыку без аудиоанализа);
 *  - мороз по краям экрана: градиенты к краям, ледяные кристаллы-веточки, крупинки и
 *    вырезанный размытый центр (drawFrost).
 */
final class SnowView extends View {

    // --- константы из WinterSnow.ts ---
    private static final float FLAKES_PER_FULL_HD = 240f;
    private static final float AMOUNT = 0.25f * 1.1f;   // 100 % слайдера + 10 % для телефона
    private static final int MIN_FLAKES = 40;
    private static final int MAX_FLAKES = 400;
    private static final float FLAKE_FADE_S = 0.8f;
    private static final float LAYER_FADE_S = 1.2f;
    private static final float MAX_FRAME_DELTA_S = 0.1f;
    private static final float FROST_REACH = 0.1f;
    private static final float FROST_CRYSTALS_PER_1000PX = 22f;
    private static final int FROST_SEED = 0x5eed;
    private static final float FROST_SCALE = 1.7f;      // чуть толще волосков для плотного экрана

    private final Paint flakePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();
    private final RectF cutRect = new RectF();
    private final Random rnd = new Random();

    private Bitmap sprite;
    private Bitmap frost;

    private float[] fx, fy, depth, radius, fallSpeed, swayPhase, swaySpeed, swayAmount, opacity, fade;
    private int n;

    private boolean running = false;
    private boolean inited = false;
    private long lastT;
    private float layerFade = 0f;
    private float speed = 1f;
    private float wind = 0f;
    private boolean playing = true;

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            if (!running) return;
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(MAX_FRAME_DELTA_S, Math.max(0.001f, (now - lastT) / 1000f));
            lastT = now;
            step(dt, now);
            invalidate();
            postDelayed(this, 16);
        }
    };

    SnowView(Context c) {
        super(c);
        sprite = makeSprite();
    }

    void start() {
        if (running) return;
        running = true;
        layerFade = 0f;
        lastT = SystemClock.uptimeMillis();
        removeCallbacks(frame);
        postDelayed(frame, 16);
    }

    void stop() {
        running = false;
        removeCallbacks(frame);
    }

    /** Реакция на воспроизведение: на паузе снег почти замирает (0.15), как в оригинале. */
    void setPlaying(boolean p) {
        playing = p;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && !inited) init(w, h);
    }

    // ------------------------------------------------------------------ спрайт

    private static Bitmap makeSprite() {
        final int size = 64;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        RadialGradient g = new RadialGradient(size / 2f, size / 2f, size / 2f,
                new int[]{
                        0xFFFFFFFF,
                        0xE6FFFFFF,
                        argb(0.55f, 230, 236, 245),
                        argb(0.22f, 70, 85, 105),
                        argb(0f, 70, 85, 105)
                },
                new float[]{0f, 0.3f, 0.5f, 0.7f, 1f},
                Shader.TileMode.CLAMP);
        p.setShader(g);
        c.drawRect(0, 0, size, size, p);
        return bmp;
    }

    // ------------------------------------------------------------------ инициализация

    private void init(int w, int h) {
        inited = true;
        float area = (float) w * h;
        float target = area / (1920f * 1080f) * FLAKES_PER_FULL_HD * AMOUNT;
        float amount = AMOUNT / 0.25f;
        n = Math.round(Math.max(MIN_FLAKES * amount, Math.min(MAX_FLAKES * amount, target)));
        n = Math.max(1, Math.min(n, 400));

        fx = new float[n]; fy = new float[n]; depth = new float[n];
        radius = new float[n]; fallSpeed = new float[n];
        swayPhase = new float[n]; swaySpeed = new float[n]; swayAmount = new float[n];
        opacity = new float[n]; fade = new float[n];

        // как в оригинале: fallSpeed задан для окна 1080 по высоте, на телефоне масштабируем,
        // чтобы снежинки пересекали экран за те же ~18..77 секунд
        float speedScale = h / 1400f;

        for (int i = 0; i < n; i++) {
            makeFlake(i, w, h, speedScale);
            fy[i] = rnd.nextFloat() * h;      // при первом показе снег уже по всему экрану
            fade[i] = 0f;
        }
        frost = buildFrost(w, h);
    }

    private void makeFlake(int i, int w, int h, float speedScale) {
        float d = rnd.nextFloat();
        d = d * d;                            // depth = rand^2 — больше дальних мелких
        depth[i] = d;
        fx[i] = rnd.nextFloat() * w;
        fy[i] = -10f;
        radius[i] = 2.5f + d * 5f;
        fallSpeed[i] = (14f + d * 46f) * speedScale;
        swayPhase[i] = rnd.nextFloat() * 6.2831853f;
        swaySpeed[i] = 0.3f + rnd.nextFloat() * 0.7f;
        swayAmount[i] = 6f + d * 18f;
        opacity[i] = 0.4f + d * 0.4f;
    }

    // ------------------------------------------------------------------ анимация

    private void step(float dt, long now) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        layerFade = Math.min(1f, layerFade + dt / LAYER_FADE_S);

        // music.speed из оригинала: playing ? 1 : 0.15, плавно (rate 3)
        float targetSpeed = playing ? 1f : 0.15f;
        speed += (targetSpeed - speed) * (1f - (float) Math.exp(-3f * dt));

        // общий порыв ветра: sin(t * 0.00009) * 15, на паузе стихает (rate 1)
        float gust = (float) Math.sin(now * 0.00009) * 15f;
        wind += ((playing ? gust : 0f) - wind) * (1f - (float) Math.exp(-1f * dt));

        float fadeStep = dt / FLAKE_FADE_S;
        float speedScale = h / 1400f;

        for (int i = 0; i < n; i++) {
            if (fade[i] < 1f) fade[i] = Math.min(1f, fade[i] + fadeStep);
            fy[i] += fallSpeed[i] * speed * dt;
            fx[i] += wind * (0.4f + 0.6f * depth[i]) * dt;
            swayPhase[i] += swaySpeed[i] * speed * dt;

            float margin = radius[i] + swayAmount[i];
            if (fx[i] < -margin) fx[i] += w + margin * 2f;
            else if (fx[i] > w + margin) fx[i] -= w + margin * 2f;

            if (fy[i] - radius[i] > h) {
                float keep = fade[i];
                makeFlake(i, w, h, speedScale);
                fy[i] = -radius[i];
                fade[i] = keep;
            }
        }
    }

    // ------------------------------------------------------------------ отрисовка

    @Override protected void onDraw(Canvas canvas) {
        if (!inited) return;
        if (frost != null) canvas.drawBitmap(frost, 0, 0, null);
        if (sprite == null || layerFade <= 0f) return;

        for (int i = 0; i < n; i++) {
            float a = opacity[i] * fade[i] * layerFade;
            if (a <= 0.004f) continue;
            float r = radius[i];
            float cx = fx[i] + (float) Math.sin(swayPhase[i]) * swayAmount[i];
            dst.set(cx - r, fy[i] - r, cx + r, fy[i] + r);
            flakePaint.setAlpha((int) (Math.min(1f, a) * 255f));
            canvas.drawBitmap(sprite, null, dst, flakePaint);
        }
    }

    // ------------------------------------------------------------------ мороз по краям (drawFrost)

    private Bitmap buildFrost(int w, int h) {
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float reach = Math.min(w, h) * FROST_REACH;
        Rnd rand = new Rnd(FROST_SEED);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // линейные градиенты от каждой кромки внутрь
        float[][] edges = {
                {0, 0, 0, reach},
                {0, h, 0, h - reach},
                {0, 0, reach, 0},
                {w, 0, w - reach, 0}
        };
        for (float[] e : edges) {
            p.setShader(new LinearGradient(e[0], e[1], e[2], e[3],
                    argb(0.14f, 225, 238, 255), argb(0f, 225, 238, 255), Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
        }
        // радиальные подсветки в углах
        float[][] corners = {{0, 0}, {w, 0}, {0, h}, {w, h}};
        for (float[] k : corners) {
            p.setShader(new RadialGradient(k[0], k[1], reach,
                    argb(0.17f, 235, 244, 255), argb(0f, 235, 244, 255), Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
        }
        p.setShader(null);

        // ледяные кристаллы-веточки
        Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
        lp.setStyle(Paint.Style.STROKE);
        lp.setStrokeCap(Paint.Cap.ROUND);
        lp.setColor(0xFFEBF4FF);
        int crystals = Math.round(((w + h) * 2f) / 1000f * FROST_CRYSTALS_PER_1000PX);
        for (int i = 0; i < crystals; i++) {
            float[] e = nearEdge(rand, w, h, reach);
            float angle = e[2] + (rand.next() - 0.5f) * 1.6f;
            branch(c, lp, e[0], e[1], angle, reach * (0.12f + rand.next() * 0.28f), 2, rand);
        }

        // мелкие крупинки у кромок
        Paint sp = new Paint();
        sp.setStyle(Paint.Style.FILL);
        sp.setColor(0xFFF0F7FF);
        int specks = Math.round((w + h) * 1.6f);
        for (int i = 0; i < specks; i++) {
            float[] e = nearEdge(rand, w, h, reach);
            sp.setAlpha((int) ((0.12f + rand.next() * 0.28f) * 255f));
            float r = (0.4f + rand.next() * 0.9f) * FROST_SCALE;
            c.drawRect(e[0] - r / 2f, e[1] - r / 2f, e[0] + r / 2f, e[1] + r / 2f, sp);
        }

        // вырезаем размытый центр — мороз остаётся только по краям
        Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);
        cut.setColor(0xFF000000);
        cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        cut.setMaskFilter(new BlurMaskFilter(reach * 0.3f, BlurMaskFilter.Blur.NORMAL));
        float inset = reach * 0.5f;
        cutRect.set(inset, inset, w - inset, h - inset);
        c.drawRoundRect(cutRect, reach * 0.8f, reach * 0.8f, cut);

        return bmp;
    }

    /** Случайная точка у одной из кромок: [x, y, угол «внутрь»]. */
    private static float[] nearEdge(Rnd rand, int w, int h, float reach) {
        float d = reach * rand.next() * rand.next() * rand.next();   // rand()^3 — ближе к кромке
        float along = rand.next();
        switch ((int) (rand.next() * 4f)) {
            case 0: return new float[]{along * w, d, (float) (Math.PI / 2)};
            case 1: return new float[]{along * w, h - d, (float) (-Math.PI / 2)};
            case 2: return new float[]{d, along * h, 0f};
            default: return new float[]{w - d, along * h, (float) Math.PI};
        }
    }

    private static void branch(Canvas c, Paint p, float x, float y, float angle,
                               float length, int level, Rnd rand) {
        float x2 = x + (float) Math.cos(angle) * length;
        float y2 = y + (float) Math.sin(angle) * length;
        p.setAlpha((int) ((0.10f + 0.07f * level) * 255f));
        p.setStrokeWidth((0.35f + 0.25f * level) * FROST_SCALE);
        c.drawLine(x, y, x2, y2, p);
        if (level == 0) return;
        int forks = 2 + (int) (rand.next() * 3f);
        for (int i = 1; i <= forks; i++) {
            float t = i / (float) (forks + 1);
            float bx = x + (x2 - x) * t;
            float by = y + (y2 - y) * t;
            float sub = length * (0.45f - 0.25f * t);
            branch(c, p, bx, by, angle + (float) (Math.PI / 3), sub, level - 1, rand);
            branch(c, p, bx, by, angle - (float) (Math.PI / 3), sub, level - 1, rand);
        }
    }

    // ------------------------------------------------------------------ утилиты

    private static int argb(float a, int r, int g, int b) {
        return (Math.round(Math.max(0f, Math.min(1f, a)) * 255f) << 24) | (r << 16) | (g << 8) | b;
    }

    /** Детерминированный ГПСЧ (mulberry32 из WinterSnow.ts), чтобы мороз не мерцал при пересоздании. */
    private static final class Rnd {
        private int state;
        Rnd(int seed) { state = seed; }
        float next() {
            state += 0x6D2B79F5;
            int t = state;
            t = (t ^ (t >>> 15)) * (t | 1);
            t ^= t + ((t ^ (t >>> 7)) * (t | 61));
            return ((t ^ (t >>> 14)) >>> 0) / 4294967296f;
        }
    }
}
