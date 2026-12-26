package dev.mrpauk.spicyplayer;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Главная: верхняя панель с поиском, чипсы, баннер синхронизации, плитки, карусели. */
final class HomeScreen {

    private final MainActivity a;
    final View view;
    private final LinearLayout bodyBox;
    private final TextView[] chips = new TextView[4];
    private int filter = 0;

    // лента рекомендаций
    private List<Recs.Shelf> recs = new ArrayList<>();
    private boolean recsLoading = false;
    // плейлисты из синхронизированной медиатеки Spotify (кэш SpotifySync)
    private List<SpotifySync.Entity> playlists = new ArrayList<>();

    HomeScreen(MainActivity a) {
        this.a = a;
        ScrollView sv = new ScrollView(a);
        sv.setBackgroundColor(UiKit.BG);
        sv.setFillViewport(true);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(28));

        // ---- верхняя панель: Профиль + «Что хочешь включить?» (Настройки теперь отдельная вкладка!)
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout profBtn = new FrameLayout(a);
        profBtn.setBackground(UiKit.circle(UiKit.CARD));
        ImageView pi = new ImageView(a);
        pi.setImageResource(R.drawable.sp_ic_people);
        pi.setColorFilter(UiKit.TEXT);
        profBtn.addView(pi, new FrameLayout.LayoutParams(a.dp(20), a.dp(20), Gravity.CENTER));
        profBtn.setClickable(true);
        profBtn.setOnClickListener(v -> a.showTab(3));
        top.addView(profBtn, new LinearLayout.LayoutParams(a.dp(40), a.dp(40)));

