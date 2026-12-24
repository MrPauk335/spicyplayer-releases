package dev.mrpauk.spicyplayer;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Экран текста в стиле Spicy Lyrics (Bloom-рендер): размытая обложка + затемнение на фоне, крупные
 * белые строки; текущая строка — белая заливка с мягким краем и свечением (блюмом) по ходу пения,
 * пропетые строки 0.35, будущие 0.45, автоскролл держит активную строку по центру, тап по строке — перемотка.
 *
 * Синхронизация: послоговая из community-базы Spicy Lyrics (developer API, нужен свой ключ) либо
 * пословная, синтезированная из построчных таймингов Spotify/LRCLIB.
 */
final class LyricsOverlay {

    private static final int C_WHITE = 0xFFFFFFFF;
    private static final int C_UNSYNCED = 0xE6FFFFFF;

    private static final ExecutorService BG_POOL = Executors.newSingleThreadExecutor();

    private final MainActivity a;
    final FrameLayout root;
    private final ImageView bgArt, cover;
    private final View scrim;
    private final SnowView snow;
    private final TextView title, artist, message, source;
    private final ImageView play;
    private final LinearLayout linesBox;
    private final ScrollView scroll;
    private final ThinProgressView prog;
    private final LinearLayout contentCol;
    private final List<View> lineViews = new ArrayList<>();
    private List<Long> times = null;
    private List<SpicyLyricsApi.Line> syl = null;
    private Track lastTrack = null;
    private String shownKey = "";
    private String loadedKey = "";
    private String bgUrl = "";
    private int activeIdx = -2;
    private boolean loading = false;
    private boolean playingShown = false;
    private int tintColor = 0xFF2A2A2A;
    private final int topSpacerPx, bottomSpacerPx;

