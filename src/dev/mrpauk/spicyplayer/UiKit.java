package dev.mrpauk.spicyplayer;

import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Общие визуальные примитивы нового UI (Encore-стиль: тёмный фон, карточки #242424, зелёный #1ED760). */
final class UiKit {
    static int BG = 0xFF121212;
    static int CARD = 0xFF242424;
    static int ELEV = 0xFF1F1F1F;
    static int TEXT = 0xFFFFFFFF;
    static int SUB = 0xFFB3B3B3;
    static int GREEN = 0xFF1ED760;
    static int BLACK = 0xFF000000;
    static int ACCENT_TEXT = 0xFF000000;
    static final int WHITE8 = 0x14FFFFFF;
    static final int WHITE12 = 0x1FFFFFFF;
    static final int WHITE20 = 0x33FFFFFF;
    static final int AMBER = 0xFFE8C56A;
    static final int RED = 0xFFFF6B6B;
    static final int ART_PLACEHOLDER = 0xFF333333;
    static final int HINT = 0xFF8A8A8A;

    private UiKit() {}

    static int dp(MainActivity a, float v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    static TextView tv(MainActivity a, String s, float sizeSp, int color, Typeface tf) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    static ImageView icon(MainActivity a, int res, int tint, float sizeDp) {
        ImageView iv = new ImageView(a);
        iv.setImageResource(res);
        iv.setColorFilter(tint);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(a, sizeDp), dp(a, sizeDp)));
        return iv;
    }

    /** Кликабельная иконка с увеличенной зоной нажатия (сама иконка сохраняет размер sizeDp). */
    static ImageView tapIcon(MainActivity a, int res, int tint, float sizeDp, View.OnClickListener click) {
        int pad = dp(a, 8);
        int box = dp(a, sizeDp) + pad * 2;
        ImageView iv = icon(a, res, tint, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(box, box));
        iv.setClickable(true);
        iv.setPadding(pad, pad, pad, pad);
        iv.setOnClickListener(click);
        return iv;
    }

    static View spacer(MainActivity a, int hDp) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, hDp)));
        return v;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    static LinearLayout.LayoutParams weights(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    static int dp(float v) {
        return Math.round(v * android.content.res.Resources.getSystem().getDisplayMetrics().density);
    }

    static GradientDrawable gd(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    /** Скруглённый фон (радиус в dp, без привязки к Activity). */
    static GradientDrawable gd(android.content.Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Math.round(radiusDp * c.getResources().getDisplayMetrics().density));
        return g;
    }

    static GradientDrawable vertical(int top, int bottom) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
    }

    static GradientDrawable horizontal(int left, int right) {
        return new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{left, right});
    }

    static GradientDrawable circle(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    static GradientDrawable ring(int strokeColor, int fill, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        g.setStroke(dp(strokeDp), strokeColor);
        return g;
    }

    static void round(MainActivity a, View v, final float radiusDp) {
        final int r = dp(a, radiusDp);
        v.setClipToOutline(true);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
    }

    static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    /** «3 ч 18 мин» / «12 мин» / «48 с». */
    static String fmtLong(long ms) {
        long totalSec = Math.max(0, ms / 1000);
        long h = totalSec / 3600, m = (totalSec % 3600) / 60, s = totalSec % 60;
        if (h > 0) return h + " ч " + m + " мин";
        if (m > 0) return m + " мин";
        return s + " с";
    }

    static String plural(long n, String one, String few, String many) {
        long abs = Math.abs(n);
        int m100 = (int) (abs % 100), m10 = (int) (abs % 10);
        if (m100 >= 11 && m100 <= 14) return many;
        if (m10 == 1) return one;
        if (m10 >= 2 && m10 <= 4) return few;
        return many;
    }

    static String tracksWord(long n) {
        return plural(n, "трек", "трека", "треков");
    }

    static String listenersWord(long n) {
        return plural(n, "слушатель", "слушателя", "слушателей");
    }

    static String followersWord(long n) {
        return plural(n, "подписчик", "подписчика", "подписчиков");
    }

    /** 859471 → «859 471» (неразрывный пробел, чтобы число не рвалось по строкам). */
    static String fmtNum(long n) {
        String s = String.valueOf(n);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) sb.append('\u00A0');
            sb.append(s.charAt(i));
        }
        return sb.toString();
    }

    /** 1620000 → «1.6 млн», 860400 → «860 тыс.». */
    static String fmtCompact(long n) {
        if (n >= 1_000_000) return String.format(java.util.Locale.US, "%.1f млн", n / 1_000_000.0);
        if (n >= 1000) return (n / 1000) + " тыс.";
        return String.valueOf(n);
    }

    /** Честная подпись для карточки исполнителя (без вводящих в заблуждение «1 трек»). */
    static String artistSub(SpotifyApi.ArtistOverview ov, boolean compact) {
        if (ov != null) {
            if (ov.monthlyListeners > 0) {
                if (compact) return fmtCompact(ov.monthlyListeners);
                return ov.monthlyListeners >= 1000
                        ? (fmtCompact(ov.monthlyListeners) + " слушателей")
                        : (ov.monthlyListeners + " " + listenersWord(ov.monthlyListeners));
            }
            if (ov.followers > 0) {
                if (compact) return fmtCompact(ov.followers);
                return ov.followers >= 1000
                        ? (fmtCompact(ov.followers) + " подписчиков")
                        : (ov.followers + " " + followersWord(ov.followers));
            }
        }
        return "Исполнитель";
    }

    static long totalMs(List<Track> list) {
        long t = 0;
        if (list != null) for (Track x : list) if (x != null && x.durationMs > 0) t += x.durationMs;
        return t;
    }

    static int blend(int c1, int c2, float f) {
        return Color.rgb(
                Math.round(Color.red(c1) * (1 - f) + Color.red(c2) * f),
                Math.round(Color.green(c1) * (1 - f) + Color.green(c2) * f),
                Math.round(Color.blue(c1) * (1 - f) + Color.blue(c2) * f));
    }

    static TextView chip(MainActivity a, String label, boolean active, float sp) {
        TextView t = tv(a, label, sp, active ? ACCENT_TEXT : TEXT, active ? Fonts.uiBold() : Fonts.uiRegular());
        t.setBackground(gd(a, active ? GREEN : CARD, ThemeEngine.current().chipRadiusDp));
        t.setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 8));
        t.setSingleLine(true);
        t.setClickable(true);
        return t;
    }

    static void styleChip(TextView chip, boolean active) {
        chip.setTextColor(active ? ACCENT_TEXT : TEXT);
        chip.setTypeface(active ? Fonts.uiBold() : Fonts.uiRegular());
        chip.setBackground(gd(chip.getContext(), active ? GREEN : CARD, ThemeEngine.current().chipRadiusDp));
    }

    /** Заголовок секции: слева крупный текст, справа (опционально) ссылка «Показать все». */
    static LinearLayout sectionHeader(MainActivity a, String title, String action, Runnable onAction) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = tv(a, title, 21f, TEXT, Fonts.titleBold());
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null && !action.isEmpty()) {
            TextView more = tv(a, action, 12.5f, SUB, Fonts.uiBold());
            more.setPadding(dp(a, 10), dp(a, 6), 0, dp(a, 6));
            more.setClickable(true);
            if (onAction != null) more.setOnClickListener(v -> onAction.run());
            row.addView(more);
        }
        return row;
    }

    static TextView bigSectionTitle(MainActivity a, String title) {
        TextView t = tv(a, title, 22f, TEXT, Fonts.titleBold());
        t.setPadding(0, 0, 0, dp(a, 10));
        return t;
    }

    /** Карточка-картинка с обложкой; клик — открыть/включить. */
    static LinearLayout coverCard(MainActivity a, String artUrl, String title, String sub, float widthDp,
                                  View.OnClickListener click) {
        return coverCard(a, artUrl, title, sub, widthDp, false, click);
    }

    static LinearLayout coverCard(MainActivity a, String artUrl, String title, String sub, float widthDp,
                                  boolean roundArt, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setOnClickListener(click);
        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(ART_PLACEHOLDER);
        round(a, art, roundArt ? widthDp / 2f : Math.min(ThemeEngine.current().coverRadiusDp, 12f));
        card.addView(art, new LinearLayout.LayoutParams(dp(a, widthDp), dp(a, widthDp)));
        ArtLoader.load(a, art, artUrl);
        TextView t = tv(a, title, 14f, TEXT, Fonts.uiBold());
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(roundArt ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        t.setPadding(0, dp(a, 8), 0, 0);
        card.addView(t, new LinearLayout.LayoutParams(dp(a, widthDp), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView s = tv(a, sub == null ? "" : sub, 12.5f, SUB, Fonts.uiRegular());
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setGravity(roundArt ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        s.setPadding(0, dp(a, 3), 0, 0);
        card.addView(s, new LinearLayout.LayoutParams(dp(a, widthDp), ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    /**
     * Строка трека: [номер] обложка | название / артист(·альбом) / статус загрузки | иконка статуса + длительность.
     * Binder кладётся в sink и перекрашивает строку при изменении состояния синхронизации/проигрывания.
     */
    static View trackRow(final MainActivity a, final Track t, String num, final boolean showAlbum,
                         final List<Runnable> sink, View.OnClickListener click, View.OnLongClickListener longClick) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(a, 5), 0, dp(a, 5));
        row.setClickable(true);
        row.setBackgroundColor(Color.TRANSPARENT);
        row.setOnClickListener(click);
        if (longClick != null) row.setOnLongClickListener(longClick);

        if (num != null) {
            TextView n = tv(a, num, 13f, SUB, Fonts.uiRegular());
            n.setGravity(Gravity.CENTER);
            row.addView(n, new LinearLayout.LayoutParams(dp(a, 26), ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(ART_PLACEHOLDER);
        round(a, art, Math.min(ThemeEngine.current().coverRadiusDp, 8f));
        row.addView(art, new LinearLayout.LayoutParams(dp(a, 46), dp(a, 46)));
        ArtLoader.load(a, art, t.art);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(a, 12), 0, dp(a, 6), 0);
        final TextView title = tv(a, t.title, 15.5f, TEXT, Fonts.uiRegular());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        String sub = t.artists == null ? "" : t.artists;
        if (showAlbum && t.album != null && !t.album.isEmpty()) sub = sub + " · " + t.album;
        final TextView artist = tv(a, sub, 13f, SUB, Fonts.uiRegular());
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        // тап по имени исполнителя открывает его профиль (остальная часть строки — воспроизведение)
        if (t.artists != null && !t.artists.isEmpty()) {
            artist.setClickable(true);
            artist.setOnClickListener(v -> a.openArtistForTrack(t));
        }
        final TextView status = tv(a, "", 11.5f, SUB, Fonts.uiRegular());
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(0, dp(a, 3), 0, 0);
        col.addView(title);
        col.addView(artist, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(a, 2), 0, 0));
        col.addView(status);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final ImageView stIcon = icon(a, R.drawable.sp_ic_check_circle, GREEN, 16);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(a, 16), dp(a, 16));
        ilp.setMargins(0, 0, dp(a, 6), 0);
        stIcon.setLayoutParams(ilp);
        row.addView(stIcon);

        final TextView dur = tv(a, fmt(t.durationMs), 12f, SUB, Fonts.uiRegular());
        dur.setGravity(Gravity.END);
        row.addView(dur, new LinearLayout.LayoutParams(dp(a, 40), ViewGroup.LayoutParams.WRAP_CONTENT));

        final int[] lastState = {-999, -999};
        Runnable binder = () -> {
            SyncStatus.State st = a.syncState;
            boolean local = LocalLibrary.has(a, t.id);
            int code = local ? SyncStatus.ST_LOCAL : SyncStatus.codeFor(a, t, st);
            if (code != lastState[0]) {
                lastState[0] = code;
                if (code == SyncStatus.ST_LOCAL) {
                    status.setVisibility(View.GONE);
                    stIcon.setVisibility(View.VISIBLE);
                    stIcon.setImageResource(R.drawable.sp_ic_check_circle);
                    stIcon.setColorFilter(GREEN);
                } else if (code == SyncStatus.ST_DOWNLOADING) {
                    status.setVisibility(View.VISIBLE);
                    status.setText(SyncStatus.trialText(a, t, st));
                    status.setTextColor(GREEN);
                    stIcon.setVisibility(View.VISIBLE);
                    stIcon.setImageResource(R.drawable.sp_ic_download);
                    stIcon.setColorFilter(GREEN);
                } else if (code == SyncStatus.ST_QUEUED) {
                    status.setVisibility(View.VISIBLE);
                    status.setText("В очереди");
                    status.setTextColor(SUB);
                    stIcon.setVisibility(View.VISIBLE);
                    stIcon.setImageResource(R.drawable.sp_ic_download);
                    stIcon.setColorFilter(SUB);
                } else if (code == SyncStatus.ST_FAILED) {
                    status.setVisibility(View.VISIBLE);
                    status.setText("Не скачался");
                    status.setTextColor(RED);
                    stIcon.setVisibility(View.GONE);
                } else {
                    status.setVisibility(View.GONE);
                    stIcon.setVisibility(View.GONE);
                }
            } else if (code == SyncStatus.ST_DOWNLOADING) {
                status.setText(SyncStatus.trialText(a, t, st));
            }
            PlayerService s = PlayerService.instance;
            boolean playingNow = s != null && s.track != null && t.id != null && t.id.equals(s.track.id);
            int want = playingNow ? 1 : 0;
            if (want != lastState[1]) {
                lastState[1] = want;
                title.setTextColor(playingNow ? GREEN : TEXT);
            }
        };
        if (sink != null) {
            sink.add(binder);
            binder.run();
        }
        return row;
    }
}
