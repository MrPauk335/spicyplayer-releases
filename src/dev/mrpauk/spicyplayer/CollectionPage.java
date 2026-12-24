package dev.mrpauk.spicyplayer;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.Log;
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
import java.util.List;

/** Страница коллекции: плейлист («Мне нравится», «Недавние», «На устройстве»), альбом или исполнитель. */
final class CollectionPage {

    static final String KIND_LIKED = "liked";
    static final String KIND_RECENT = "recent";
    static final String KIND_LOCAL = "local";
    static final String KIND_ALBUM = "album";
    static final String KIND_ARTIST = "artist";
    static final String KIND_PLAYLIST = "playlist";

    final MainActivity a;
    final FrameLayout root;
    final String kind;
    final String title;
    final String subtitle;
    String artUrl;
    final String fetchQuery;
    final String fetchMust;
    /** spotify:artist:… (для полного профиля из Spotify). */
    final String artistUri;
    /** spotify:album:… (чтобы загрузить все треки альбома, а не искать их). */
    final String albumUri;
    private List<Track> tracks = new ArrayList<>();
    /** ID пользовательского плейлиста (UserPlaylists), если открыт свой плейлист. */
    String userPlaylistId = null;
    private boolean fetchStarted = false;
    private boolean fetchedOnce = false;
    private SpotifyApi.ArtistOverview overview;
    private boolean overviewStarted = false;
    private boolean albumStarted = false;
    private boolean albumFetched = false;
    private int overviewRetries = 0;
    private int albumRetries = 0;

    private final LinearLayout header;
    private final LinearLayout listBox;
    private final TextView labelTv;
    private final TextView titleTv;
    private final TextView metaTv;
    private final TextView rightStat;
    private final ImageView cover;

    CollectionPage(MainActivity a, String kind, String title, String subtitle, String artUrl,
                   List<Track> initial, String fetchQuery, String fetchMust) {
        this(a, kind, title, subtitle, artUrl, initial, fetchQuery, fetchMust, "", "");
    }

    CollectionPage(MainActivity a, String kind, String title, String subtitle, String artUrl,
                   List<Track> initial, String fetchQuery, String fetchMust, String artistUri, String albumUri) {
        this.a = a;
        this.kind = kind;
        this.title = title == null ? "" : title;
        this.subtitle = subtitle == null ? "" : subtitle;
        this.artUrl = artUrl == null ? "" : artUrl;
        this.fetchQuery = fetchQuery;
        this.fetchMust = fetchMust;
        this.artistUri = artistUri == null ? "" : artistUri;
        this.albumUri = albumUri == null ? "" : albumUri;
        if (initial != null) this.tracks = new ArrayList<>(initial);

        root = new FrameLayout(a);
        root.setBackgroundColor(UiKit.BG);
        root.setClickable(true);

        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        sv.setBackgroundColor(UiKit.BG);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);