    LyricsOverlay(MainActivity a) {
        this.a = a;
        root = new FrameLayout(a);
        root.setClickable(true);
        root.setBackgroundColor(UiKit.BG);

        // размытая обложка трека на фоне
        bgArt = new ImageView(a);
        bgArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgArt.setAlpha(0f);
        root.addView(bgArt, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // затемняющий градиент с оттенком обложки
        scrim = new View(a);
        root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyTint();

        // падающий снег поверх фона (под текстом)
        snow = new SnowView(a);
        root.addView(snow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int h = a.getResources().getDisplayMetrics().heightPixels;
        topSpacerPx = Math.round(h * 0.24f);
        bottomSpacerPx = Math.round(h * 0.42f);

        contentCol = new LinearLayout(a);
        contentCol.setOrientation(LinearLayout.VERTICAL);
        contentCol.setPadding(a.dp(20), a.getTopInset() + a.dp(4), a.dp(20), a.getBottomInset() + a.dp(8));

        // верхняя панель: стрелка вниз, обложка, название/исполнитель
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(UiKit.tapIcon(a, R.drawable.encore_icon_chevron_down, Color.WHITE, 26, v -> a.closeLyrics()));
        cover = new ImageView(a);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setClipToOutline(true);
        cover.setBackground(UiKit.gd(a, 0xFF2A2A2A, 6));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(40), a.dp(40));
        clp.setMargins(a.dp(2), 0, a.dp(10), 0);
        top.addView(cover, clp);
        LinearLayout mid = new LinearLayout(a);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        mid.setPadding(a.dp(2), 0, a.dp(4), 0);
        title = UiKit.tv(a, "", 15f, Color.WHITE, Fonts.titleBold());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        artist = UiKit.tv(a, "", 12.5f, 0xCCFFFFFF, Fonts.uiRegular());
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        artist.setPadding(0, a.dp(2), 0, 0);
        mid.addView(title);
        mid.addView(artist);
        top.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        source = UiKit.tv(a, "", 10.5f, 0x99FFFFFF, Fonts.uiRegular());
        source.setSingleLine(true);
        source.setGravity(Gravity.END);
        source.setPadding(a.dp(8), a.dp(6), 0, a.dp(6));
        source.setOnClickListener(v -> openKeyDialog());
        top.addView(source, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        contentCol.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        prog = new ThinProgressView(a);
        prog.setColor(UiKit.GREEN);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(3));
        plp.setMargins(0, a.dp(8), 0, 0);
        contentCol.addView(prog, plp);

        scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        linesBox = new LinearLayout(a);
        linesBox.setOrientation(LinearLayout.VERTICAL);
        linesBox.setPadding(a.dp(2), 0, a.dp(2), 0);
        scroll.addView(linesBox, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        message = UiKit.tv(a, "", 17f, 0xE6FFFFFF, Fonts.uiRegular());
        message.setGravity(Gravity.CENTER);
        message.setPadding(a.dp(24), a.dp(40), a.dp(24), a.dp(40));
        message.setClickable(true);
        message.setOnClickListener(v -> reload());
        message.setVisibility(View.GONE);
        // плавное затухание строк у краёв области прокрутки (mask-image из Spicy Lyrics)
        FrameLayout scrollWrap = new FadeMaskLayout(a, a.dp(38), a.dp(46));
        scrollWrap.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollWrap.addView(message, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        contentCol.addView(scrollWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // нижние кнопки управления
        LinearLayout ctr = new LinearLayout(a);
        ctr.setOrientation(LinearLayout.HORIZONTAL);
        ctr.setGravity(Gravity.CENTER_VERTICAL);
        ctr.setPadding(0, a.dp(6), 0, 0);
        ImageView prev = UiKit.icon(a, R.drawable.encore_icon_skip_back, Color.WHITE, 30);
        prev.setOnClickListener(v -> a.prevTrack());
        ctr.addView(wrap(prev, 50));
        FrameLayout playSlot = new FrameLayout(a);
        FrameLayout playCircle = new FrameLayout(a);
        playCircle.setBackground(UiKit.circle(Color.WHITE));
        play = new ImageView(a);
        play.setImageResource(R.drawable.encore_icon_play);
        play.setColorFilter(UiKit.BLACK);
        playCircle.addView(play, new FrameLayout.LayoutParams(a.dp(24), a.dp(24), Gravity.CENTER));
        playSlot.addView(playCircle, new FrameLayout.LayoutParams(a.dp(56), a.dp(56), Gravity.CENTER));
        playSlot.setClickable(true);
        playSlot.setOnClickListener(v -> a.togglePlayback());
        ctr.addView(playSlot, new LinearLayout.LayoutParams(0, a.dp(56), 1f));
        ImageView next = UiKit.icon(a, R.drawable.encore_icon_skip_next, Color.WHITE, 30);
        next.setOnClickListener(v -> a.nextTrack());
        ctr.addView(wrap(next, 50));
        contentCol.addView(ctr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(contentCol, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private FrameLayout wrap(View child, int sizeDp) {
        FrameLayout f = new FrameLayout(a);
        f.addView(child, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(0, a.dp(sizeDp), 1f));
        f.setClickable(true);
        f.setOnClickListener(v -> child.performClick());
        return f;
    }

    void setInsets(int top, int bottom) {
        contentCol.setPadding(a.dp(20), top + a.dp(4), a.dp(20), bottom + a.dp(8));
    }

    /** Тон фона под обложку (цвет из Now Playing). */
    void setColor(int color) {
        tintColor = color;
        applyTint();
    }

    private void applyTint() {
        int c = ArtLoader.shade(tintColor, 0.55f);
        int top = Color.argb(0x9E, Color.red(c), Color.green(c), Color.blue(c));
        int mid = Color.argb(0xD2, 12, 12, 12);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, mid, 0xF20A0A0A});
        scrim.setBackground(g);
    }

    boolean isVisible() {
        return root.getVisibility() == View.VISIBLE;
    }

    void open(Track t) {
        bind(t);
        root.setVisibility(View.VISIBLE);
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(200).start();
        snow.start();
    }

    void close() {
        if (!isVisible()) return;
        snow.stop();
        root.animate().alpha(0f).setDuration(160).withEndAction(() -> root.setVisibility(View.GONE)).start();
    }

    void hideNow() {
        snow.stop();
        root.setVisibility(View.GONE);
    }

    /** Активити ушла в фон — останавливаем снег и караоке-тик. */
    void pauseAnim() {
        snow.stop();
    }

    /** Активити вернулась — если текст открыт, снег снова идёт. */
    void resumeAnim() {
        if (isVisible()) snow.start();
    }

    void setPlayIcon(boolean playing) {
        snow.setPlaying(playing);
        if (playingShown == playing) return;
        playingShown = playing;
        play.setImageResource(playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play);
        play.invalidate();
        // на паузе караоке-заливка не должна крутить кадры вхолостую (экономия батареи)
        for (int i = 0; i < lineViews.size(); i++) {
            View v = lineViews.get(i);
            if (v instanceof SyllableLineView) ((SyllableLineView) v).setPlaying(playing);
        }
    }

    void setProgress(long pos, long dur) {
        prog.setProgress(pos, dur);
    }

    /** Привязка трека: если ключ другой — грузим текст и обложку. */
    void bind(Track t) {
        if (t == null) return;
        lastTrack = t;
        String key = (t.id == null || t.id.isEmpty()) ? ("q:" + t.title + "|" + t.artists) : t.id;
        if (key.equals(loadedKey) && key.equals(shownKey)) return;
        title.setText(t.title);
        artist.setText(t.artists);
        source.setText("");
        ArtLoader.load(a, cover, t.art);
        loadBackdrop(t);
        shownKey = key;
        loadLyrics(t, key);
    }

    /** Вызывается при закрытии плеера/смене трека, чтобы текст обновился при следующем открытии. */
    void invalidateTrack() {
        shownKey = "";
    }

    /** У того же трека появилась обложка (например, в режиме пульта её нашли по trackId) — обновляем
     *  мини-обложку в шапке и размытый фон, не перезагружая текст. */
    void refreshArt(Track t) {
        if (t == null) return;
        ArtLoader.load(a, cover, t.art);
        loadBackdrop(t);
    }

    // ------------------------------------------------------------ фон: размытая обложка

    private void loadBackdrop(Track t) {
        String url = (t == null || t.art == null) ? "" : t.art;
        if (url.equals(bgUrl)) return;
        bgUrl = url;
        bgArt.setTag(url);
        if (url.isEmpty()) {
            bgArt.setImageDrawable(null);
            bgArt.setAlpha(0f);
            return;
        }
        final android.content.Context app = a.getApplicationContext();
        BG_POOL.execute(() -> {
            Bitmap b = ArtLoader.getSync(app, url);
            if (b == null) return;
            final Bitmap blurred = blur(b);
            a.runOnUiThread(() -> {
                if (!url.equals(bgArt.getTag())) return;
                bgArt.setImageBitmap(blurred);
                bgArt.setAlpha(0f);
                bgArt.animate().alpha(0.78f).setDuration(350).start();
            });
        });
    }

    /** Сильное размытие: уменьшаем до 24x24, два прохода box-blur, растягиваем обратно с фильтром. */
    private static Bitmap blur(Bitmap src) {
        try {
            final int S = 24, R = 2;
            Bitmap small = Bitmap.createScaledBitmap(src, S, S, true);
            int[] px = new int[S * S];
            int[] tmp = new int[S * S];
            small.getPixels(px, 0, S, 0, 0, S, S);
            for (int pass = 0; pass < 2; pass++) {
                for (int y = 0; y < S; y++) {
                    for (int x = 0; x < S; x++) {
                        int rr = 0, gg = 0, bb = 0, cnt = 0;
                        for (int dy = -R; dy <= R; dy++) {
                            int yy = Math.min(S - 1, Math.max(0, y + dy));
                            for (int dx = -R; dx <= R; dx++) {
                                int xx = Math.min(S - 1, Math.max(0, x + dx));
                                int p = px[yy * S + xx];
                                rr += Color.red(p);
                                gg += Color.green(p);
                                bb += Color.blue(p);
                                cnt++;
                            }
                        }
                        tmp[y * S + x] = Color.rgb(rr / cnt, gg / cnt, bb / cnt);
                    }
                }
                System.arraycopy(tmp, 0, px, 0, px.length);
            }
            small.setPixels(px, 0, S, 0, 0, S, S);
            return Bitmap.createScaledBitmap(small, 720, 720, true);
        } catch (Throwable t) {
            return src;
        }
    }

    // ------------------------------------------------------------ текст

    private void loadLyrics(final Track t, final String key) {
        loadedKey = key;
        loading = true;
        lineViews.clear();
        times = null;
        syl = null;
        activeIdx = -2;
        linesBox.removeAllViews();
        scroll.setVisibility(View.VISIBLE);
        message.setVisibility(View.GONE);
        linesBox.addView(spacerView(topSpacerPx), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, topSpacerPx));
        TextView loadingTv = UiKit.tv(a, "Загружаем текст…", 18f, 0xCCFFFFFF, Fonts.uiRegular());
        loadingTv.setPadding(0, a.dp(10), 0, 0);
        linesBox.addView(loadingTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        linesBox.addView(spacerView(bottomSpacerPx), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bottomSpacerPx));
        scroll.scrollTo(0, 0);
        String lyricToken = (a.webToken != null && !a.webToken.isEmpty()) ? a.webToken : a.authToken;
        LyricsRepository.load(a, lyricToken, t.id, t.artistMain(), t.title, t.album, t.durationMs, r -> {
            if (!key.equals(shownKey)) return;
            loading = false;
            linesBox.removeAllViews();
            lineViews.clear();
            activeIdx = -2;
            syl = null;
            source.setText(r != null && r.source != null ? r.source : "");
            if (r == null || r.lines == null || r.lines.isEmpty()) {
                times = null;
                loadedKey = ""; // разрешаем повторную загрузку, когда вернётся интернет
                linesBox.addView(spacerView(topSpacerPx), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, topSpacerPx));
                linesBox.addView(spacerView(bottomSpacerPx), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bottomSpacerPx));
                boolean online = a.isOnline();
                String msg = !online
                        ? "Нет интернета\nТекст сохраняется автоматически, когда он хотя бы раз загрузился.\n\nНажми, чтобы повторить"
                        : (r != null && r.message != null && !r.message.isEmpty() ? r.message : "Текста нет");
                message.setText(msg);
                message.setVisibility(View.VISIBLE);
                scroll.setVisibility(View.INVISIBLE);
                return;
            }
            message.setVisibility(View.GONE);
            scroll.setVisibility(View.VISIBLE);
            syl = (r.syl != null && !r.syl.isEmpty() && r.syl.size() == r.lines.size()) ? r.syl : null;
            if (syl != null) {
                List<Long> st = new ArrayList<>(syl.size());
                for (SpicyLyricsApi.Line l : syl) st.add(l.startMs);
                times = st;
            } else {
                times = r.isSynced() ? r.times : null;
            }
            linesBox.addView(spacerView(topSpacerPx), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, topSpacerPx));
            for (int i = 0; i < r.lines.size(); i++) {
                String line = r.lines.get(i);
                if (syl != null) {
                    final SpicyLyricsApi.Line sl = syl.get(i);
                    SyllableLineView sv = new SyllableLineView(a);
                    sv.setLine(sl, 26f, Fonts.titleBold(), 9);
                    sv.setPlaying(playingShown);
                    sv.setOnClickListener(v -> a.seekTo(sl.startMs));
                    linesBox.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    lineViews.add(sv);
                } else if (times != null) {
                    KaraokeLine kl = new KaraokeLine(a);
                    kl.setLine(line, 26f, Fonts.titleBold(), 9);
                    kl.setColors(C_WHITE, C_WHITE);
                    kl.setFill(0f);
                    kl.setAlpha(0.45f);
                    final int idx = i;
                    kl.setOnClickListener(v -> {
                        if (times != null && idx < times.size()) a.seekTo(times.get(idx));
                    });
                    linesBox.addView(kl, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    lineViews.add(kl);
                } else {
                    TextView lv = UiKit.tv(a, line.isEmpty() ? " " : line, 24f, C_UNSYNCED, Fonts.titleBold());
                    lv.setLineSpacing(a.dp(4), 1f);
                    lv.setPadding(0, a.dp(9), 0, a.dp(9));
                    linesBox.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    lineViews.add(lv);
                }
            }
            addFooter(r);
            linesBox.addView(spacerView(bottomSpacerPx), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bottomSpacerPx));
            scroll.scrollTo(0, 0);
            if (times != null) {
                applyStates(-1);
                updatePosition(a.currentPositionMs());
            }
        });
    }

    /** Атрибуция (требование ToS Spicy Lyrics) + вход для ключа developer API. */
    private void addFooter(LyricsRepository.Result r) {
        boolean hasKey = !SpicyLyricsApi.getKey(a).isEmpty();
        if (r != null && r.credit != null && !r.credit.isEmpty()) {
            TextView cr = UiKit.tv(a, "", 11.5f, 0x99FFFFFF, Fonts.uiRegular());
            cr.setGravity(Gravity.CENTER);
            cr.setPadding(0, a.dp(22), 0, a.dp(4));
            if (r.creditUploader != null && !r.creditUploader.isEmpty()) {
                // community-синк: «Lyrics from Spicy Lyrics · uploaded by X, made by Y» — каждая ссылка на профиль
                android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder("Lyrics from Spicy Lyrics");
                sb.append(" · uploaded by ");
                appendLink(sb, r.creditUploader, r.creditUploaderUrl);
                if (r.creditMaker != null && !r.creditMaker.isEmpty()) {
                    sb.append(", made by ");
                    appendLink(sb, r.creditMaker, r.creditMakerUrl);
                }
                cr.setText(sb);
                cr.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
                cr.setHighlightColor(0x00000000);
            } else {
                cr.setText(r.credit);
                final String url = r.creditUrl == null ? "" : r.creditUrl;
                if (!url.isEmpty()) cr.setOnClickListener(v -> openUrl(url));
            }
            linesBox.addView(cr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        String keyText;
        int keyColor = 0x80FFFFFF;
        if (hasKey && r != null && r.spicyError != null && !r.spicyError.isEmpty()) {
            keyText = "Spicy Lyrics API: ключ не принят (" + r.spicyError + ") · изменить";
            keyColor = 0xCCFF8A80;
        } else if (hasKey) {
            keyText = "Spicy Lyrics API: ключ задан · изменить";
        } else {
            keyText = "Послоговая синхронизация Spicy Lyrics: ввести ключ";
        }
        TextView key = UiKit.tv(a, keyText, 11.5f, keyColor, Fonts.uiRegular());
        key.setGravity(Gravity.CENTER);
        key.setPadding(0, a.dp(6), 0, a.dp(6));
        key.setOnClickListener(v -> openKeyDialog());
        linesBox.addView(key, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static void appendLink(android.text.SpannableStringBuilder sb, String name, String url) {
        int start = sb.length();
        sb.append(name == null ? "" : name);
        if (url != null && !url.isEmpty()) {
            sb.setSpan(new android.text.style.URLSpan(url), start, sb.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private void openUrl(String url) {
        try {
            a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Throwable ignored) {}
    }

    /** Диалог ввода ключа developer API Spicy Lyrics (ключ хранится только на устройстве). */
    private void openKeyDialog() {
        final EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setText(SpicyLyricsApi.getKey(a));
        et.setHint("sl_sk_…");
        FrameLayout box = new FrameLayout(a);
        box.setPadding(a.dp(22), a.dp(10), a.dp(22), 0);
        box.addView(et, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(a)
                .setTitle("Spicy Lyrics API")
                .setMessage("Секретный ключ developer API (sl_sk_…) из приложения типа Server — ключи выдаются по приглашению: заявка письмом на hi@spicylyrics.org. "
                        + "С ключом текст берётся из базы Spicy Lyrics с послоговой синхронизацией (или Apple Music, если синка сообщества нет). "
                        + "Ключ хранится только на этом устройстве и проверяется запросом к API при сохранении.")
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> saveKeyAndVerify(et.getText().toString()))
                .setNegativeButton("Отмена", null)
                .show();
    }

    /** Сохраняет ключ и проверяет его запросом к API: 401/403 — не сохраняем и говорим почему. */
    private void saveKeyAndVerify(String raw) {
        final String key = raw == null ? "" : raw.trim();
        if (key.isEmpty()) {
            SpicyLyricsApi.setKey(a, "");
            LyricsRepository.clearCache(a);
            reload();
            toast("Ключ удалён — текст снова из Spotify/LRCLIB");
            return;
        }
        final String trackId = (lastTrack != null && lastTrack.id != null && !lastTrack.id.isEmpty())
                ? lastTrack.id : "1QV6tiMFM6fSOKOGLMHYYg";   // пример из документации API — для проверки ключа
        toast("Проверяем ключ…");
        new Thread(() -> {
            final SpicyLyricsApi.Result res = SpicyLyricsApi.fetch(key, trackId);
            a.runOnUiThread(() -> {
                if (!isVisible()) return;
                boolean rejected = res.status == 401 || res.status == 403;
                if (rejected) {
                    String why = res.error == null || res.error.isEmpty() ? ("http_" + res.status) : res.error;
                    String msg = res.errorMessage == null || res.errorMessage.isEmpty() ? "" : (" — " + res.errorMessage);
                    toast("Ключ не принят: " + why + " (" + res.status + ")" + msg);
                    return;
                }
                SpicyLyricsApi.setKey(a, key);
                LyricsRepository.clearCache(a);
                reload();
                if (res.ok()) {
                    String who = "apple_music".equals(res.source) ? "Apple Music"
                            : ("spotify".equals(res.source) ? "Spotify"
                            : ("spicy_lyrics".equals(res.source) ? "Spicy Lyrics" : "Spicy Lyrics API"));
                    toast("Ключ принят: " + who + " · " + res.type + ", строк: " + res.lines.size());
                } else if (res.status == 429) {
                    toast("Ключ сохранён, но лимит запросов исчерпан (" + res.error + ") — попробует позже");
                } else if (res.status == 0) {
                    toast("Нет связи с API — ключ сохранён без проверки");
                } else {
                    toast("Ключ сохранён (проверка: " + res.error + ")");
                }
            });
        }, "spicy-key-check").start();
    }

    private void toast(String s) {
        try { android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_LONG).show(); } catch (Throwable ignored) {}
    }

    private void reload() {
        Track t = lastTrack;
        if (t == null) return;
        String key = (t.id == null || t.id.isEmpty()) ? ("q:" + t.title + "|" + t.artists) : t.id;
        shownKey = key;
        loadLyrics(t, key);
    }

    private View spacerView(int h) {
        View v = new View(a);
        v.setMinimumHeight(h);
        return v;
    }

    /** Подсветка/заливка активной строки по позиции (мс). Вызывается часто (караоке-тик). */
    void updatePosition(long posMs) {
        if (times == null || lineViews.isEmpty() || loading) return;
        long p = posMs + 120;
        int idx = -1;
        for (int i = 0; i < times.size(); i++) {
            if (times.get(i) <= p) idx = i; else break;
        }
        if (idx != activeIdx) {
            int old = activeIdx;
            activeIdx = idx;
            applyStates(idx);
            if (old >= 0 && old < lineViews.size() && old != idx) {
                View ov = lineViews.get(old);
                if (ov instanceof KaraokeLine) ((KaraokeLine) ov).setFill(1f);
            }
            if (idx >= 0) scrollToLine(idx);
        }
        if (idx >= 0 && idx < lineViews.size()) {
            View v = lineViews.get(idx);
            if (v instanceof SyllableLineView) {
                ((SyllableLineView) v).setPosition(posMs);
            } else if (v instanceof KaraokeLine) {
                long start = times.get(idx);
                long end = (idx + 1 < times.size()) ? times.get(idx + 1) : start + 5000;
                float f = end > start ? (posMs - start) / (float) (end - start) : 1f;
                ((KaraokeLine) v).setFill(f);
            }
        }
    }

    /** Состояния строк как в Bloom-рендере Spicy Lyrics: текущая — белая заливка с блюмом (alpha 1),
     *  пропетые — 0.35 (--Vocal-Sung-opacity), будущие — 0.45 (--Vocal-NotSung-opacity). */
    private void applyStates(int idx) {
        int n = lineViews.size();
        for (int i = 0; i < n; i++) {
            View v = lineViews.get(i);
            if (v instanceof SyllableLineView) {
                // тона (0.18 / 0.94) и переходы рисует сам SyllableLineView — как в Mixed.css
                ((SyllableLineView) v).setCurrent(i == idx);
            } else if (v instanceof KaraokeLine) {
                KaraokeLine kl = (KaraokeLine) v;
                if (i == idx) {
                    kl.setColors(C_WHITE, C_WHITE);
                    kl.setActive(true);
                    kl.setAlpha(1f);
                } else if (i < idx) {
                    kl.setActive(false);
                    kl.setColors(C_WHITE, C_WHITE);
                    kl.setFill(1f);
                    kl.setAlpha(0.35f);
                } else {
                    kl.setActive(false);
                    kl.setColors(C_WHITE, C_WHITE);
                    kl.setFill(0f);
                    kl.setAlpha(0.45f);
                }
            }
        }
    }

    private void scrollToLine(int idx) {
        if (idx < 0 || idx >= lineViews.size()) return;
        final View tv = lineViews.get(idx);
        scroll.post(() -> {
            int y = tv.getTop() + tv.getHeight() / 2 - Math.round(scroll.getHeight() * 0.36f);
            scroll.smoothScrollTo(0, Math.max(0, y));
        });
    }
}
