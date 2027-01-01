package dev.mrpauk.spicyplayer;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Полноэкранный «Сейчас играет»: обложка, статус загрузки полного трека, прогресс, управление, очередь, текст. */
final class PlayerOverlay {

    private final MainActivity a;
    final FrameLayout root;
    private LinearLayout col;
    private View bg;
    private ImageView fullBleedBg;
    private VinylDiscView vinylDisc;
    private ImageView close, art, heart, play, shuffle, prev, next, repeat, mic, statusIcon, nextArt, dlIcon;
    private TextView title, artist, pos, dur, source, statusText, statusDetail, statusPct, nextTitle, nextArtist, dlLabel;
    private ProgressView progress;
    private ProgressBar statusBar;
    private LinearLayout nextRow, openRow, dlBtn;
    private LinearLayout statusCard;
    private View queueScrim;
    private LinearLayout queueSheet, queueListBox;
    private ScrollView queueScroll;
    private TextView queueTitleTv;
    private boolean queueOpen = false;
    private final List<Runnable> queueBinders = new ArrayList<>();
    private String shownKey = "";
    private final int coverPx;

    PlayerOverlay(MainActivity a) {
        this.a = a;
        root = new FrameLayout(a);
        root.setClickable(true);
        bg = new View(a);
        bg.setBackgroundColor(UiKit.BG);
        root.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // В режиме Full-Bleed обложка заполняет весь экран плеера на фоне с затемнением снизу
        fullBleedBg = new ImageView(a);
        fullBleedBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        boolean isFullBleed = "fullbleed".equals(ThemeEngine.current().playerStyle);
        fullBleedBg.setVisibility(isFullBleed ? View.VISIBLE : View.GONE);
        root.addView(fullBleedBg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (isFullBleed) {
            View scrim = new View(a);
            scrim.setBackground(new GradientDrawable3(0x99000000, 0xBB000000, 0xF5000000));
            root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        int swDp = Math.round(a.getResources().getDisplayMetrics().widthPixels / a.getResources().getDisplayMetrics().density);
        coverPx = a.dp(Math.max(180, Math.min(swDp - 64, 300)));

        col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(a.dp(18), a.getTopInset() + a.dp(4), a.dp(18), a.dp(8));

        // ---- верхняя панель
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        close = UiKit.tapIcon(a, R.drawable.encore_icon_chevron_down, Color.WHITE, 26, v -> a.hidePlayer());
        top.addView(close);
        LinearLayout topMid = new LinearLayout(a);
        topMid.setOrientation(LinearLayout.VERTICAL);
        topMid.setGravity(Gravity.CENTER_HORIZONTAL);
        topMid.setPadding(a.dp(4), 0, a.dp(4), 0);
        TextView nowT = UiKit.tv(a, "СЕЙЧАС ИГРАЕТ", 10.5f, Color.WHITE, Fonts.uiBold());
        nowT.setLetterSpacing(0.12f);
        source = UiKit.tv(a, "", 11.5f, UiKit.SUB, Fonts.uiRegular());
        source.setSingleLine(true);
        source.setEllipsize(TextUtils.TruncateAt.END);
        source.setPadding(0, a.dp(3), 0, 0);
        topMid.addView(nowT);
        topMid.addView(source);
        top.addView(topMid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // «Играть на ПК»: отправить текущий трек и позицию в Spotify на компьютере (Spicetify-расширение)
        ImageView pc = UiKit.tapIcon(a, R.drawable.encore_icon_devices, Color.WHITE, 22, v -> a.sendToPc());
        top.addView(pc);
        mic = UiKit.tapIcon(a, R.drawable.encore_icon_mic, Color.WHITE, 22, v -> a.openLyricsFromPlayer());
        top.addView(mic);
        col.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        attachDownDismiss(top);

        // ---- обложка (обычная / виниловая пластинка с обложкой-яблоком по центру / скрыта в fullbleed)
        FrameLayout artWrap = new FrameLayout(a);
        artWrap.setClipChildren(false);
        artWrap.setClipToPadding(false);
        String pStyle = ThemeEngine.current().playerStyle;
        art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        art.setElevation(a.dp(14));
        if ("vinyl".equals(pStyle)) {
            vinylDisc = new VinylDiscView(a, coverPx);
            artWrap.addView(vinylDisc, new FrameLayout.LayoutParams(coverPx, coverPx, Gravity.CENTER));
            art.setVisibility(View.GONE);
        } else {
            UiKit.round(a, art, ThemeEngine.current().coverRadiusDp);
            artWrap.addView(art, new FrameLayout.LayoutParams(coverPx, coverPx, Gravity.CENTER));
        }
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverPx);
        alp.setMargins(0, a.dp(8), 0, a.dp(8));
        if ("fullbleed".equals(pStyle)) {
            artWrap.setVisibility(View.GONE);
            col.addView(artWrap, alp);
            col.addView(new View(a), new LinearLayout.LayoutParams(1, 0, 1f));
        } else {
            col.addView(new View(a), new LinearLayout.LayoutParams(1, 0, 0.45f));
            col.addView(artWrap, alp);
            col.addView(new View(a), new LinearLayout.LayoutParams(1, 0, 0.55f));
        }
        attachArtGestures(artWrap);

        // ---- название / артист / лайк
        LinearLayout titleRow = new LinearLayout(a);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(a);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        title = UiKit.tv(a, "", 22f, Color.WHITE, Fonts.titleBold());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        // строка исполнителя кликабельна: открывает профиль артиста («Нервы ›»)
        LinearLayout artistRow = new LinearLayout(a);
        artistRow.setOrientation(LinearLayout.HORIZONTAL);
        artistRow.setGravity(Gravity.CENTER_VERTICAL);
        artistRow.setClickable(true);
        artistRow.setOnClickListener(v -> a.openArtistFromPlayer());
        artist = UiKit.tv(a, "", 15f, UiKit.SUB, Fonts.uiRegular());
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        artistRow.addView(artist, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ImageView artistChevron = UiKit.icon(a, R.drawable.encore_icon_chevron_right, UiKit.SUB, 14);
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
        aclp.setMargins(a.dp(3), a.dp(1), 0, 0);
        artistRow.addView(artistChevron, aclp);
        titleCol.addView(title);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.setMargins(0, a.dp(4), 0, 0);
        titleCol.addView(artistRow, arlp);
        titleRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heart = UiKit.tapIcon(a, R.drawable.encore_icon_heart, Color.WHITE, 22, v -> a.toggleLikeFromUi());
        titleRow.addView(heart);
        col.addView(titleRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- карточка пробной версии (текст + прогресс-бар загрузки)
        statusCard = new LinearLayout(a);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(UiKit.gd(a, UiKit.WHITE8, ThemeEngine.current().cardRadiusDp));
        statusCard.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sclp.setMargins(0, a.dp(10), 0, 0);
        col.addView(statusCard, sclp);

        LinearLayout srow = new LinearLayout(a);
        srow.setOrientation(LinearLayout.HORIZONTAL);
        srow.setGravity(Gravity.CENTER_VERTICAL);
        statusIcon = new ImageView(a);
        statusIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        srow.addView(statusIcon, new LinearLayout.LayoutParams(a.dp(20), a.dp(20)));
        LinearLayout scol = new LinearLayout(a);
        scol.setOrientation(LinearLayout.VERTICAL);
        scol.setPadding(a.dp(10), 0, a.dp(8), 0);
        statusText = UiKit.tv(a, "", 13f, Color.WHITE, Fonts.uiBold());
        statusText.setMaxLines(2);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        statusDetail = UiKit.tv(a, "", 11.5f, UiKit.SUB, Fonts.uiRegular());
        statusDetail.setSingleLine(true);
        statusDetail.setEllipsize(TextUtils.TruncateAt.END);
        statusDetail.setPadding(0, a.dp(3), 0, 0);
        scol.addView(statusText);
        scol.addView(statusDetail);
        srow.addView(scol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusPct = UiKit.tv(a, "", 14f, UiKit.GREEN, Fonts.uiBold());
        srow.addView(statusPct);
        statusCard.addView(srow);

        statusBar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        statusBar.setMax(100);
        statusBar.setProgressTintList(ColorStateList.valueOf(UiKit.GREEN));
        statusBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FFFFFF));
        statusBar.setIndeterminateTintList(ColorStateList.valueOf(UiKit.GREEN));
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(4));
        sbp.setMargins(0, a.dp(8), 0, 0);
        statusCard.addView(statusBar, sbp);

        // ---- прогресс воспроизведения
        progress = new ProgressView(a);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(32));
        plp.setMargins(0, a.dp(4), 0, 0);
        col.addView(progress, plp);
        progress.setListener(new ProgressView.Listener() {
            @Override public void onSeek(long posMs) {
                a.scrubbing = false;
                a.seekTo(posMs);
            }
            @Override public void onScrub(long posMs, boolean active) {
                a.scrubbing = active;
                if (active) pos.setText(UiKit.fmt(posMs));
            }
        });

        LinearLayout timeRow = new LinearLayout(a);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        pos = UiKit.tv(a, "0:00", 11.5f, UiKit.SUB, Fonts.uiRegular());
        dur = UiKit.tv(a, "0:00", 11.5f, UiKit.SUB, Fonts.uiRegular());
        timeRow.addView(pos);
        View tw = new View(a);
        timeRow.addView(tw, new LinearLayout.LayoutParams(0, 1, 1f));
        timeRow.addView(dur);
        col.addView(timeRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- управление
        LinearLayout controls = new LinearLayout(a);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, a.dp(6), 0, a.dp(6));
        col.addView(controls, clp);

        shuffle = UiKit.icon(a, R.drawable.encore_icon_shuffle, UiKit.SUB, 24);
        shuffle.setOnClickListener(v -> a.toggleShuffle());
        controls.addView(wrapCenter(shuffle));

        prev = UiKit.icon(a, R.drawable.encore_icon_skip_back, Color.WHITE, 32);
        prev.setOnClickListener(v -> a.prevTrack());
        controls.addView(wrapCenter(prev));

        FrameLayout playSlot = new FrameLayout(a);
        FrameLayout playWrap = new FrameLayout(a);
        playWrap.setBackground(UiKit.circle(Color.WHITE));
        play = new ImageView(a);
        play.setImageResource(R.drawable.encore_icon_play);
        play.setColorFilter(UiKit.BLACK);
        playWrap.addView(play, new FrameLayout.LayoutParams(a.dp(26), a.dp(26), Gravity.CENTER));
        playSlot.addView(playWrap, new FrameLayout.LayoutParams(a.dp(54), a.dp(54), Gravity.CENTER));
        playSlot.setClickable(true);
        playSlot.setOnClickListener(v -> a.togglePlayback());
        controls.addView(playSlot, new LinearLayout.LayoutParams(0, a.dp(58), 1f));

        next = UiKit.icon(a, R.drawable.encore_icon_skip_next, Color.WHITE, 32);
        next.setOnClickListener(v -> a.nextTrack());
        controls.addView(wrapCenter(next));

        repeat = UiKit.icon(a, R.drawable.encore_icon_repeat, UiKit.SUB, 24);
        repeat.setOnClickListener(v -> a.cycleRepeat());
        controls.addView(wrapCenter(repeat));

        // ---- «Далее в очереди»
        nextRow = new LinearLayout(a);
        nextRow.setOrientation(LinearLayout.VERTICAL);
        nextRow.setBackground(UiKit.gd(a, UiKit.WHITE8, ThemeEngine.current().cardRadiusDp));
        nextRow.setPadding(a.dp(10), a.dp(7), a.dp(10), a.dp(7));
        nextRow.setClickable(true);
        nextRow.setOnClickListener(v -> showQueue());
        attachNextRowSwipeUp(nextRow);
        TextView nqLabel = UiKit.tv(a, "ДАЛЕЕ В ОЧЕРЕДИ", 10f, UiKit.SUB, Fonts.uiBold());
        nqLabel.setLetterSpacing(0.08f);
        nextRow.addView(nqLabel);
        LinearLayout nqRow = new LinearLayout(a);
        nqRow.setOrientation(LinearLayout.HORIZONTAL);
        nqRow.setGravity(Gravity.CENTER_VERTICAL);
        nqRow.setPadding(0, a.dp(5), 0, 0);
        nextArt = new ImageView(a);
        nextArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        nextArt.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        UiKit.round(a, nextArt, 4f);
        nqRow.addView(nextArt, new LinearLayout.LayoutParams(a.dp(36), a.dp(36)));
        LinearLayout nqCol = new LinearLayout(a);
        nqCol.setOrientation(LinearLayout.VERTICAL);
        nqCol.setPadding(a.dp(10), 0, a.dp(6), 0);
        nextTitle = UiKit.tv(a, "", 13.5f, UiKit.TEXT, Fonts.uiBold());
        nextTitle.setSingleLine(true);
        nextTitle.setEllipsize(TextUtils.TruncateAt.END);
        nextArtist = UiKit.tv(a, "", 11.5f, UiKit.SUB, Fonts.uiRegular());
        nextArtist.setSingleLine(true);
        nextArtist.setEllipsize(TextUtils.TruncateAt.END);
        nqCol.addView(nextTitle);
        nqCol.addView(nextArtist);
        nqRow.addView(nqCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nqRow.addView(UiKit.icon(a, R.drawable.encore_icon_queue, UiKit.SUB, 18));
        nextRow.addView(nqRow);
        LinearLayout.LayoutParams nrlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nrlp.setMargins(0, 0, 0, a.dp(8));
        col.addView(nextRow, nrlp);

        // ---- нижние кнопки: + В плейлист | Скачать | Текст песни (никаких пробников и «Слушать в Spotify»)
        LinearLayout bottomRow = new LinearLayout(a);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER);

        float btnRad = ThemeEngine.current().chipRadiusDp;
        LinearLayout addPlBtn = new LinearLayout(a);
        addPlBtn.setOrientation(LinearLayout.HORIZONTAL);
        addPlBtn.setGravity(Gravity.CENTER_VERTICAL);
        addPlBtn.setBackground(UiKit.gd(a, UiKit.WHITE12, btnRad));
        addPlBtn.setPadding(a.dp(12), a.dp(9), a.dp(14), a.dp(9));
        addPlBtn.setClickable(true);
        addPlBtn.setOnClickListener(v -> a.openAddToPlaylistDialog(a.currentTrack()));
        addPlBtn.addView(UiKit.icon(a, R.drawable.encore_icon_plus, Color.WHITE, 16));
        TextView at = UiKit.tv(a, "В плейлист", 12.5f, Color.WHITE, Fonts.uiBold());
        at.setPadding(a.dp(5), 0, 0, 0);
        addPlBtn.addView(at);
        LinearLayout.LayoutParams aplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aplp.setMargins(0, 0, a.dp(8), 0);
        bottomRow.addView(addPlBtn, aplp);

        dlBtn = new LinearLayout(a);
        dlBtn.setOrientation(LinearLayout.HORIZONTAL);
        dlBtn.setGravity(Gravity.CENTER_VERTICAL);
        dlBtn.setBackground(UiKit.gd(a, UiKit.WHITE12, btnRad));
        dlBtn.setPadding(a.dp(12), a.dp(9), a.dp(14), a.dp(9));
        dlBtn.setClickable(true);
        dlBtn.setOnClickListener(v -> a.downloadOrExportCurrentTrack());
        dlIcon = UiKit.icon(a, R.drawable.sp_ic_download, Color.WHITE, 16);
        dlBtn.addView(dlIcon);
        dlLabel = UiKit.tv(a, "Скачать", 12.5f, Color.WHITE, Fonts.uiBold());
        dlLabel.setPadding(a.dp(5), 0, 0, 0);
        dlBtn.addView(dlLabel);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, 0, a.dp(8), 0);
        bottomRow.addView(dlBtn, dlp);

        LinearLayout lyricsBtn = new LinearLayout(a);
        lyricsBtn.setOrientation(LinearLayout.HORIZONTAL);
        lyricsBtn.setGravity(Gravity.CENTER_VERTICAL);
        lyricsBtn.setBackground(UiKit.gd(a, UiKit.WHITE12, btnRad));
        lyricsBtn.setPadding(a.dp(12), a.dp(9), a.dp(14), a.dp(9));
        lyricsBtn.setClickable(true);
        lyricsBtn.setOnClickListener(v -> a.openLyricsFromPlayer());
        lyricsBtn.addView(UiKit.icon(a, R.drawable.encore_icon_mic, Color.WHITE, 16));
        TextView lt = UiKit.tv(a, "Текст", 12.5f, Color.WHITE, Fonts.uiBold());
        lt.setPadding(a.dp(5), 0, 0, 0);
        lyricsBtn.addView(lt);
        bottomRow.addView(lyricsBtn);

        openRow = new LinearLayout(a);
        openRow.setVisibility(View.GONE);
        bottomRow.addView(openRow);

        col.addView(bottomRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buildQueueSheet();
    }

    private void buildQueueSheet() {
        queueScrim = new View(a);
        queueScrim.setBackgroundColor(0x99000000);
        queueScrim.setAlpha(0f);
        queueScrim.setVisibility(View.GONE);
        queueScrim.setClickable(true);
        queueScrim.setOnClickListener(v -> hideQueue());
        root.addView(queueScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        queueSheet = new LinearLayout(a);
        queueSheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(UiKit.ELEV);
        float r = a.dp(22);
        sheetBg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        queueSheet.setBackground(sheetBg);
        queueSheet.setElevation(a.dp(20));
        queueSheet.setVisibility(View.GONE);
        queueSheet.setClickable(true);

        // Шапка шторки с полоской-ручкой (свайп вниз закрывает)
        LinearLayout handleWrap = new LinearLayout(a);
        handleWrap.setOrientation(LinearLayout.VERTICAL);
        handleWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        handleWrap.setPadding(a.dp(16), a.dp(10), a.dp(12), a.dp(8));

        View handle = new View(a);
        handle.setBackground(UiKit.gd(a, 0x55FFFFFF, 3f));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(a.dp(40), a.dp(4));
        hlp.setMargins(0, 0, 0, a.dp(10));
        handleWrap.addView(handle, hlp);

        LinearLayout qHeader = new LinearLayout(a);
        qHeader.setOrientation(LinearLayout.HORIZONTAL);
        qHeader.setGravity(Gravity.CENTER_VERTICAL);
        queueTitleTv = UiKit.tv(a, "Очередь", 18f, UiKit.TEXT, Fonts.titleBold());
        qHeader.addView(queueTitleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        qHeader.addView(UiKit.tapIcon(a, R.drawable.encore_icon_x, UiKit.SUB, 20, v -> hideQueue()));
        handleWrap.addView(qHeader, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        attachQueueDismissGesture(handleWrap);
        queueSheet.addView(handleWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View div = new View(a);
        div.setBackgroundColor(0x1FFFFFFF);
        queueSheet.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(1)));

        queueScroll = new ScrollView(a);
        queueScroll.setVerticalScrollBarEnabled(false);
        queueListBox = new LinearLayout(a);
        queueListBox.setOrientation(LinearLayout.VERTICAL);
        queueListBox.setPadding(a.dp(4), a.dp(4), a.dp(4), a.getBottomInset() + a.dp(20));
        queueScroll.addView(queueListBox);
        queueSheet.addView(queueScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int sheetH = Math.round(a.getResources().getDisplayMetrics().heightPixels * 0.72f);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sheetH, Gravity.BOTTOM);
        root.addView(queueSheet, slp);
    }

    boolean isQueueOpen() { return queueOpen; }

    void showQueue() {
        PlayerService s = PlayerService.instance;
        if (s == null || s.queue.isEmpty()) {
            a.toast("Очередь пуста");
            return;
        }
        queueOpen = true;
        final List<Track> snapshot = new ArrayList<>(s.queue);
        final int cur = s.index;
        queueTitleTv.setText("Очередь · " + snapshot.size());
        queueListBox.removeAllViews();
        queueBinders.clear();
        for (int i = 0; i < snapshot.size(); i++) {
            final int idx = i;
            final Track qt = snapshot.get(i);
            View row = UiKit.trackRow(a, qt, null, true, queueBinders,
                    v -> {
                        a.playFromList(snapshot, idx);
                        hideQueue();
                    },
                    v -> { a.openAddToPlaylistDialog(qt); return true; });
            if (i == cur) {
                row.setBackground(UiKit.gd(a, 0x1A1ED760, 10f));
            }
            queueListBox.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        int h = queueSheet.getLayoutParams().height;
        queueScrim.setVisibility(View.VISIBLE);
        queueScrim.animate().cancel();
        queueScrim.animate().alpha(1f).setDuration(200).start();
        queueSheet.setVisibility(View.VISIBLE);
        queueSheet.setTranslationY(h);
        queueSheet.animate().cancel();
        queueSheet.animate().translationY(0f).setDuration(260)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
        if (cur > 1) {
            queueScroll.post(() -> queueScroll.smoothScrollTo(0, Math.max(0, (cur - 1) * a.dp(60))));
        } else {
            queueScroll.post(() -> queueScroll.scrollTo(0, 0));
        }
    }

    void hideQueue() {
        if (!queueOpen && queueSheet.getVisibility() != View.VISIBLE) return;
        queueOpen = false;
        int h = queueSheet.getHeight() > 0 ? queueSheet.getHeight() : queueSheet.getLayoutParams().height;
        queueScrim.animate().cancel();
        queueScrim.animate().alpha(0f).setDuration(180).withEndAction(() -> queueScrim.setVisibility(View.GONE)).start();
        queueSheet.animate().cancel();
        queueSheet.animate().translationY(h).setDuration(220)
                .withEndAction(() -> {
                    queueSheet.setVisibility(View.GONE);
                    queueSheet.setTranslationY(0f);
                }).start();
    }

    private void attachQueueDismissGesture(View handle) {
        final float[] downY = new float[1];
        handle.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = ev.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = Math.max(0f, ev.getRawY() - downY[0]);
                    queueSheet.setTranslationY(dy);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = ev.getRawY() - downY[0];
                    if (dy > a.dp(80)) hideQueue();
                    else queueSheet.animate().translationY(0f).setDuration(160).start();
                    return true;
                }
            }
            return false;
        });
    }

