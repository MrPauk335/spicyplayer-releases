package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.View;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;

/**
 * Строка текста с послоговой синхронизацией — порт Bloom-рендера Spicy Lyrics
 * (src/utils/Lyrics/Animator/Lyrics/LyricsAnimator.ts + src/css/Lyrics/Mixed.css).
 *
 * Перенесено 1 в 1:
 *  - каждый слог — отдельный бокс со своим временем (в Spicy это элементы Lead с IsPartOfWord),
 *    заливка идёт по слогам, между слогами одного слова нет промежутка, между словами — 0.32ch;
 *  - тона: непропетый текст и спетые строки — UNLIT, поющаяся часть — LIT; спетые строки гаснут
 *    до UNLIT через 0.25 с за 0.35 с (cubic-bezier(0.39, 0.575, 0.565, 1));
 *  - «лента» слогов и общий край заливки (RefreshedSweep): fade = 0.882em, Reach для коротких/длинных
 *    слов и концов строк, долив конца строки за RushMs = 500 мс; позиция градиента бокса —
 *    getSweepGradientPosition (−50 — тускло, 100 — ярко);
 *  - подъём слова в момент пения (RefreshedLift: 0.0588em, ω = 5, ζ = 0.93), не выше предыдущего;
 *  - слова длиннее секунды из 2–7 букв делятся на буквы (IsLetterCapable, Bloom) и «горят» по
 *    RefreshedEmphasis: буквы по очереди набухают (до +14 %), светятся (до 50 % альфы, blur 0.17em + 1px)
 *    и расталкивают соседей от середины слова; свечение буквы гасится её тоном (--SLR_LetterLit);
 *  - строка отдыхает в масштабе 0.98 и вырастает до 1.0, когда поётся (transition из Mixed.css).
 *
 * В Bloom у слов нет собственного масштаба и свечения (пружины Scale/Glow — заглушки), только подъём и заливка.
 */
final class SyllableLineView extends View {

    // ---- Mixed.css
    private static final float FADE_EM = 0.882f;              // --SLR_FadeWidth
    private static final float LIT = 1.0f;                    // --SLR_Lit (поющаяся часть — белая)
    private static final float UNLIT = 0.55f;                 // --SLR_Unlit (непропетое и спетые строки)
    private static final float LINE_HEIGHT = 1.1818181818f;   // --lyrics-line-height
    private static final float WORD_GAP_CH = 0.32f;           // margin-right: 0.32ch
    private static final float LINE_SCALE_REST = 0.98f;
    private static final long TONE_DELAY_MS = 250, TONE_DUR_MS = 350;
    private static final long SCALE_UP_DELAY_MS = 150, SCALE_UP_DUR_MS = 500;
    private static final long SCALE_DOWN_DELAY_MS = 50, SCALE_DOWN_DUR_MS = 350;

    // ---- LyricsAnimator.ts
    private static final float POSITION_OFFSET_MS = -33.5f;   // ProcessedPosition = position − 33.5 (Bloom)
    private static final float RUSH_MS = 500f;                // RefreshedSweep.RushMs
    private static final float REACH_ROW_END = 1f, REACH_SHORT = 0.5f, REACH_WORD = 0.25f,
            REACH_SHORT_SPLIT = 0.25f, REACH_SPLIT = 0.12f;
    private static final float LIFT_EM = 0.0588f;             // RefreshedLift.Em
    private static final float LIFT_OMEGA = 5f;
    private static final float LIFT_DAMPING = 0.93f;
    private static final float EMPH_SCALE = 0.14f;            // RefreshedEmphasis
    private static final float EMPH_FROM_MS = 1000f, EMPH_TO_MS = 2000f;
    private static final float EMPH_STAGGER = 0.4f, EMPH_MAX_STAGGER_MS = 400f;
    private static final float EMPH_MAX_PHASE_MS = 3000f;
    private static final float EMPH_GLOW_ALPHA = 0.5f;
    private static final float EMPH_BLUR_EM = 0.17f, EMPH_BLUR_PX = 1f;
    private static final int MIN_SPLIT_MS = 1000;             // IsLetterCapable: MinDuration
    private static final int MIN_LETTERS = 2, MAX_LETTERS = 7;
    private static final float LETTER_START_SHIFT_MS = 21f;   // getSubstractions() (Bloom)
    private static final float LETTER_END_SHIFT_MS = 40f;