        header = new LinearLayout(a);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(a.dp(16), a.dp(6), a.dp(16), a.dp(14));
        header.setBackground(UiKit.vertical(0xFF3A3A3A, UiKit.BG));

        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = UiKit.tapIcon(a, R.drawable.encore_icon_arrow_left, Color.WHITE, 24, v -> a.closePage());
        top.addView(back);
        View flexTop = new View(a);
        top.addView(flexTop, new LinearLayout.LayoutParams(0, 1, 1f));
        top.addView(UiKit.tapIcon(a, R.drawable.encore_icon_more_android, Color.WHITE, 22, v -> showPageMenu()));
        header.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout hero = new LinearLayout(a);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.BOTTOM);
        cover = new ImageView(a);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        cover.setElevation(a.dp(8));
        UiKit.round(a, cover, KIND_ARTIST.equals(kind) ? 64f : 6f);
        hero.addView(cover, new LinearLayout.LayoutParams(a.dp(124), a.dp(124)));
        ArtLoader.load(a, cover, this.artUrl);

        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(a.dp(14), 0, 0, 0);
        labelTv = UiKit.tv(a, kindLabel(), 11.5f, Color.WHITE, Fonts.uiBold());
        labelTv.setLetterSpacing(0.06f);
        info.addView(labelTv);
        titleTv = UiKit.tv(a, this.title, 26f, Color.WHITE, Fonts.titleXBold());
        titleTv.setMaxLines(3);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setPadding(0, a.dp(6), 0, 0);
        info.addView(titleTv);
        metaTv = UiKit.tv(a, "", 12.5f, 0xD9FFFFFF, Fonts.uiRegular());
        metaTv.setMaxLines(2);
        metaTv.setEllipsize(TextUtils.TruncateAt.END);
        metaTv.setPadding(0, a.dp(8), 0, 0);
        info.addView(metaTv);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ilp.gravity = Gravity.BOTTOM;
        hero.addView(info, ilp);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, a.dp(6), 0, 0);
        header.addView(hero, hlp);

        // Ряд действий: play / shuffle / статус загрузки
        LinearLayout actions = new LinearLayout(a);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(10));

        FrameLayout playWrap = new FrameLayout(a);
        playWrap.setBackground(UiKit.circle(UiKit.GREEN));
        ImageView playIc = new ImageView(a);
        playIc.setImageResource(R.drawable.encore_icon_play);
        playIc.setColorFilter(UiKit.ACCENT_TEXT);
        playWrap.addView(playIc, new FrameLayout.LayoutParams(a.dp(24), a.dp(24), Gravity.CENTER));
        playWrap.setClickable(true);
        playWrap.setOnClickListener(v -> {
            if (!tracks.isEmpty()) a.playFromList(tracks, 0);
        });
        actions.addView(playWrap, new LinearLayout.LayoutParams(a.dp(54), a.dp(54)));

        ImageView shuffle = UiKit.tapIcon(a, R.drawable.encore_icon_shuffle, Color.WHITE, 26, v -> a.playShuffled(tracks));
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(a.dp(42), a.dp(42));
        shlp.setMargins(a.dp(10), 0, 0, 0);
        shuffle.setAlpha(0.9f);
        actions.addView(shuffle, shlp);

        View flex = new View(a);
        actions.addView(flex, new LinearLayout.LayoutParams(0, 1, 1f));

        rightStat = UiKit.tv(a, "", 12f, UiKit.SUB, Fonts.uiBold());
        rightStat.setGravity(Gravity.END);
        actions.addView(rightStat, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(a.dp(16), 0, a.dp(16), a.dp(28));

        col.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(actions, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(listBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(col);
        root.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // цвет шапки по доминантному цвету обложки (как в Spotify)
        loadHeaderColor(this.artUrl);

        // полный профиль исполнителя / все треки альбома — до первой отрисовки,
        // чтобы не запускался старый поиск по названию
        if (KIND_ARTIST.equals(kind)) startArtistOverview();
        else if (KIND_ALBUM.equals(kind) && !this.albumUri.isEmpty()) startAlbumFetch();
        refresh();
    }

    private void loadHeaderColor(final String url) {
        if (url == null || url.isEmpty()) return;
        new Thread(() -> {
            Bitmap b = ArtLoader.getSync(a.getApplicationContext(), url);
            if (b == null) return;
            final int c = ArtLoader.dominant(b);
            a.runOnUiThread(() -> {
                if (url.equals(artUrl)) applyHeaderColor(c);
            });
        }, "sp-page-color").start();
    }

    private void applyHeaderColor(int c) {
        int top = ArtLoader.shade(c, 0.80f);
        int bottom = UiKit.blend(c, UiKit.BG, 0.88f);
        header.setBackground(UiKit.vertical(top, bottom));
    }

    private String kindLabel() {
        if (KIND_ALBUM.equals(kind)) return "Альбом";
        if (KIND_ARTIST.equals(kind)) return "Исполнитель";
        if (KIND_PLAYLIST.equals(kind)) return "Плейлист";
        return "Открытый плейлист";
    }

    /** Перечитать треки для динамических коллекций (лайки/недавние/локальные). */
    void reload() {
        if (KIND_LIKED.equals(kind)) tracks = new ArrayList<>(Store.getLiked(a));
        else if (KIND_RECENT.equals(kind)) tracks = new ArrayList<>(Store.getRecent(a));
        else if (KIND_LOCAL.equals(kind)) tracks = new ArrayList<>(a.localTracks());
        refresh();
    }

    int localCount() {
        int n = 0;
        for (Track t : tracks) if (t != null && LocalLibrary.has(a, t.id)) n++;
        return n;
    }

    void refresh() {
        a.pageBinders.clear();
        if (KIND_LIKED.equals(kind) || KIND_RECENT.equals(kind) || KIND_LOCAL.equals(kind)) reloadSilent();

        // метаданные
        StringBuilder m = new StringBuilder();
        if (KIND_ARTIST.equals(kind)) {
            if (overview != null) {
                if (overview.monthlyListeners > 0) {
                    m.append(fmtNum(overview.monthlyListeners)).append(" ")
                            .append(listenersWord(overview.monthlyListeners)).append(" в месяц");
                }
                if (overview.followers > 0) {
                    if (m.length() > 0) m.append(" · ");
                    m.append(fmtNum(overview.followers)).append(" ").append(followersWord(overview.followers));
                }
                if (m.length() == 0) m.append("Исполнитель");
            } else {
                m.append(Social.get(a).myName());
                if (tracks.size() > 0) {
                    m.append(" · ").append(tracks.size()).append(" ").append(tracksWord(tracks.size()));
                    long tot = UiKit.totalMs(tracks);
                    if (tot > 0) m.append(" · ").append(UiKit.fmtLong(tot));
                }
            }
        } else {
            if (!subtitle.isEmpty()) m.append(subtitle).append(" · ");
            m.append(Social.get(a).myName());
            if (tracks.size() > 0) {
                m.append(" · ").append(tracks.size()).append(" ").append(tracksWord(tracks.size()));
                long tot = UiKit.totalMs(tracks);
                if (tot > 0) m.append(" · ").append(UiKit.fmtLong(tot));
            } else if (!KIND_LOCAL.equals(kind)) {
                m.append(" · плейлист");
            }
        }
        metaTv.setText(m.toString());
        if (KIND_LOCAL.equals(kind)) {
            metaTv.setText("Треки на устройстве · " + tracks.size() + " " + tracksWord(tracks.size()));
        }
        if (!artUrl.isEmpty()) {
            ArtLoader.load(a, cover, artUrl);
        } else if (!tracks.isEmpty() && !tracks.get(0).art.isEmpty()) {
            ArtLoader.load(a, cover, tracks.get(0).art);
        }

        listBox.removeAllViews();
        rightStat.setText("");

        boolean artistLoading = KIND_ARTIST.equals(kind) && overview == null && overviewStarted;
        boolean albumLoading = KIND_ALBUM.equals(kind) && !albumUri.isEmpty() && albumStarted && !albumFetched;

        if (tracks.isEmpty()) {
            if (artistLoading || albumLoading) {
                TextView loading = UiKit.tv(a, artistLoading ? "Загружаем профиль исполнителя…" : "Загружаем треки альбома…",
                        15f, UiKit.SUB, Fonts.uiRegular());
                loading.setGravity(Gravity.CENTER);
                loading.setPadding(a.dp(24), a.dp(44), a.dp(24), a.dp(24));
                listBox.addView(loading, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if (fetchQuery != null && !fetchQuery.isEmpty() && !fetchedOnce) {
                fetchTracks();
            } else {
                TextView empty = UiKit.tv(a, emptyText(), 15f, UiKit.SUB, Fonts.uiRegular());
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(a.dp(24), a.dp(44), a.dp(24), a.dp(24));
                listBox.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            addStatBinder();
            return;
        }

        if (KIND_ARTIST.equals(kind)) {
            listBox.addView(UiKit.bigSectionTitle(a, "Популярные треки"));
        } else {
            LinearLayout th = new LinearLayout(a);
            th.setOrientation(LinearLayout.HORIZONTAL);
            th.setPadding(0, a.dp(4), 0, a.dp(4));
            TextView hash = UiKit.tv(a, "#", 11.5f, UiKit.SUB, Fonts.uiRegular());
            hash.setGravity(Gravity.CENTER);
            th.addView(hash, new LinearLayout.LayoutParams(a.dp(26), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView nm = UiKit.tv(a, "НАЗВАНИЕ", 11.5f, UiKit.SUB, Fonts.uiRegular());
            nm.setLetterSpacing(0.06f);
            nm.setPadding(a.dp(12), 0, 0, 0);
            th.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ImageView clk = UiKit.icon(a, R.drawable.sp_ic_clock, UiKit.SUB, 15);
            th.addView(clk, new LinearLayout.LayoutParams(a.dp(15), a.dp(15)));
            listBox.addView(th, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View div = new View(a);
            div.setBackgroundColor(UiKit.WHITE8);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dp(1));
            dlp.setMargins(0, 0, 0, a.dp(4));
            listBox.addView(div, dlp);
        }

        final boolean showAlbum = !KIND_ALBUM.equals(kind);
        for (int i = 0; i < tracks.size(); i++) {
            final int idx = i;
            final Track t = tracks.get(i);
            View row = UiKit.trackRow(a, t, String.valueOf(i + 1), showAlbum, a.pageBinders,
                    v -> a.playFromList(tracks, idx),
                    v -> {
                        if (userPlaylistId != null) {
                            String[] opts = { "Убрать из плейлиста", "Добавить в другой плейлист", Store.isLiked(a, t.id) ? "Убрать лайк" : "Мне нравится" };
                            new android.app.AlertDialog.Builder(a)
                                    .setTitle(t.title)
                                    .setItems(opts, (d, w) -> {
                                        if (w == 0) {
                                            UserPlaylists.removeTrack(a, userPlaylistId, t.id);
                                            tracks.remove(t);
                                            if (a.social != null) a.social.publishProfile();
                                            a.refreshHome();
                                            refresh();
                                        } else if (w == 1) {
                                            a.openAddToPlaylistDialog(t);
                                        } else {
                                            a.toggleLikeTrack(t);
                                        }
                                    }).show();
                            return true;
                        }
                        boolean nowLiked = a.toggleLikeTrack(t);
                        a.toast(nowLiked ? "Добавлено в «Мне нравится»" : "Удалено из «Мне нравится»");
                        if (KIND_LIKED.equals(kind) || KIND_LOCAL.equals(kind)) reload();
                        return true;
                    });
            listBox.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // дискография исполнителя (из queryArtistOverview)
        if (KIND_ARTIST.equals(kind) && overview != null) {
            addReleases("Альбомы", overview.albums);
            addReleases("Синглы и EP", overview.singles);
            addReleases("Сборники", overview.compilations);
        }
        addStatBinder();
    }

    /** Горизонтальная полка релизов (альбомы / синглы / сборники) на странице исполнителя. */
    private void addReleases(String heading, List<SpotifyApi.Release> list) {
        if (list == null || list.isEmpty()) return;
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, a.dp(22), 0, 0);
        listBox.addView(UiKit.sectionHeader(a, heading, null, null), hlp);
        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(10), 0, 0);
        final int w = 140;
        final String artistName = overview != null && overview.name != null && !overview.name.isEmpty() ? overview.name : title;
        for (final SpotifyApi.Release r : list) {
            if (r == null || r.name.isEmpty()) continue;
            StringBuilder sub = new StringBuilder();
            if (r.year > 0) sub.append(r.year);
            if (r.trackCount > 0) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(r.trackCount).append(" ").append(tracksWord(r.trackCount));
            }
            View card = UiKit.coverCard(a, r.art, r.name, sub.toString(), w,
                    v -> a.openAlbumPage(r.name, artistName, r.art, new ArrayList<>(), r.uri));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(12), 0);
            row.addView(card, lp);
        }
        hsv.addView(row);
        listBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** Полный профиль исполнителя из Spotify: сначала мгновенно из кэша ArtistPreloader, затем обновляем. */
    private void startArtistOverview() {
        if (overviewStarted || overview != null) return;
        SpotifyApi.ArtistOverview cached = ArtistPreloader.getCached(a, title);
        if (cached != null) {
            overview = cached;
            if (cached.avatar != null && !cached.avatar.isEmpty()) {
                artUrl = cached.avatar;
                ArtLoader.load(a, cover, artUrl);
                loadHeaderColor(artUrl);
            }
            if (!cached.topTracks.isEmpty()) tracks = new ArrayList<>(cached.topTracks);
            refresh();
            return;
        }
        final String token = a.authToken;
        if (token == null || token.isEmpty()) {
            // токен ещё не пойман WebView (первые секунды после запуска) — попробуем позже
            scheduleArtistRetry();
            return;
        }
        overviewStarted = true;
        new Thread(() -> {
            SpotifyApi.ArtistOverview ov = null;
            boolean authErr = false;
            try {
                String uri = artistUri;
                if (uri.isEmpty()) {
                    // профиль открыт по имени (полки «Твои исполнители», поиск) — находим uri артиста
                    SpotifyApi.Results r = SpotifyApi.search(title, token);
                    for (SpotifyApi.Item it : r.artists) {
                        if (it.uri != null && it.uri.startsWith("spotify:artist:")) { uri = it.uri; break; }
                    }
                }
                if (!uri.isEmpty()) ov = SpotifyApi.artistOverview(uri, token);
            } catch (SpotifyApi.AuthException ae) {
                authErr = true;
            } catch (Throwable e) {
                Log.w("SpicyPlayer", "artistOverview: " + e);
            }
            final SpotifyApi.ArtistOverview res = ov;
            final boolean ae = authErr;
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                overviewStarted = false;
                if (ae) a.onTokenExpired();
                if (res != null) {
                    overview = res;
                    ArtistPreloader.putCache(a, title, res);
                    if (res.avatar != null && !res.avatar.isEmpty()) {
                        artUrl = res.avatar;
                        ArtLoader.load(a, cover, artUrl);
                        loadHeaderColor(artUrl);
                    }
                    if (!res.topTracks.isEmpty()) tracks = new ArrayList<>(res.topTracks);
                    refresh();
                } else {
                    // не вышло — остаёмся на известных треках или старом поиске по имени
                    refresh();
                }
            });
        }, "sp-artist").start();
    }

    /** Если токен появился позже открытия страницы — догружаем профиль (до ~30 с попыток). */
    private void scheduleArtistRetry() {
        if (overviewRetries >= 20) return;
        overviewRetries++;
        a.ui.postDelayed(() -> {
            if (!a.isPageOpen(this) || overview != null || overviewStarted) return;
            String token = a.authToken;
            if (token != null && !token.isEmpty()) startArtistOverview();
            else scheduleArtistRetry();
        }, 1500);
    }

    private void scheduleAlbumRetry() {
        if (albumRetries >= 20) return;
        albumRetries++;
        a.ui.postDelayed(() -> {
            if (!a.isPageOpen(this) || albumFetched || albumStarted) return;
            String token = a.authToken;
            if (token != null && !token.isEmpty()) startAlbumFetch();
            else scheduleAlbumRetry();
        }, 1500);
    }

    /** Все треки альбома из Spotify по albumUri (queryAlbumTracks). */
    private void startAlbumFetch() {
        if (albumStarted || albumFetched) return;
        if (albumUri.isEmpty()) return;
        final String token = a.authToken;
        if (token == null || token.isEmpty()) {
            scheduleAlbumRetry();
            return;
        }
        albumStarted = true;
        new Thread(() -> {
            List<Track> list = null;
            boolean authErr = false;
            try {
                list = SpotifyApi.albumTracks(albumUri, token, artUrl);
            } catch (SpotifyApi.AuthException ae) {
                authErr = true;
            } catch (Throwable e) {
                Log.w("SpicyPlayer", "albumTracks: " + e);
            }
            final List<Track> res = list;
            final boolean ae = authErr;
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                albumStarted = false;
                albumFetched = true;
                if (ae) a.onTokenExpired();
                if (res != null && !res.isEmpty()) tracks = new ArrayList<>(res);
                refresh();
            });
        }, "sp-album").start();
    }

    private void reloadSilent() {
        if (KIND_LIKED.equals(kind)) {
            tracks = new ArrayList<>(Store.getLiked(a));
        } else if (KIND_RECENT.equals(kind)) {
            tracks = new ArrayList<>(Store.getRecent(a));
        } else if (KIND_LOCAL.equals(kind)) {
            tracks = new ArrayList<>(a.localTracks());
        }
    }

    private void addStatBinder() {
        Runnable r = () -> {
            if (tracks.isEmpty()) {
                rightStat.setText("");
                return;
            }
            int loc = localCount();
            if (loc >= tracks.size()) {
                rightStat.setText("✓ " + loc + " из " + tracks.size() + " на устройстве");
                rightStat.setTextColor(UiKit.GREEN);
            } else {
                rightStat.setText("На устройстве: " + loc + " из " + tracks.size());
                rightStat.setTextColor(UiKit.SUB);
            }
        };
        a.pageBinders.add(r);
        r.run();
    }

    private void fetchTracks() {
        if (fetchStarted) return;
        fetchStarted = true;
        TextView loading = UiKit.tv(a, "Загружаем треки…", 15f, UiKit.SUB, Fonts.uiRegular());
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(a.dp(24), a.dp(44), a.dp(24), a.dp(24));
        listBox.removeAllViews();
        listBox.addView(loading);
        a.fetchTracks(fetchQuery, fetchMust, list -> {
            fetchStarted = false;
            fetchedOnce = true;
            if (list != null && !list.isEmpty()) {
                tracks = new ArrayList<>(list);
                // подтянуть обложку из треков, если у страницы её не было
                String art = artUrl.isEmpty() ? (tracks.get(0).art == null ? "" : tracks.get(0).art) : artUrl;
                if (!art.isEmpty()) {
                    final String u = art;
                    new Thread(() -> {
                        Bitmap b = ArtLoader.getSync(a.getApplicationContext(), u);
                        if (b != null) {
                            int c = ArtLoader.dominant(b);
                            a.runOnUiThread(() -> applyHeaderColor(c));
                        }
                    }, "sp-page-color2").start();
                }
            }
            refresh();
        });
    }

    private static String tracksWord(int n) {
        return plural(n, "трек", "трека", "треков");
    }

    private static String listenersWord(long n) {
        return plural(n, "слушатель", "слушателя", "слушателей");
    }

    private static String followersWord(long n) {
        return plural(n, "подписчик", "подписчика", "подписчиков");
    }

    private static String plural(long n, String one, String few, String many) {
        int m100 = (int) (n % 100), m10 = (int) (n % 10);
        if (m100 >= 11 && m100 <= 14) return many;
        if (m10 == 1) return one;
        if (m10 >= 2 && m10 <= 4) return few;
        return many;
    }

    /** 859471 → «859 471». */
    private static String fmtNum(long n) {
        String s = String.valueOf(n);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) sb.append(' ');
            sb.append(s.charAt(i));
        }
        return sb.toString();
    }

    private void showPageMenu() {
        List<String> opts = new ArrayList<>();
        opts.add("Экспортировать список");
        opts.add("Скачать всё для оффлайна");
        if (userPlaylistId != null) opts.add("Удалить плейлист");
        new android.app.AlertDialog.Builder(a)
                .setTitle(title)
                .setItems(opts.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        a.openExportPlaylistDialog(title, tracks);
                    } else if (which == 1) {
                        if (!a.isOnline()) { a.toast("Нет интернета для загрузки"); return; }
                        int added = DeviceSync.get(a).downloadTracks(tracks);
                        a.toast(added > 0 ? ("Добавлено в загрузку: " + added) : "Все треки уже на устройстве");
                    } else if (which == 2 && userPlaylistId != null) {
                        UserPlaylists.delete(a, userPlaylistId);
                        if (a.social != null) a.social.publishProfile();
                        a.refreshHome();
                        a.toast("Плейлист удалён");
                        a.closePage();
                    }
                })
                .show();
    }

    private String emptyText() {
        if (KIND_LIKED.equals(kind)) return "Отмечайте треки значком ♥ — они появятся здесь";
        if (KIND_RECENT.equals(kind)) return "Здесь появятся треки, которые вы слушаете";
        if (KIND_LOCAL.equals(kind)) return "Треков на устройстве пока нет";
        if (KIND_ARTIST.equals(kind)) return "Треки исполнителя не найдены";
        return "Треков нет";
    }
}