    private void attachNextRowSwipeUp(View v) {
        final float[] downY = new float[1];
        final boolean[] opened = new boolean[1];
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = ev.getRawY();
                    opened[0] = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (!opened[0] && (downY[0] - ev.getRawY()) > a.dp(28)) {
                        opened[0] = true;
                        showQueue();
                        return true;
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (opened[0]) {
                        opened[0] = false;
                        return true;
                    }
                    return false;
            }
            return false;
        });
    }

    private void attachDownDismiss(View v) {
        final float[] downY = new float[1];
        v.setOnTouchListener((view, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                downY[0] = ev.getRawY();
                return true;
            } else if (act == MotionEvent.ACTION_UP) {
                if (ev.getRawY() - downY[0] > a.dp(56)) {
                    a.hidePlayer();
                    return true;
                }
            }
            return false;
        });
    }

    private void attachArtGestures(final View artWrap) {
        final GestureDetector gd = new GestureDetector(a, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                a.toggleLikeFromUi();
                if (heart != null) {
                    heart.animate().cancel();
                    heart.setScaleX(1.35f);
                    heart.setScaleY(1.35f);
                    heart.animate().scaleX(1f).scaleY(1f).setDuration(220).start();
                }
                return true;
            }
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                int minDist = a.dp(56);
                if (Math.abs(dx) > Math.abs(dy) && Math.abs(dx) > minDist) {
                    float dir = dx < 0 ? -1f : 1f;
                    artWrap.animate().cancel();
                    artWrap.animate().translationX(dir * a.dp(44)).alpha(0.35f).setDuration(110).withEndAction(() -> {
                        if (dx < 0) a.nextTrack();
                        else a.prevTrack();
                        artWrap.setTranslationX(-dir * a.dp(44));
                        artWrap.animate().translationX(0f).alpha(1f).setDuration(170).start();
                    }).start();
                    return true;
                }
                if (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > minDist) {
                    if (dy < 0) showQueue();
                    else a.hidePlayer();
                    return true;
                }
                return false;
            }
        });
        artWrap.setOnTouchListener((v, ev) -> gd.onTouchEvent(ev));
    }

    private FrameLayout wrapCenter(final View child) {
        FrameLayout f = new FrameLayout(a);
        f.addView(child, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(0, a.dp(48), 1f));
        f.setClickable(true);
        f.setOnClickListener(v -> child.performClick());
        return f;
    }

    void setInsets(int top, int bottom) {
        col.setPadding(a.dp(18), top + a.dp(4), a.dp(18), bottom + a.dp(8));
        if (queueListBox != null) {
            queueListBox.setPadding(a.dp(14), 0, a.dp(14), bottom + a.dp(18));
        }
    }

    void setVisible(boolean visible) {
        root.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            if (vinylDisc != null) vinylDisc.setSpinning(false);
            if (queueOpen) hideQueue();
        }
    }

    void pauseAnim() {
        if (vinylDisc != null) vinylDisc.setSpinning(false);
    }

    private void loadArtwork(String url) {
        if (vinylDisc != null) {
            vinylDisc.clearArt();
            ArtLoader.load(a, vinylDisc.labelView(), url);
        } else {
            art.setImageDrawable(null);
            art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
            ArtLoader.load(a, art, url);
        }
        if (fullBleedBg != null && fullBleedBg.getVisibility() == View.VISIBLE) {
            fullBleedBg.setImageDrawable(null);
            ArtLoader.load(a, fullBleedBg, url);
        }
    }

    boolean isVisible() {
        return root.getVisibility() == View.VISIBLE;
    }

    void setBackground(int color) {
        int top = ArtLoader.shade(color, 0.85f);
        int mid = UiKit.blend(color, UiKit.BG, 0.55f);
        GradientDrawable3 g = new GradientDrawable3(top, mid, UiKit.BG);
        bg.setBackground(g);
    }

    /** Трёхцветный вертикальный градиент. */
    private static final class GradientDrawable3 extends android.graphics.drawable.GradientDrawable {
        GradientDrawable3(int top, int mid, int bottom) {
            super(Orientation.TOP_BOTTOM, new int[]{top, mid, bottom});
        }
    }

    /** Локальный трек (или превью): при смене трека обновляем метаданные и цвет фона. */
    void bindLocal(Track t) {
        String key = "L:" + t.id;
        if (key.equals(shownKey)) return;
        shownKey = key;
        title.setText(t.title);
        artist.setText(t.artists);
        loadArtwork(t.art);
        a.scrubbing = false;
        pos.setText("0:00");
        long d = t.durationMs > 0 ? t.durationMs : 30000;
        dur.setText(UiKit.fmt(d));
        progress.setProgress(0, d);
        fetchColor(t.art, key);
    }

    void bindRemote(RemoteSpotify.State r) {
        String key = "R:" + r.title + "|" + r.artist;
        if (key.equals(shownKey)) return;
        shownKey = key;
        title.setText(r.title);
        artist.setText(r.artist);
        loadArtwork(r.artUri);
        a.scrubbing = false;
        long d = r.durationMs;
        pos.setText(UiKit.fmt(r.positionMs));
        dur.setText(d > 0 ? UiKit.fmt(d) : "--:--");
        progress.setProgress(d > 0 ? Math.min(r.positionMs, d) : 0, d > 0 ? d : 1);
        fetchColor(r.artUri, key);
    }

    void resetShownKey() {
        shownKey = "";
    }

    private void fetchColor(final String artUrl, final String key) {
        if (artUrl == null || artUrl.isEmpty()) {
            setBackground(0xFF333333);
            a.applyPlayerColor(0xFF333333, null);
            return;
        }
        new Thread(() -> {
            final Bitmap b = ArtLoader.getSync(a.getApplicationContext(), artUrl);
            if (b == null) return;
            final int c = ArtLoader.dominant(b);
            a.runOnUiThread(() -> {
                if (!key.equals(shownKey)) return;
                setBackground(c);
                a.applyPlayerColor(c, key);
            });
        }, "sp-art-color").start();
    }

    /** Каждый тик: позиция/длительность/кнопка play. */
    void updateTick(boolean remoteActive, RemoteSpotify.State r, PlayerService s, boolean scrubbing) {
        if (remoteActive) {
            long d = r.durationMs;
            long p = d > 0 ? Math.min(r.positionMs, d) : r.positionMs;
            if (!scrubbing) {
                pos.setText(UiKit.fmt(p));
                progress.setProgress(p, d > 0 ? d : 1);
            }
            dur.setText(d > 0 ? UiKit.fmt(d) : "--:--");
            play.setImageResource(r.playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play);
            play.setAlpha(1f);
            play.invalidate();
            if (vinylDisc != null) vinylDisc.setSpinning(r.playing && isVisible());
            return;
        }
        if (s == null || s.track == null) {
            if (vinylDisc != null) vinylDisc.setSpinning(false);
            return;
        }
        long d = s.duration();
        long p = Math.min(s.positionMs(), d);
        if (!scrubbing) {
            pos.setText(UiKit.fmt(p));
            progress.setProgress(p, d);
        }
        dur.setText(UiKit.fmt(d));
        play.setImageResource(s.playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play);
        play.setAlpha(s.preparing ? 0.45f : 1f);
        play.invalidate();
        if (vinylDisc != null) vinylDisc.setSpinning(s.playing && isVisible());
    }

    /** Кнопки, статус загрузки и очередь. */
    void updateControls(boolean remoteActive, RemoteSpotify.State r, PlayerService s) {
        if (remoteActive) {
            boolean hasId = r.trackId != null && !r.trackId.isEmpty();
            boolean liked = hasId && Store.isLiked(a, r.trackId);
            heart.setImageResource(liked ? R.drawable.encore_icon_heart_active : R.drawable.encore_icon_heart);
            heart.setColorFilter(liked ? UiKit.GREEN : Color.WHITE);
            heart.setAlpha(hasId ? 1f : 0.35f);
            shuffle.setColorFilter(UiKit.SUB);
            shuffle.setAlpha(0.3f);
            repeat.setImageResource(R.drawable.encore_icon_repeat);
            repeat.setColorFilter(UiKit.SUB);
            repeat.setAlpha(0.3f);
            play.setImageResource(r.playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play);
            play.setAlpha(1f);
            play.invalidate();
            source.setVisibility(View.VISIBLE);
            source.setText("Spotify");
            statusCard.setVisibility(View.GONE);
            nextRow.setVisibility(View.GONE);
            openRow.setVisibility(View.GONE);
            return;
        }
        Track t = s != null ? s.track : null;
        boolean liked = t != null && Store.isLiked(a, t.id);
        heart.setImageResource(liked ? R.drawable.encore_icon_heart_active : R.drawable.encore_icon_heart);
        heart.setColorFilter(liked ? UiKit.GREEN : Color.WHITE);
        heart.setAlpha(1f);
        shuffle.setColorFilter(s != null && s.shuffle ? UiKit.GREEN : UiKit.SUB);
        shuffle.setAlpha(1f);
        repeat.setImageResource(s != null && s.repeat == 2 ? R.drawable.encore_icon_repeat_once : R.drawable.encore_icon_repeat);
        repeat.setColorFilter(s != null && s.repeat > 0 ? UiKit.GREEN : UiKit.SUB);
        repeat.setAlpha(1f);
        play.setImageResource(s != null && s.playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play);
        play.setAlpha(s != null && s.preparing ? 0.45f : 1f);
        play.invalidate();
        if (t == null) return;

        SyncStatus.State st = a.syncState;
        boolean local = s.local || LocalLibrary.has(a, t.id);

        // очередь (в режиме minimal скрывается для чистого минимализма; при shuffle показывает реальный следующий трек)
        Track nt = s.peekNext();
        if (nt != null && !"minimal".equals(ThemeEngine.current().playerStyle)) {
            nextRow.setVisibility(View.VISIBLE);
            nextTitle.setText(nt.title);
            nextArtist.setText(nt.artists);
            ArtLoader.load(a, nextArt, nt.art);
        } else {
            nextRow.setVisibility(View.GONE);
        }

        // Полные треки (с устройства / кэша / стриминга) или 30с превью Spotify как последний фолбэк
        boolean savedInLib = LocalLibrary.has(a, t.id);
        source.setVisibility(View.VISIBLE);
        // Ошибка воспроизведения — показываем карточкой, чтобы не зависеть от тоста
        boolean showErr = s.error != null && !s.error.isEmpty() && !s.playing && !s.preparing;
        String prevLabel = s.durationMs > 0 ? ("Превью · " + UiKit.fmt(s.durationMs)) : "Короткий отрывок";
        source.setText(showErr ? "Не играет"
                : (s.preview ? prevLabel : (savedInLib ? "На устройстве" : (local ? "Из кэша · полный трек" : "Стриминг · полный трек"))));
        statusCard.setVisibility(View.GONE);
        openRow.setVisibility(View.GONE);
        if (showErr) {
            statusCard.setVisibility(View.VISIBLE);
            statusIcon.setImageResource(R.drawable.sp_ic_error);
            statusIcon.setColorFilter(UiKit.RED);
            statusText.setText(s.error);
            statusText.setTextColor(UiKit.RED);
            String detail;
            if (s.error.startsWith("Нет интернета")) detail = "Включи интернет или скачай трек заранее";
            else if (s.error.startsWith("Звук занят")) detail = "Другое приложение удерживает аудиофокус";
            else if (savedInLib) detail = "Файл на устройстве не читается — попробуй перекачать";
            else detail = "Нет на YouTube, SoundCloud и Muzofond";
            statusDetail.setText(detail);
            statusDetail.setVisibility(View.VISIBLE);
            statusPct.setText("");
            statusBar.setVisibility(View.GONE);
        } else {
            statusBar.setVisibility(View.VISIBLE);
        }
        if (dlIcon != null && dlLabel != null) {
            if (savedInLib) {
                dlIcon.setImageResource(R.drawable.sp_ic_check_circle);
                dlIcon.setColorFilter(UiKit.GREEN);
                dlLabel.setText("В Music");
                dlLabel.setTextColor(UiKit.GREEN);
            } else {
                int code = SyncStatus.codeFor(a, t, st);
                dlIcon.setImageResource(R.drawable.sp_ic_download);
                dlIcon.setColorFilter(code == SyncStatus.ST_DOWNLOADING ? UiKit.GREEN : Color.WHITE);
                dlLabel.setText(code == SyncStatus.ST_DOWNLOADING
                        ? (SyncStatus.trialProgress(a, t, st) + "%") : "Скачать");
                dlLabel.setTextColor(code == SyncStatus.ST_DOWNLOADING ? UiKit.GREEN : Color.WHITE);
            }
        }
    }
}