    private static final int NOT_SUNG = 0, ACTIVE = 1, SUNG = 2;

    private final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private final float density;
    private SpicyLyricsApi.Line line;
    private float textPx;
    private int padV;
    private int builtWidth = -1;
    private long pos = Long.MIN_VALUE;
    private boolean current = false;
    private boolean ended = false;
    private boolean playing = true;

    private final List<Box> boxes = new ArrayList<>();     // слоги (или целые слова)
    private final List<Group> groups = new ArrayList<>();   // слова
    private float[] edges = new float[0];
    private int rows = 1;

    // состояние строки и CSS-переходы
    private int state = -1;
    private float toneFrom = UNLIT, toneTo = UNLIT;
    private long toneAt;
    private float scaleFrom = LINE_SCALE_REST, scaleTo = LINE_SCALE_REST;
    private long scaleAt;

    private static final class L {
        String text;
        float x, w, widthEm;
        long startMs, endMs;
    }

    /** Один слог (или целое слово, если слогов нет). */
    private static final class Box {
        String text;
        long startMs, endMs;
        float X;        // координата на «ленте» строки (span.X) — без промежутков
        float w;        // ширина бокса
        float drawX;    // экранная координата
        int row;
        boolean rowStart, rowEnd;
        float reach;
        int group;          // индекс слова
        int letterOffset;   // смещение букв этого слога в слове
        L[] letters;        // null — слово не разделено на буквы
    }

    /** Слово: его слоги и (если разделено) все буквы по порядку — для «пламени». */
    private static final class Group {
        long startMs, endMs;
        int letters;
        L[] all;
    }

    /** Состояние «пламени» слова (RefreshedFlameState). */
    private static final class Flame {
        boolean rest;
        int restState;          // 0 — ещё не началось, 1 — отыграло и поднято
        float[] scale, x, y, glow;
    }

