package dev.mrpauk.spicyplayer;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** Вкладка «Медиатека»: коллекции + списки (недавние / мне нравится / на устройстве). */
final class LibraryScreen {

    private final MainActivity a;
    final View view;
    private final TextView chipRecent, chipLiked, chipLocal, localSub, likedSub, recentSub, autoDlBtn;
    private final LinearLayout listBox, userPlBox;
    private int mode = 0;

    LibraryScreen(MainActivity a) {
        this.a = a;
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.BG);

        // заголовок + поиск
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(a.dp(16), a.dp(10), a.dp(10), 0);
        TextView title = UiKit.tv(a, "Медиатека", 27f, UiKit.TEXT, Fonts.titleXBold());
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView search = UiKit.tapIcon(a, R.drawable.encore_icon_search, UiKit.TEXT, 24, v -> {
            a.showTab(1);
            a.focusSearchInput();
        });
        head.addView(search);
        page.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, a.dp(6), 0, a.dp(28));

        // коллекции (горизонтальная лента)
        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout cards = new LinearLayout(a);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        cards.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(4));
        View likedCard = card("Мне нравится", "0 треков", R.drawable.encore_icon_heart_active, 0xFF4A3AB8, a::openLikedPage);
        likedSub = (TextView) ((LinearLayout) likedCard).getChildAt(2);
        cards.addView(likedCard);
        View recentCard = card("Недавние", "0 треков", R.drawable.encore_icon_queue, 0xFF2E6F5E, a::openRecentPage);
        recentSub = (TextView) ((LinearLayout) recentCard).getChildAt(2);
        cards.addView(recentCard);
        int loc = a.localTracks().size();
        View localCard = card("На устройстве", loc + " " + trackWord(loc), R.drawable.sp_ic_download, 0xFF1E5B36, a::openLocalPage);
        localSub = (TextView) ((LinearLayout) localCard).getChildAt(2);
        cards.addView(localCard);
        hsv.addView(cards);
        col.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // действия с плейлистами и загрузкой (без ПК)
        HorizontalScrollView actScroll = new HorizontalScrollView(a);
        actScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = new LinearLayout(a);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(2));
        TextView btnNew = UiKit.chip(a, "+ Плейлист", false, 12.5f);
        btnNew.setOnClickListener(v -> a.openCreatePlaylistDialog(null));
        LinearLayout.LayoutParams al1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al1.setMargins(0, 0, a.dp(8), 0);
        actions.addView(btnNew, al1);

        TextView btnImp = UiKit.chip(a, "Импорт", false, 12.5f);
        btnImp.setOnClickListener(v -> a.openImportPlaylistDialog());
        LinearLayout.LayoutParams al2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al2.setMargins(0, 0, a.dp(8), 0);
        actions.addView(btnImp, al2);

        TextView btnExp = UiKit.chip(a, "Экспорт", false, 12.5f);
        btnExp.setOnClickListener(v -> {
            List<Track> src = mode == 0 ? Store.getRecent(a) : (mode == 1 ? Store.getLiked(a) : a.localTracks());
            String ttl = mode == 0 ? "Недавние" : (mode == 1 ? "Мне нравится" : "На устройстве");
            a.openExportPlaylistDialog(ttl, src);
        });
        LinearLayout.LayoutParams al3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al3.setMargins(0, 0, a.dp(8), 0);
        actions.addView(btnExp, al3);

        TextView btnDel = UiKit.chip(a, "Удалить треки", false, 12.5f);
        btnDel.setOnClickListener(v -> {
            List<Track> src = mode == 0 ? Store.getRecent(a) : (mode == 1 ? Store.getLiked(a) : a.localTracks());
            String ttl = mode == 0 ? "Недавние" : (mode == 1 ? "Мне нравится" : "На устройстве");
            String kind = mode == 0 ? CollectionPage.KIND_RECENT : (mode == 1 ? CollectionPage.KIND_LIKED : CollectionPage.KIND_LOCAL);
            a.openDeleteTracksDialog(ttl, src, kind, null, this::refresh);
        });
        LinearLayout.LayoutParams al4 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al4.setMargins(0, 0, a.dp(8), 0);
        actions.addView(btnDel, al4);

        autoDlBtn = UiKit.chip(a, "", false, 12.5f);
        autoDlBtn.setOnClickListener(v -> a.openAutoDownloadDialog(this::refresh));
        actions.addView(autoDlBtn);
        actScroll.addView(actions);
        col.addView(actScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // мои плейлисты и Blend-миксы
        userPlBox = new LinearLayout(a);
        userPlBox.setOrientation(LinearLayout.VERTICAL);
        userPlBox.setPadding(a.dp(16), a.dp(8), a.dp(16), 0);
        col.addView(userPlBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // чипсы-фильтры списка
        LinearLayout chips = new LinearLayout(a);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(a.dp(16), a.dp(14), a.dp(16), a.dp(6));
        chipRecent = UiKit.chip(a, "Недавние", true, 13.5f);
        chipLiked = UiKit.chip(a, "Мне нравится", false, 13.5f);
        chipLocal = UiKit.chip(a, "На устройстве", false, 13.5f);
        chipRecent.setOnClickListener(v -> { mode = 0; refresh(); });
        chipLiked.setOnClickListener(v -> { mode = 1; refresh(); });
        chipLocal.setOnClickListener(v -> { mode = 2; refresh(); });
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        c1.setMargins(0, 0, a.dp(8), 0);
        chips.addView(chipRecent, c1);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        c2.setMargins(0, 0, a.dp(8), 0);
        chips.addView(chipLiked, c2);
        chips.addView(chipLocal);
        col.addView(chips, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(a.dp(16), a.dp(6), a.dp(16), 0);
        col.addView(listBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sv.addView(col);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        view = page;
        refresh();
    }

    private View card(String title, String sub, int iconRes, int color, Runnable click) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(128), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, a.dp(12), 0);
        card.setLayoutParams(lp);
        LinearLayout cover = new LinearLayout(a);
        cover.setBackground(UiKit.gd(a, color, Math.min(ThemeEngine.current().coverRadiusDp, 14f)));
        cover.setGravity(Gravity.BOTTOM | Gravity.START);
        cover.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12));
        ImageView ic = UiKit.icon(a, iconRes, Color.WHITE, 28);
        cover.addView(ic);
        card.addView(cover, new LinearLayout.LayoutParams(a.dp(128), a.dp(128)));
        TextView t = UiKit.tv(a, title, 14f, UiKit.TEXT, Fonts.uiBold());
        t.setSingleLine(true);
        t.setPadding(0, a.dp(8), 0, 0);
        card.addView(t);
        TextView s = UiKit.tv(a, sub, 12f, UiKit.SUB, Fonts.uiRegular());
        s.setSingleLine(true);
        s.setPadding(0, a.dp(2), 0, 0);
        card.addView(s);
        return card;
    }

    void refresh() {
        int loc = a.localTracks().size();
        if (localSub != null) localSub.setText(loc + " " + trackWord(loc));
        int lk = Store.getLiked(a).size();
        if (likedSub != null) likedSub.setText(lk + " " + trackWord(lk));
        int rc = Store.getRecent(a).size();
        if (recentSub != null) recentSub.setText(rc + " " + trackWord(rc));
        if (autoDlBtn != null) {
            boolean on = DeviceSync.get(a).isAutoDownloadEnabled();
            autoDlBtn.setText(on ? "Автоскачка: Вкл" : "Автоскачка: Выкл");
            UiKit.styleChip(autoDlBtn, on);
        }
        renderUserPlaylists();
        UiKit.styleChip(chipRecent, mode == 0);
        UiKit.styleChip(chipLiked, mode == 1);
        UiKit.styleChip(chipLocal, mode == 2);
        a.libBinders.clear();
        listBox.removeAllViews();
        final List<Track> list;
        if (mode == 0) list = Store.getRecent(a);
        else if (mode == 1) list = Store.getLiked(a);
        else list = a.localTracks();
        if (list.isEmpty()) {
            TextView t = UiKit.tv(a, mode == 0 ? "Здесь появятся треки, которые ты слушаешь"
                    : mode == 1 ? "Отмечай треки значком ♥ — они появятся здесь"
                    : "Скачанные треки появятся здесь", 14.5f, UiKit.SUB, Fonts.uiRegular());
            t.setGravity(Gravity.CENTER);
            t.setPadding(a.dp(24), a.dp(42), a.dp(24), a.dp(24));
            listBox.addView(t);
            return;
        }
        final String curKind = mode == 0 ? CollectionPage.KIND_RECENT
                : (mode == 1 ? CollectionPage.KIND_LIKED : CollectionPage.KIND_LOCAL);
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            final Track tr = list.get(i);
            listBox.addView(UiKit.trackRow(a, tr, null, true, a.libBinders,
                    v -> a.playFromList(list, idx),
                    v -> {
                        a.openTrackActionsDialog(tr, list, curKind, null, this::refresh);
                        return true;
                    }), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void renderUserPlaylists() {
        if (userPlBox == null) return;
        userPlBox.removeAllViews();
        List<UserPlaylists.Playlist> pls = UserPlaylists.getAll(a);
        if (pls.isEmpty()) return;
        userPlBox.addView(UiKit.tv(a, "Мои плейлисты и Blend", 15f, UiKit.TEXT, Fonts.titleBold()));
        for (final UserPlaylists.Playlist p : pls) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.gd(a, UiKit.CARD, ThemeEngine.current().cardRadiusDp));
            row.setPadding(a.dp(12), a.dp(9), a.dp(10), a.dp(9));
            row.setClickable(true);
            row.setOnClickListener(v -> a.openUserPlaylist(p));
            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(UiKit.tv(a, p.name, 14.5f, UiKit.TEXT, Fonts.uiBold()));
            String sub = p.isBlend
                    ? ("Blend · " + p.blendMatchPct + "% · " + p.tracks.size() + " " + trackWord(p.tracks.size()))
                    : (p.tracks.size() + " " + trackWord(p.tracks.size()));
            col.addView(UiKit.tv(a, sub, 12f, p.isBlend ? UiKit.GREEN : UiKit.SUB, Fonts.uiRegular()));
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView exp = UiKit.tv(a, "Экспорт", 12f, UiKit.SUB, Fonts.uiBold());
            exp.setPadding(a.dp(10), a.dp(6), a.dp(6), a.dp(6));
            exp.setClickable(true);
            exp.setOnClickListener(v -> a.openExportPlaylistDialog(p.name, p.tracks));
            row.addView(exp);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, a.dp(6), 0, 0);
            userPlBox.addView(row, rlp);
        }
    }

    private static String trackWord(int n) {
        return UiKit.tracksWord(n);
    }
}