        LinearLayout pill = new LinearLayout(a);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(UiKit.gd(a, UiKit.CARD, ThemeEngine.current().chipRadiusDp));
        pill.setPadding(a.dp(14), 0, a.dp(14), 0);
        pill.setClickable(true);
        pill.setOnClickListener(v -> {
            a.showTab(1);
            a.focusSearchInput();
        });
        pill.addView(UiKit.icon(a, R.drawable.encore_icon_search, UiKit.SUB, 19));
        TextView hint = UiKit.tv(a, "Что хочешь включить?", 14.5f, UiKit.SUB, Fonts.uiRegular());
        hint.setPadding(a.dp(9), 0, 0, 0);
        pill.addView(hint);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, a.dp(40), 1f);
        plp.setMargins(a.dp(10), 0, 0, 0);
        top.addView(pill, plp);
        col.addView(top);

        // ---- чипсы-фильтры
        HorizontalScrollView csv = new HorizontalScrollView(a);
        csv.setHorizontalScrollBarEnabled(false);
        LinearLayout chipsRow = new LinearLayout(a);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setPadding(0, a.dp(12), 0, a.dp(2));
        String[] names = {"Все", "Музыка", "Плейлисты", "Артисты"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            chips[i] = UiKit.chip(a, names[i], i == 0, 13.5f);
            chips[i].setOnClickListener(v -> {
                filter = idx;
                for (int k = 0; k < chips.length; k++) UiKit.styleChip(chips[k], k == idx);
                render();
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 0, a.dp(8), 0);
            chipsRow.addView(chips[i], clp);
        }
        csv.addView(chipsRow);
        col.addView(csv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- тело (перерисовывается при смене данных/фильтра)
        bodyBox = new LinearLayout(a);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(bodyBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sv.addView(col);
        view = sv;
        recs = RecsStore.load(a);
        refresh();
        if (recs.isEmpty() || RecsStore.isStale(a)) fetchRecs(false);
    }

    /** Полная перерисовка тела. */
    void refresh() {
        render();
    }

    private static String trackWord(int n) {
        return UiKit.tracksWord(n);
    }

    private static String pendingWord(int n) {
        int m100 = n % 100, m10 = n % 10;
        if (m100 >= 11 && m100 <= 14) return "треков";
        if (m10 == 1) return "трека";
        return "треков";
    }

    // ------------------------------------------------------------------ render

    private void render() {
        bodyBox.removeAllViews();
        if (!a.isOnline()) {
            bodyBox.addView(offlineBanner());
        }
        String pTitle = PluginManager.get(a).getBannerTitle();
        String pText = PluginManager.get(a).getBannerText();
        if ((pTitle != null && !pTitle.isEmpty()) || (pText != null && !pText.isEmpty())) {
            LinearLayout pb = new LinearLayout(a);
            pb.setOrientation(LinearLayout.VERTICAL);
            pb.setBackground(UiKit.gd(a, UiKit.CARD, ThemeEngine.current().cardRadiusDp));
            pb.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
            if (pTitle != null && !pTitle.isEmpty()) pb.addView(UiKit.tv(a, pTitle, 14f, UiKit.GREEN, Fonts.titleBold()));
            if (pText != null && !pText.isEmpty()) {
                TextView pt = UiKit.tv(a, pText, 12.5f, UiKit.TEXT, Fonts.uiRegular());
                pt.setPadding(0, a.dp(3), 0, 0);
                pb.addView(pt);
            }
            LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pblp.setMargins(0, a.dp(10), 0, 0);
            bodyBox.addView(pb, pblp);
        }
        SpotifySync.Snapshot snap = SpotifySync.readCache(a);
        playlists = (snap == null || snap.playlists.isEmpty()) ? new ArrayList<>() : snap.playlists;
        final List<Track> recent = Store.getRecent(a);
        final List<Track> liked = Store.getLiked(a);
        final List<Track> spTracks = SpotifySync.savedTracks(a);
        final List<Track> all = mergeUnique(recent, liked, spTracks);
        final List<SpotifySync.Entity> spAlbums = extractAlbumsFromSnapshot(snap);

        boolean welcome = recent.isEmpty() && liked.isEmpty() && spTracks.isEmpty()
                && playlists.isEmpty() && spAlbums.isEmpty();
        if (welcome) {
            bodyBox.addView(welcomeCard());
            if (filter == 0 || filter == 2) addPlaylists();
            if (filter == 0 || filter == 1) addRecs();
            return;
        }

        ThemeEngine.Theme th = ThemeEngine.current();
        if (filter == 0 || filter == 2) {
            if (th.hasHomeModule("tiles")) addTiles(recent, liked, all);
            if (th.hasHomeModule("playlists")) addPlaylists();
        }
        if (filter == 0 || filter == 1) {
            if (th.hasHomeModule("recs")) addRecs();
        }
        if (filter == 0 || filter == 1) {
            if (th.hasHomeModule("forYou")) addForYou(all);
            if (th.hasHomeModule("albums")) addAlbums(all, spAlbums);
        }
        if (filter == 2 && th.hasHomeModule("albums")) {
            addAlbums(all, spAlbums);
        }
        if (filter == 3) {
            addArtists();
        }
    }

    /** Полка «Плейлисты»: сначала свои плейлисты и Blend-миксы, затем плейлисты из Spotify. */
    private void addPlaylists() {
        List<UserPlaylists.Playlist> mine = UserPlaylists.getAll(a);
        if (mine.isEmpty() && playlists.isEmpty()) return;
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.setMargins(0, a.dp(22), 0, 0);
        bodyBox.addView(UiKit.sectionHeader(a, "Плейлисты", "Создать", () -> a.openCreatePlaylistDialog(null)), shlp);

        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(12), 0, 0);
        int w = 142;
        for (final UserPlaylists.Playlist up : mine) {
            String sub = up.isBlend
                    ? ("Blend · " + up.blendMatchPct + "% · " + up.tracks.size() + " " + trackWord(up.tracks.size()))
                    : (up.tracks.size() + " " + trackWord(up.tracks.size()));
            View card = UiKit.coverCard(a, up.coverArt(), up.name, sub, w, v -> a.openUserPlaylist(up));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(12), 0);
            row.addView(card, lp);
        }
        for (final SpotifySync.Entity e : playlists) {
            String sub = e.owner.isEmpty() ? "Плейлист Spotify" : e.owner;
            if (e.count > 0) sub = sub + " · " + e.count + " " + trackWord(e.count);
            View card = UiKit.coverCard(a, e.art, e.name, sub, w, v -> a.openSpotifyPlaylist(e));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(12), 0);
            row.addView(card, lp);
        }
        hsv.addView(row);
        bodyBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ---- лента рекомендаций (полки как в Spotify, обновление меняет песни)

    private void addRecs() {
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.setMargins(0, a.dp(22), 0, 0);
        bodyBox.addView(UiKit.sectionHeader(a, "Рекомендации", recsLoading ? "Обновляю…" : "Обновить",
                () -> fetchRecs(true)), shlp);

        if (recs.isEmpty()) {
            TextView t = UiKit.tv(a, recsLoading
                    ? "Подбираю треки…"
                    : "Пока ничего не загрузилось — нажми «Обновить».", 12.5f, UiKit.SUB, Fonts.uiRegular());
            t.setPadding(0, a.dp(8), 0, 0);
            bodyBox.addView(t);
            return;
        }

        for (final Recs.Shelf s : recs) {
            if (s.tracks.isEmpty()) continue;
            if (s.tracks.size() < 2 && recs.size() > 1) continue;
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.setMargins(0, a.dp(18), 0, 0);
            bodyBox.addView(UiKit.sectionHeader(a, s.title, null, null), hlp);
            if (s.subtitle != null && !s.subtitle.isEmpty()) {
                TextView sub = UiKit.tv(a, s.subtitle, 12f, UiKit.SUB, Fonts.uiRegular());
                sub.setPadding(0, a.dp(2), 0, 0);
                bodyBox.addView(sub);
            }
            HorizontalScrollView hsv = new HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, a.dp(10), 0, 0);
            int w = 142;
            final List<Track> list = s.tracks;
            for (int i = 0; i < list.size(); i++) {
                final int idx = i;
                final Track t = list.get(i);
                View card = UiKit.coverCard(a, t.art, t.title, t.artists, w, v -> a.playFromList(list, idx));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, a.dp(12), 0);
                row.addView(card, lp);
            }
            hsv.addView(row);
            bodyBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    /** Баннер оффлайн-режима: плоская карточка UiKit.CARD без градиента (см. docs/design_interface.md). */
    private View offlineBanner() {
        final List<Track> local = a.localTracks();
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.gd(a, UiKit.CARD, ThemeEngine.current().cardRadiusDp));
        card.setPadding(a.dp(16), a.dp(14), a.dp(16), a.dp(14));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, a.dp(12), 0, a.dp(4));
        card.setLayoutParams(clp);

        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.icon(a, R.drawable.sp_ic_download, UiKit.GREEN, 18));
        TextView title = UiKit.tv(a, "Оффлайн-режим", 15.5f, Color.WHITE, Fonts.titleBold());
        title.setPadding(a.dp(8), 0, 0, 0);
        head.addView(title);
        card.addView(head);

        String msg = local.isEmpty()
                ? "Нет интернета. Когда связь вернётся, включи треки — они сами сохранятся на телефон."
                : "Нет интернета · доступно " + local.size() + " " + trackWord(local.size()) + " на устройстве. Можно слушать без связи.";
        TextView sub = UiKit.tv(a, msg, 12.5f, 0xCCFFFFFF, Fonts.uiRegular());
        sub.setLineSpacing(a.dp(3), 1f);
        sub.setPadding(0, a.dp(6), 0, a.dp(12));
        card.addView(sub);

        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        if (!local.isEmpty()) {
            TextView playBtn = UiKit.tv(a, "Слушать", 13f, UiKit.ACCENT_TEXT, Fonts.uiBold());
            playBtn.setBackground(UiKit.gd(a, UiKit.GREEN, 18f));
            playBtn.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(8));
            playBtn.setClickable(true);
            playBtn.setOnClickListener(v -> a.playShuffled(local));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.setMargins(0, 0, a.dp(8), 0);
            btns.addView(playBtn, plp);
        }
        TextView retryBtn = UiKit.tv(a, "Проверить сеть", 13f, Color.WHITE, Fonts.uiBold());
        retryBtn.setBackground(UiKit.gd(a, UiKit.WHITE12, 18f));
        retryBtn.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
        retryBtn.setClickable(true);
        retryBtn.setOnClickListener(v -> a.retryConnect());
        btns.addView(retryBtn);
        card.addView(btns);
        return card;
    }

    /** Пересобрать ленту в фоне: новые полки + исключение уже показанных треков. */
    private void fetchRecs(final boolean user) {
        if (recsLoading) return;
        if (!a.isOnline()) {
            if (user) a.toast("Нет интернета — показан кэш рекомендаций");
            return;
        }
        recsLoading = true;
        if (user) render();
        final List<String> seeds = TasteProfile.topArtistNames(a, 6);
        if (seeds.isEmpty()) seeds.addAll(RecsStore.seedArtists(a));
        final java.util.Set<String> exclude = new java.util.LinkedHashSet<>(RecsStore.shownIds(a));
        for (Track t : a.mergedLibrary()) if (t != null && t.id != null && !t.id.isEmpty()) exclude.add(t.id);
        new Thread(() -> {
            List<Recs.Shelf> shelves;
            try {
                shelves = Recs.build(seeds, exclude, 12);
            } catch (Throwable e) {
                android.util.Log.w("SpicyPlayer", "recs: " + e);
                shelves = new ArrayList<>();
            }
            final List<Recs.Shelf> fs = shelves;
            android.util.Log.i("SpicyPlayer", "recs: " + Recs.debug);
            a.runOnUiThread(() -> {
                recsLoading = false;
                if (!fs.isEmpty()) {
                    recs = fs;
                    RecsStore.save(a, fs);
                    List<String> ids = new ArrayList<>();
                    for (Recs.Shelf s : fs) for (Track t : s.tracks) ids.add(t.id);
                    RecsStore.addShown(a, ids);
                    if (user) {
                        a.toast("Лента обновлена");
                        List<Track> recTracks = new ArrayList<>();
                        for (Recs.Shelf s : fs) recTracks.addAll(s.tracks);
                        a.promptDownloadTracks("Обновлённые рекомендации", recTracks, false);
                    }
                } else if (user) {
                    a.toast("Не удалось обновить ленту — проверь сеть");
                }
                render();
            });
        }, "SpicyRecs").start();
    }

    private View welcomeCard() {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.gd(a, UiKit.CARD, ThemeEngine.current().cardRadiusDp));
        card.setPadding(a.dp(20), a.dp(22), a.dp(20), a.dp(20));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, a.dp(16), 0, 0);
        card.setLayoutParams(clp);
        card.addView(UiKit.tv(a, "Начни слушать", 21f, UiKit.TEXT, Fonts.titleBold()));
        TextView t2 = UiKit.tv(a, "Найди любимые треки в поиске: Spicy Player найдёт их в каталоге Spotify и сразу включит.", 13.5f, UiKit.SUB, Fonts.uiRegular());
        t2.setLineSpacing(a.dp(4), 1f);
        t2.setPadding(0, a.dp(8), 0, a.dp(18));
        card.addView(t2);
        TextView btn = UiKit.tv(a, "  Открыть поиск  ", 14f, UiKit.ACCENT_TEXT, Fonts.uiBold());
        btn.setBackground(UiKit.gd(a, UiKit.GREEN, 20f));
        btn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
        btn.setClickable(true);
        btn.setOnClickListener(v -> {
            a.showTab(1);
            a.focusSearchInput();
        });
        card.addView(btn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    // ---- плитки 2×N

    private static final class Tile {
        String label, art;
        int fallbackIcon;
        int fallbackColor;
        Runnable click;
    }

    private void addTiles(List<Track> recent, List<Track> liked, List<Track> all) {
        List<Tile> tiles = new ArrayList<>();

        Tile tLiked = new Tile();
        tLiked.label = "Мне нравится";
        tLiked.art = liked.isEmpty() ? "" : liked.get(0).art;
        tLiked.fallbackIcon = R.drawable.encore_icon_heart_active;
        tLiked.fallbackColor = 0xFF4A3AB8;
        tLiked.click = a::openLikedPage;
        tiles.add(tLiked);

        Tile tRecent = new Tile();
        tRecent.label = "Недавно прослушано";
        tRecent.art = recent.isEmpty() ? "" : recent.get(0).art;
        tRecent.fallbackIcon = R.drawable.encore_icon_queue;
        tRecent.fallbackColor = 0xFF2E6F5E;
        tRecent.click = a::openRecentPage;
        tiles.add(tRecent);

        Tile tLocal = new Tile();
        tLocal.label = "На устройстве";
        tLocal.art = "";
        for (Track t : a.localTracks()) {
            if (t.art != null && !t.art.isEmpty()) { tLocal.art = t.art; break; }
        }
        tLocal.fallbackColor = 0xFF1E5B36;
        tLocal.fallbackIcon = R.drawable.sp_ic_download;
        tLocal.click = a::openLocalPage;
        tiles.add(tLocal);

        // топ-артисты из библиотеки
        final List<Track> libraryAll = a.mergedLibrary();
        Map<String, String> artistArt = new LinkedHashMap<>();
        Map<String, List<Track>> artistTracks = new LinkedHashMap<>();
        for (Track t : all) {
            String an = t.artistMain();
            if (an == null || an.isEmpty()) continue;
            if (!artistArt.containsKey(an)) {
                SpotifyApi.ArtistOverview ov = ArtistPreloader.getCached(a, an);
                String av = (ov != null && ov.avatar != null && !ov.avatar.isEmpty()) ? ov.avatar : t.art;
                artistArt.put(an, av);
                artistTracks.put(an, new ArrayList<>());
            }
            artistTracks.get(an).add(t);
        }
        int maxArtists = filter == 3 ? 8 : 3;
        int nArt = 0;
        for (final String an : artistArt.keySet()) {
            if (nArt >= maxArtists) break;
            Tile at = new Tile();
            at.label = an;
            at.art = artistArt.get(an);
            at.fallbackIcon = R.drawable.encore_icon_mic;
            at.fallbackColor = 0xFF3B3B4F;
            final List<Track> known = new ArrayList<>();
            for (Track t : libraryAll) {
                if (t != null && an.equalsIgnoreCase(t.artistMain())) known.add(t);
            }
            if (known.isEmpty()) known.addAll(artistTracks.get(an));
            final String art = at.art;
            at.click = () -> a.openArtistPage(an, art, known);
            tiles.add(at);
            nArt++;
        }

        // пара альбомов (в режиме «Все» / «Плейлисты»)
        if (filter != 3) {
            Map<String, List<Track>> albums = new LinkedHashMap<>();
            for (Track t : all) {
                if (t.album == null || t.album.isEmpty()) continue;
                String aKey = albumGroupKey(t);
                if (!albums.containsKey(aKey)) albums.put(aKey, new ArrayList<>());
                albums.get(aKey).add(t);
            }
            int nAlb = 0;
            for (final String aKey : albums.keySet()) {
                if (tiles.size() >= 8 || nAlb >= 2) break;
                List<Track> at = albums.get(aKey);
                final String alb = at.get(0).album;
                Tile al = new Tile();
                al.label = alb;
                al.art = at.get(0).art;
                al.fallbackColor = 0xFF333333;
                final String artist = at.get(0).artistMain();
                final String art = al.art;
                final List<Track> known = at;
                final String albUri = firstAlbumUri(at);
                al.click = () -> a.openAlbumPage(alb, artist, art, known, albUri);
                tiles.add(al);
                nAlb++;
            }
        }

        while (tiles.size() % 2 != 0) {
            Tile empty = new Tile();
            empty.label = null;
            tiles.add(empty);
        }
        for (int i = 0; i < tiles.size(); i += 2) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, a.dp(4), 0, 0);
            for (int k = 0; k < 2; k++) {
                Tile t = tiles.get(i + k);
                View v = t.label == null ? new View(a) : tile(t);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, t.label == null ? a.dp(1) : a.dp(56), 1f);
                if (k == 0) lp.setMargins(0, 0, a.dp(5), 0); else lp.setMargins(a.dp(5), 0, 0, 0);
                row.addView(v, lp);
            }
            bodyBox.addView(row, rlp);
        }
    }

    private View tile(final Tile t) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        float tileRad = Math.min(ThemeEngine.current().cardRadiusDp, 10f);
        card.setBackground(UiKit.gd(a, UiKit.CARD, tileRad));
        card.setClickable(true);
        card.setOnClickListener(v -> t.click.run());
        card.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(56)));

        FrameLayout artWrap = new FrameLayout(a);
        if (t.art != null && !t.art.isEmpty()) {
            ImageView art = new ImageView(a);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
            UiKit.round(a, art, tileRad);
            artWrap.addView(art, new FrameLayout.LayoutParams(a.dp(56), a.dp(56)));
            ArtLoader.load(a, art, t.art);
        } else {
            GradientDrawable g = UiKit.gd(a, t.fallbackColor, tileRad);
            artWrap.setBackground(g);
            UiKit.round(a, artWrap, tileRad);
            if (t.fallbackIcon != 0) {
                ImageView ic = new ImageView(a);
                ic.setImageResource(t.fallbackIcon);
                ic.setColorFilter(Color.WHITE);
                artWrap.addView(ic, new FrameLayout.LayoutParams(a.dp(22), a.dp(22), Gravity.CENTER));
            }
        }
        card.addView(artWrap, new LinearLayout.LayoutParams(a.dp(56), a.dp(56)));
        TextView label = UiKit.tv(a, t.label, 13.5f, UiKit.TEXT, Fonts.uiBold());
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setPadding(a.dp(10), 0, a.dp(8), 0);
        card.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return card;
    }

    // ---- «С чего начать»: большие промо-карточки

    private void addStartSection() {
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.setMargins(0, a.dp(22), 0, 0);
        bodyBox.addView(UiKit.sectionHeader(a, "С чего начать", null, null), shlp);

        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(12), 0, 0);

        // Промо 1: поиск
        LinearLayout c1 = promoCard(UiKit.horizontal(0xFF0E6B66, 0xFF0A3D4A), "Найди свою музыку",
                "Поиск по каталогу Spotify: включение сразу.",
                "Открыть поиск", v -> {
                    a.showTab(1);
                    a.focusSearchInput();
                });
        row.addView(c1, promoParams());

        hsv.addView(row);
        bodyBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout.LayoutParams promoParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(a.dp(290), a.dp(150));
        p.setMargins(0, 0, a.dp(12), 0);
        return p;
    }

    private LinearLayout promoCard(GradientDrawable bg, String title, String sub, String btnLabel, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg);
        UiKit.round(a, card, 10f);
        card.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(14));
        card.setClickable(true);
        card.setOnClickListener(click);
        TextView t = UiKit.tv(a, title, 22f, Color.WHITE, Fonts.titleXBold());
        card.addView(t);
        TextView s = UiKit.tv(a, sub, 12.5f, 0xCCFFFFFF, Fonts.uiRegular());
        s.setLineSpacing(a.dp(2), 1f);
        s.setMaxLines(3);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(0, a.dp(6), 0, 0);
        card.addView(s);
        View flex = new View(a);
        card.addView(flex, new LinearLayout.LayoutParams(1, 0, 1f));
        TextView btn = UiKit.tv(a, "  " + btnLabel + "  ", 13.5f, UiKit.ACCENT_TEXT, Fonts.uiBold());
        btn.setBackground(UiKit.gd(a, UiKit.GREEN, 18f));
        btn.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
        card.addView(btn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    // ---- «Для тебя»: карусель треков

    private void addForYou(final List<Track> all) {
        if (all.isEmpty()) return;
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.setMargins(0, a.dp(24), 0, 0);
        bodyBox.addView(UiKit.sectionHeader(a, "Для тебя", "Показать все", a::openRecentPage), shlp);

        final List<Track> show = new ArrayList<>();
        for (Track t : all) {
            if (show.size() >= 10) break;
            show.add(t);
        }
        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(12), 0, 0);
        int w = 142;
        for (int i = 0; i < show.size(); i++) {
            final int idx = i;
            final Track t = show.get(i);
            View card = UiKit.coverCard(a, t.art, t.title, t.artists, w, v -> a.playFromList(show, idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(12), 0);
            row.addView(card, lp);
        }
        hsv.addView(row);
        bodyBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ---- «Альбомы с треками, которые тебе нравятся»

    private static List<SpotifySync.Entity> extractAlbumsFromSnapshot(SpotifySync.Snapshot snap) {
        List<SpotifySync.Entity> out = new ArrayList<>();
        if (snap == null || snap.sections == null) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (SpotifySync.Section sec : snap.sections) {
            if (sec == null || sec.items == null) continue;
            for (SpotifySync.Entity e : sec.items) {
                if (e == null || !e.isAlbum() || e.name == null || e.name.isEmpty()) continue;
                String k = (e.uri != null && !e.uri.isEmpty()) ? e.uri : e.name.toLowerCase(java.util.Locale.ROOT);
                if (seen.add(k)) out.add(e);
            }
        }
        return out;
    }

    private void addAlbums(List<Track> all, List<SpotifySync.Entity> spAlbums) {
        final Map<String, List<Track>> albums = new LinkedHashMap<>();
        for (Track t : all) {
            if (t == null || t.album == null || t.album.isEmpty()) continue;
            String aKey = albumGroupKey(t);
            if (!albums.containsKey(aKey)) albums.put(aKey, new ArrayList<>());
            albums.get(aKey).add(t);
        }
        if (albums.isEmpty() && (spAlbums == null || spAlbums.isEmpty())) return;
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.setMargins(0, a.dp(24), 0, 0);
        bodyBox.addView(UiKit.sectionHeader(a, "Альбомы", null, null), shlp);

        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(12), 0, 0);
        int w = 142, cnt = 0;
        java.util.Set<String> shownUris = new java.util.HashSet<>();
        java.util.Set<String> shownNames = new java.util.HashSet<>();
        for (final String aKey : albums.keySet()) {
            if (cnt >= 14) break;
            final List<Track> at = albums.get(aKey);
            final String alb = at.get(0).album;
            final String artist = at.get(0).artistMain();
            final String art = at.get(0).art;
            final String albUri = firstAlbumUri(at);
            if (!albUri.isEmpty()) shownUris.add(albUri);
            shownNames.add(alb.trim().toLowerCase(java.util.Locale.ROOT));
            View card = UiKit.coverCard(a, art, alb, artist, w, v -> a.openAlbumPage(alb, artist, art, at, albUri));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(12), 0);
            row.addView(card, lp);
            cnt++;
        }
        if (spAlbums != null) {
            for (final SpotifySync.Entity e : spAlbums) {
                if (cnt >= 18) break;
                if (e.uri != null && !e.uri.isEmpty() && shownUris.contains(e.uri)) continue;
                if (shownNames.contains(e.name.trim().toLowerCase(java.util.Locale.ROOT))) continue;
                shownNames.add(e.name.trim().toLowerCase(java.util.Locale.ROOT));
                String sub = e.subtitle == null ? "Альбом" : e.subtitle;
                int dot = sub.indexOf("· ");
                if (dot >= 0) sub = sub.substring(dot + 2);
                final String artist = sub;
                View card = UiKit.coverCard(a, e.art, e.name, artist, w,
                        v -> a.openAlbumPage(e.name, artist, e.art, null, e.uri));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, a.dp(12), 0);
                row.addView(card, lp);
                cnt++;
            }
        }
        hsv.addView(row);
        bodyBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // ---- «Артисты»

    private void addArtists() {
        List<TasteProfile.ArtistScore> top = TasteProfile.topArtists(a, 16);
        if (top.isEmpty()) return;
        final List<Track> libAll = a.mergedLibrary();
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shlp.setMargins(0, a.dp(22), 0, 0);
        bodyBox.addView(UiKit.sectionHeader(a, "Твои исполнители", null, null), shlp);
        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(12), 0, 0);
        int w = 132;
        for (final TasteProfile.ArtistScore ar : top) {
            final List<Track> known = new ArrayList<>();
            String artistUri = "";
            for (Track t : libAll) {
                if (t == null) continue;
                if (ar.name.equalsIgnoreCase(t.artistMain())) {
                    known.add(t);
                    if (artistUri.isEmpty() && t.artistUri != null && !t.artistUri.isEmpty()) artistUri = t.artistUri;
                }
            }
            SpotifyApi.ArtistOverview ov = ArtistPreloader.getCached(a, ar.name);
            final String avatar = (ov != null && ov.avatar != null && !ov.avatar.isEmpty()) ? ov.avatar : ar.art;
            final String sub = UiKit.artistSub(ov, false);
            final String uriFinal = artistUri;
            View card = UiKit.coverCard(a, avatar, ar.name, sub, w, true,
                    v -> {
                        if (!uriFinal.isEmpty()) a.openArtistPage(ar.name, avatar, known, uriFinal);
                        else a.openArtistPage(ar.name, avatar, known);
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(12), 0);
            row.addView(card, lp);
        }
        hsv.addView(row);
        bodyBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static String albumGroupKey(Track t) {
        String alb = t.album == null ? "" : t.album.trim().toLowerCase(java.util.Locale.ROOT);
        String art = t.artistMain() == null ? "" : t.artistMain().trim().toLowerCase(java.util.Locale.ROOT);
        return alb + "|" + art;
    }

    private static String firstAlbumUri(List<Track> list) {
        if (list == null) return "";
        for (Track t : list) {
            if (t != null && t.albumUri != null && !t.albumUri.isEmpty()) return t.albumUri;
        }
        return "";
    }

    @SafeVarargs
    private static List<Track> mergeUnique(List<Track>... lists) {
        List<Track> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (List<Track> src : lists) {
            if (src == null) continue;
            for (Track t : src) {
                if (t == null || t.id == null || t.id.isEmpty() || seen.contains(t.id)) continue;
                seen.add(t.id);
                out.add(t);
            }
        }
        return out;
    }
}