    SyllableLineView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
    }

    void setLine(SpicyLyricsApi.Line line, float sizeSp, Typeface tf, int padVDp) {
        this.line = line;
        textPx = sizeSp * getResources().getDisplayMetrics().scaledDensity;
        paint.setTypeface(tf);
        paint.setTextSize(textPx);
        padV = Math.round(padVDp * density);
        builtWidth = -1;
        state = -1;
        requestLayout();
        invalidate();
    }

    long startMs() {
        return line == null ? 0L : line.startMs;
    }

    long endMs() {
        return line == null ? 0L : line.endMs;
    }

    /** Позиция трека (мс). */
    void setPosition(long p) {
        if (p == pos) return;
        pos = p;
        if (current) invalidate();
    }

    /** Идёт ли воспроизведение: на паузе не крутим кадры, пока не доиграют переходы строки. */
    void setPlaying(boolean p) {
        if (playing == p) return;
        playing = p;
        invalidate();
    }

    /** Строка «текущая» — её определяет LyricsOverlay по времени начала строки. */
    void setCurrent(boolean c) {
        if (current == c) return;
        boolean was = current;
        current = c;
        // Строка, которая перестала быть текущей, больше не получает позицию — она сразу считается
        // спетой (Sung) и гаснет до UNLIT, как в Mixed.css.
        ended = was && !c;
        invalidate();
    }

    // ------------------------------------------------------------------ раскладка

    private void build(int width) {
        boxes.clear();
        groups.clear();
        rows = 1;
        if (line == null) return;
        float ch = paint.measureText("0");
        float gap = ch * WORD_GAP_CH;
        float stripX = 0f, curX = 0f;
        int row = 0;
        for (SpicyLyricsApi.Word src : line.words) {
            if (src.text == null || src.text.isEmpty()) continue;
            List<SpicyLyricsApi.Syl> parts = src.parts != null && src.parts.size() > 1 ? src.parts : null;
            List<String> texts = new ArrayList<>();
            List<long[]> times = new ArrayList<>();
            if (parts != null) {
                for (SpicyLyricsApi.Syl s : parts) {
                    if (s.text == null || s.text.isEmpty()) continue;
                    texts.add(s.text);
                    times.add(new long[]{s.startMs, s.endMs});
                }
            }
            if (texts.isEmpty()) {
                texts.add(src.text);
                times.add(new long[]{src.startMs, src.endMs});
            }

            // Сколько букв во всём слове и делим ли слово на буквы (IsLetterCapable, Bloom)
            int totalLetters = 0;
            String[][] graphemes = new String[texts.size()][];
            for (int i = 0; i < texts.size(); i++) {
                graphemes[i] = graphemes(texts.get(i));
                totalLetters += graphemes[i].length;
            }
            long duration = src.endMs - src.startMs;
            boolean split = duration >= MIN_SPLIT_MS
                    && totalLetters >= MIN_LETTERS && totalLetters <= MAX_LETTERS;

            float wordW = 0f;
            float[] widths = new float[texts.size()];
            for (int i = 0; i < texts.size(); i++) {
                widths[i] = paint.measureText(texts.get(i));
                wordW += widths[i];
            }
            if (curX > 0f && curX + wordW > width) {   // слово не разрывается между строками
                row++;
                curX = 0f;
            }

            Group g = new Group();
            g.letters = totalLetters;
            g.startMs = times.get(0)[0] + Math.round(LETTER_START_SHIFT_MS);
            g.endMs = times.get(times.size() - 1)[1] + Math.round(LETTER_END_SHIFT_MS);
            List<L> all = split ? new ArrayList<L>() : null;
            int letterOffset = 0;
            for (int i = 0; i < texts.size(); i++) {
                Box b = new Box();
                b.text = texts.get(i);
                b.startMs = times.get(i)[0] + Math.round(LETTER_START_SHIFT_MS);
                b.endMs = times.get(i)[1] + Math.round(LETTER_END_SHIFT_MS);
                b.w = widths[i];
                b.drawX = curX;
                curX += b.w;
                b.X = stripX;
                stripX += b.w;
                b.row = row;
                b.group = groups.size();
                b.letterOffset = letterOffset;
                if (split) {
                    String[] ls = graphemes[i];
                    L[] arr = new L[ls.length];
                    float lx = 0f;
                    long dur = Math.max(1L, b.endMs - b.startMs);
                    for (int k = 0; k < ls.length; k++) {
                        L l = new L();
                        l.text = ls[k];
                        l.w = paint.measureText(l.text);
                        l.widthEm = textPx > 0f ? l.w / textPx : 0f;
                        l.x = lx;
                        lx += l.w;
                        l.startMs = b.startMs + dur * k / ls.length;
                        l.endMs = b.startMs + dur * (k + 1) / ls.length;
                        arr[k] = l;
                        all.add(l);
                    }
                    b.letters = arr;
                    letterOffset += ls.length;
                }
                boxes.add(b);
            }
            curX += gap;                                // промежуток между словами
            g.all = split ? all.toArray(new L[0]) : null;
            groups.add(g);
        }
        rows = row + 1;
        for (int i = 0; i < boxes.size(); i++) {
            Box b = boxes.get(i);
            b.rowStart = (i == 0) || boxes.get(i - 1).row != b.row;
            b.rowEnd = (i == boxes.size() - 1) || boxes.get(i + 1).row != b.row;
            int letters = groups.get(b.group).letters;
            // getSweepReach
            if (b.letters != null) b.reach = letters <= 2 ? REACH_SHORT_SPLIT : REACH_SPLIT;
            else if (b.rowEnd) b.reach = REACH_ROW_END;
            else b.reach = letters <= 2 ? REACH_SHORT : REACH_WORD;
        }
        edges = new float[boxes.size()];
    }

    private static String[] graphemes(String s) {
        List<String> out = new ArrayList<>();
        BreakIterator it = BreakIterator.getCharacterInstance();
        it.setText(s);
        int start = it.first();
        for (int end = it.next(); end != BreakIterator.DONE; start = end, end = it.next()) {
            out.add(s.substring(start, end));
        }
        return out.toArray(new String[0]);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        if (w != builtWidth) {
            build(w);
            builtWidth = w;
        }
        int h = Math.round(rows * textPx * LINE_HEIGHT) + padV * 2;
        setMeasuredDimension(w, h);
    }

    // ------------------------------------------------------------------ анимация (порт LyricsAnimator)

    /** updateLineSweep: где сейчас край заливки для каждого слога. */
    private void computeEdges(long p, float fade) {
        final float half = fade / 2f;
        float reached = Float.NEGATIVE_INFINITY;
        float carried = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < boxes.size(); i++) {
            Box b = boxes.get(i);
            float start = b.X - half;
            float from = b.rowStart ? start : Math.max(start, carried);
            float to = Math.max(from, b.X + b.w + fade * b.reach - half);
            carried = to;
            float at = Float.NEGATIVE_INFINITY;
            if (p >= b.endMs) {
                at = to;
                float lit = b.X + b.w + half;
                if (b.rowEnd && to < lit) {
                    at = to + (lit - to) * Math.min(1f, (p - b.endMs) / RUSH_MS);
                }
            } else if (p > b.startMs) {
                float share = (p - b.startMs) / (float) Math.max(1L, b.endMs - b.startMs);
                at = from + (to - from) * share;
            }
            edges[i] = at;
            if (at > reached) reached = at;
        }
        float before = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < boxes.size(); i++) {
            Box b = boxes.get(i);
            if (b.rowStart) before = Float.NEGATIVE_INFINITY;
            float at = edges[i];
            if (p >= b.endMs) edges[i] = reached;
            else if (p <= b.startMs) edges[i] = before;
            if (at > before) before = at;
        }
    }

    /** getSweepGradientPosition: −50 — тускло, 100 — ярко. */
    private static float gradientPosition(float edge, float x, float width, float fade) {
        if (edge == Float.NEGATIVE_INFINITY) return -50f;
        float rest = (width + fade / 2f - (edge - x)) / (width + fade);
        float v = 100f - 150f * rest;
        return Math.max(-50f, Math.min(100f, v));
    }

    /** getRefreshedLift: пружина подъёма слова, 0..1. */
    private static float lift(long elapsedMs) {
        if (elapsedMs <= 0) return 0f;
        float t = elapsedMs / 1000f;
        float decay = (float) Math.exp(-LIFT_DAMPING * LIFT_OMEGA * t);
        if (decay < 1e-4f) return 1f;
        float wd = LIFT_OMEGA * (float) Math.sqrt(1f - LIFT_DAMPING * LIFT_DAMPING);
        return 1f - decay * ((float) Math.cos(wd * t) + ((LIFT_DAMPING * LIFT_OMEGA) / wd) * (float) Math.sin(wd * t));
    }

    /** getRefreshedFlame: состояние букв слова (по всем его слогам). */
    private void flame(Group g, long p, Flame out) {
        final L[] letters = g.all;
        final int n = letters.length;
        out.rest = true;
        if (ended) {                       // строка уже спета — буквы отыграли и подняты
            out.restState = 1;
            return;
        }
        final float duration = Math.max(1f, g.endMs - g.startMs);
        final float phase = Math.min(duration, EMPH_MAX_PHASE_MS);
        final float stagger = Math.min(EMPH_STAGGER * duration / n, EMPH_MAX_STAGGER_MS);
        final float holdMs = 2f * duration / n;
        final float peak = EMPH_SCALE * (clamp(duration / EMPH_FROM_MS, 1f, EMPH_TO_MS / EMPH_FROM_MS) - 1f);
        final float held = bezier(0.25f, 0.1f, 0.25f, 1f, Math.min(1f, holdMs / phase));
        final long elapsed = p - letters[0].startMs;
        if (elapsed <= 0) {
            out.restState = 0;
            return;
        }
        final float lastAt = elapsed - (n - 1) * stagger;
        if (lastAt >= holdMs + phase && lift((long) lastAt) >= 1f) {
            out.restState = 1;
            return;
        }
        out.rest = false;
        out.scale = new float[n];
        out.glow = new float[n];
        out.y = new float[n];
        out.x = new float[n];
        for (int i = 0; i < n; i++) {
            float at = elapsed - i * stagger;
            float amount;
            if (at > 0f && at < holdMs) amount = bezier(0.25f, 0.1f, 0.25f, 1f, Math.min(1f, at / phase));
            else if (at >= holdMs) amount = held * (1f - bezier(0.25f, 0.1f, 0.25f, 1f, Math.min(1f, (at - holdMs) / phase)));
            else amount = 0f;
            out.scale[i] = 1f + peak * amount;
            out.glow[i] = EMPH_GLOW_ALPHA * amount;
            out.y[i] = -LIFT_EM * lift((long) at);
        }
        // Каждая буква растёт от своей середины и выталкивается наружу от середины слова.
        float[] half = new float[n];
        for (int i = 0; i < n; i++) half[i] = (out.scale[i] - 1f) * letters[i].widthEm / 2f;
        float middle = (n % 2 == 0) ? n / 2f - 0.5f : (float) Math.floor(n / 2f);
        boolean middleIsInt = Math.abs(middle - Math.round(middle)) < 1e-4f;
        int leftStart = middleIsInt ? (int) Math.round(middle) - 1 : (int) Math.floor(middle);
        int rightStart = middleIsInt ? (int) Math.round(middle) + 1 : (int) Math.ceil(middle);
        for (int i = leftStart; i >= 0; i--) {
            float push = half[i];
            if (i + 1 <= middle) push += half[i + 1];
            if (i + 1 < middle) push += Math.abs(out.x[i + 1]);
            out.x[i] = -push / 2f;
        }
        for (int i = rightStart; i < n; i++) {
            float push = half[i];
            if (i - 1 >= middle) push += half[i - 1];
            if (i - 1 > middle) push += Math.abs(out.x[i - 1]);
            out.x[i] = push / 2f;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** cubic-bezier(x1, y1, x2, y2) как в CSS. */
    private static float bezier(float x1, float y1, float x2, float y2, float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        float lo = 0f, hi = 1f, u = t;
        for (int i = 0; i < 24; i++) {
            u = (lo + hi) / 2f;
            float x = 3f * (1f - u) * (1f - u) * u * x1 + 3f * (1f - u) * u * u * x2 + u * u * u;
            if (Math.abs(x - t) < 1e-4f) break;
            if (x < t) lo = u; else hi = u;
        }
        return 3f * (1f - u) * (1f - u) * u * y1 + 3f * (1f - u) * u * u * y2 + u * u * u;
    }

    // ------------------------------------------------------------------ состояние строки и переходы

    private void updateState(int s, long now) {
        if (s == state) return;
        state = s;
        toneFrom = toneNow(now);
        toneTo = s == ACTIVE ? LIT : UNLIT;
        toneAt = now;
        scaleFrom = scaleNow(now);
        scaleTo = s == ACTIVE ? 1f : LINE_SCALE_REST;
        scaleAt = now;
    }

    private float toneNow(long now) {
        long t = now - toneAt - TONE_DELAY_MS;
        if (t <= 0) return toneFrom;
        float k = Math.min(1f, t / (float) TONE_DUR_MS);
        return toneFrom + (toneTo - toneFrom) * bezier(0.39f, 0.575f, 0.565f, 1f, k);
    }

    private float scaleNow(long now) {
        boolean up = scaleTo > scaleFrom;
        long t = now - scaleAt - (up ? SCALE_UP_DELAY_MS : SCALE_DOWN_DELAY_MS);
        if (t <= 0) return scaleFrom;
        float k = Math.min(1f, t / (float) (up ? SCALE_UP_DUR_MS : SCALE_DOWN_DUR_MS));
        return scaleFrom + (scaleTo - scaleFrom) * bezier(0.4f, 0.1f, 0f, 1f, k);
    }

    private boolean transitioning(long now) {
        return now < toneAt + TONE_DELAY_MS + TONE_DUR_MS
                || now < scaleAt + SCALE_UP_DELAY_MS + SCALE_UP_DUR_MS;
    }

    // ------------------------------------------------------------------ отрисовка

    @Override protected void onDraw(Canvas canvas) {
        if (line == null || boxes.isEmpty()) return;
        final long now = SystemClock.uptimeMillis();
        final long p = pos == Long.MIN_VALUE ? Long.MIN_VALUE / 4 : pos + Math.round(POSITION_OFFSET_MS);
        final int s = ended ? SUNG : (p < line.startMs ? NOT_SUNG : (p >= line.endMs ? SUNG : ACTIVE));
        updateState(s, now);

        final float tone = toneNow(now);
        final float lineScale = scaleNow(now);
        final boolean animating = current && p >= line.startMs;   // Active или Settling
        final float fade = textPx * FADE_EM;
        final float lineH = textPx * LINE_HEIGHT;
        final android.graphics.Paint.FontMetrics fm = paint.getFontMetrics();
        final float baseline0 = -fm.ascent;

        canvas.save();
        canvas.translate(0, padV);
        if (lineScale != 1f) canvas.scale(lineScale, lineScale, 0f, rows * lineH); // transform-origin: left bottom
        if (animating) computeEdges(p, fade);

        float floatCap = 1f;
        Flame flame = new Flame();
        int lastGroup = -1;
        for (int bi = 0; bi < boxes.size(); bi++) {
            Box b = boxes.get(bi);
            Group g = groups.get(b.group);
            if (b.group != lastGroup) {
                lastGroup = b.group;
                if (g.all != null) flame(g, p, flame);
            }
            final float baseline = b.row * lineH + baseline0;
            if (b.letters == null) {
                // --- слог целиком: только подъём и заливка
                floatCap = Math.min(floatCap, lift(p - b.startMs));
                float y = -LIFT_EM * textPx * floatCap;
                boolean grad = animating && s == ACTIVE;
                float gp = grad ? gradientPosition(edges[bi], b.X, b.w, fade) : 0f;
                drawBox(canvas, b.text, b.drawX, baseline + y, b.w, gp, grad, tone, 0f, 1f, fade);
            } else {
                // --- слог по буквам: «пламя» + заливка по краю
                for (int k = 0; k < b.letters.length; k++) {
                    L l = b.letters[k];
                    int gi = b.letterOffset + k;
                    float scale = 1f, tx = 0f, ty = 0f, glow = 0f;
                    if (flame.rest) {
                        ty = -LIFT_EM * flame.restState;
                    } else {
                        scale = flame.scale[gi];
                        tx = flame.x[gi];
                        ty = flame.y[gi];
                        glow = flame.glow[gi];
                    }
                    boolean grad = animating;
                    float gp = grad ? gradientPosition(edges[bi], b.X + l.x, l.w, fade) : 0f;
                    float lit = clamp((gp + 50f) / 150f, 0f, 1f);
                    float letterTone = UNLIT + (LIT - UNLIT) * lit;
                    float x = b.drawX + l.x;
                    float by = baseline + ty * textPx;
                    canvas.save();
                    if (tx != 0f || ty != 0f) canvas.translate(tx * textPx, 0f);
                    if (scale != 1f) canvas.scale(scale, scale, x + l.w / 2f, by - 0.2f * textPx); // 50% 80%
                    drawBox(canvas, l.text, x, by, l.w, gp, grad, tone, glow, letterTone, fade);
                    canvas.restore();
                }
            }
        }
        canvas.restore();

        if ((animating && playing) || transitioning(now)) postInvalidateOnAnimation();
    }

    /**
     * Рисует один бокс (слог или букву): градиент LIT → UNLIT по краю заливки либо ровный тон строки.
     *
     * @param gp         позиция градиента бокса (−50 тускло … 100 ярко)
     * @param grad       рисовать ли градиент (иначе ровный тон строки)
     * @param tone       ровный тон строки
     * @param glow       свечение буквы, 0..0.5
     * @param glowTone   тон буквы, на который гасится свечение
     */
    private void drawBox(Canvas canvas, String text, float x, float baseline, float width,
                         float gp, boolean grad, float tone, float glow, float glowTone, float fade) {
        if (grad) {
            float p = (100f - gp) / 1.5f;                       // background-position, %
            float center = x + width + fade / 2f - (width + fade) * p / 100f;
            paint.setShader(new LinearGradient(center - fade / 2f, 0f, center + fade / 2f, 0f,
                    argb(LIT), argb(UNLIT), Shader.TileMode.CLAMP));
            paint.setColor(0xFFFFFFFF);
        } else {
            paint.setShader(null);
            paint.setColor(argb(tone));
        }
        if (glow > 0.004f) {
            float blur = EMPH_BLUR_EM * textPx + EMPH_BLUR_PX * density;
            paint.setShadowLayer(blur, 0f, 0f, argb(glow * glowTone));
        }
        canvas.drawText(text, x, baseline, paint);
        paint.clearShadowLayer();
        paint.setShader(null);
    }

    private static int argb(float alpha) {
        int a = Math.round(clamp(alpha, 0f, 1f) * 255f);
        return (a << 24) | 0xFFFFFF;
    }
}
