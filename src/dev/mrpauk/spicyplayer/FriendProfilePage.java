package dev.mrpauk.spicyplayer;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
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
import java.util.List;

/** Полноэкранный профиль друга — визуально повторяет вкладку «Профиль» пользователя (FriendsScreen). */
final class FriendProfilePage {

    private final MainActivity a;
    final FrameLayout root;
    final String friendId;
    private final LinearLayout body;
    private String lastSig = "";
    private final java.util.Map<String, String> dzAvatars = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> dzRequested = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    FriendProfilePage(MainActivity a, String friendId) {
        this.a = a;
        this.friendId = friendId;

        root = new FrameLayout(a);
        root.setBackgroundColor(UiKit.BG);
        root.setClickable(true);

        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.BG);

        // Верхняя панель — в том же стиле, что и «Профиль» пользователя
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(a.dp(8), a.dp(10), a.dp(10), a.dp(2));
        top.addView(UiKit.tapIcon(a, R.drawable.encore_icon_arrow_left, UiKit.TEXT, 24, v -> a.closeFriendProfile()));
        TextView hdr = UiKit.tv(a, "Профиль", 24f, UiKit.TEXT, Fonts.titleXBold());
        hdr.setPadding(a.dp(6), 0, 0, 0);
        top.addView(hdr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(UiKit.tapIcon(a, R.drawable.encore_icon_more_android, UiKit.TEXT, 22, v -> showMenu()));
        page.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(32));
        sv.addView(body);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        refresh(true);
    }

    private Social.Friend findFriend() {
        for (Social.Friend f : Social.get(a).friends()) {
            if (friendId.equals(f.id)) return f;
        }
        return null;
    }

    void refresh(boolean force) {
        final Social.Friend f = findFriend();
        if (f == null) {
            if (force) a.closeFriendProfile();
            return;
        }
        final Social.Presence p = f.presence;
        final Social.FriendProfile fp = f.profile;
        boolean online = p != null && p.online();
        String sig = f.id + "|" + f.name + "|" + online + "|"
                + (p == null ? "" : (p.playing + "|" + p.room + "|" + (p.track == null ? "" : p.track.id)))
                + "|" + (fp == null ? "null" : (fp.updatedAt + "|" + fp.avatarColor + "|" + fp.avatarB64.length()
                + "|" + fp.showTaste + "|" + fp.showPlaylists + "|" + fp.topArtists.size() + "|" + fp.playlists.size()));
        if (!force && sig.equals(lastSig)) return;
        lastSig = sig;

        body.removeAllViews();
        final String dName = (f.name == null || f.name.isEmpty()) ? Social.formatId(f.id) : f.name;
        final Social s = Social.get(a);

        // ---- Шапка профиля: один-в-один как у пользователя (аватар 68dp + кружочек + ник + ID + статы + ряд кнопок)
        LinearLayout prof = card();
        LinearLayout profHead = new LinearLayout(a);
        profHead.setOrientation(LinearLayout.HORIZONTAL);
        profHead.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout avWrap = new FrameLayout(a);
        FriendsScreen.bindFriendAvatar(a, avWrap, dName, f, 68, UiKit.ELEV, true, online);
        profHead.addView(avWrap, new LinearLayout.LayoutParams(a.dp(68), a.dp(68)));

        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(a.dp(14), 0, 0, 0);

        TextView nameTv = UiKit.tv(a, dName, 22f, UiKit.TEXT, Fonts.titleXBold());
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(nameTv);

        TextView idTv = UiKit.tv(a, "ID: " + Social.formatId(f.id), 13f, UiKit.GREEN, Fonts.uiBold());
        idTv.setPadding(0, a.dp(2), 0, 0);
        idTv.setClickable(true);
        idTv.setOnClickListener(v -> copyFriendId(f.id));
        info.addView(idTv);

        int plCount = (fp != null && fp.showPlaylists) ? fp.playlists.size() : 0;
        String stPart = online
                ? ((p.room != null && !p.room.isEmpty()) ? "в сети · в группе" : "в сети")
                : "не в сети";
        String statsText = (fp != null && fp.showPlaylists)
                ? (plCount + " " + UiKit.plural(plCount, "плейлист", "плейлиста", "плейлистов") + " · " + stPart)
                : stPart;
        TextView statsTv = UiKit.tv(a, statsText, 12.5f, online ? UiKit.TEXT : UiKit.SUB, Fonts.uiRegular());
        statsTv.setPadding(0, a.dp(3), 0, 0);
        info.addView(statsTv);
        profHead.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        prof.addView(profHead);

        HorizontalScrollView actScroll = new HorizontalScrollView(a);
        actScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout profRow = new LinearLayout(a);
        profRow.setOrientation(LinearLayout.HORIZONTAL);
        profRow.setPadding(0, a.dp(12), 0, 0);
        profRow.addView(btn("Пригласить слушать", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
            if (s.inviteToGroup(f.id)) a.toast("Приглашение отправлено: " + dName);
        }));
        addBtnWithGap(profRow, btn("Blend", UiKit.WHITE12, UiKit.TEXT, () -> createBlend(f)));
        addBtnWithGap(profRow, btn("Трек", UiKit.WHITE12, UiKit.TEXT, () -> a.friends.pickTrackFor(f)));
        addBtnWithGap(profRow, btn("Плейлист", UiKit.WHITE12, UiKit.TEXT, () -> a.friends.pickPlaylistFor(f)));
        actScroll.addView(profRow);
        prof.addView(actScroll);
        body.addView(prof, cardLp());

        // ---- Сейчас слушает (компактная карточка в том же стиле)
        if (online && p.track != null && p.track.id != null && !p.track.id.isEmpty()) {
            final Track tr = p.track;
            LinearLayout nowCard = card();
            nowCard.addView(sectionTitle(p.playing ? "Сейчас слушает" : "На паузе"));
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, a.dp(10), 0, 0);
            row.setClickable(true);
            row.setOnClickListener(v -> {
                List<Track> one = new ArrayList<>();
                one.add(tr);
                a.playFromList(one, 0);
            });
            ImageView art = new ImageView(a);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
            UiKit.round(a, art, Math.min(ThemeEngine.current().coverRadiusDp, 8f));
            ArtLoader.load(a, art, tr.art);
            row.addView(art, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));

            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(a.dp(12), 0, a.dp(8), 0);
            TextView tt = UiKit.tv(a, tr.title, 15f, p.playing ? UiKit.GREEN : UiKit.TEXT, Fonts.uiBold());
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tt);
            TextView ar = UiKit.tv(a, tr.artists, 12.5f, UiKit.SUB, Fonts.uiRegular());
            ar.setSingleLine(true);
            ar.setEllipsize(TextUtils.TruncateAt.END);
            ar.setPadding(0, a.dp(2), 0, 0);
            col.addView(ar);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(UiKit.icon(a, R.drawable.encore_icon_play, UiKit.GREEN, 22));
            nowCard.addView(row);
            body.addView(nowCard, cardLp());
        }

        if (fp == null) {
            LinearLayout wait = card();
            wait.addView(UiKit.tv(a, "Профиль друга (аватарка, вкусы и плейлисты) загрузится автоматически, когда он выйдет в сеть.",
                    13f, UiKit.SUB, Fonts.uiRegular()));
            body.addView(wait, cardLp());
            return;
        }

        // ---- Вкусы: как у пользователя — вне карточки, горизонтальная карусель круглых аватарок 88dp
        LinearLayout.LayoutParams thlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        thlp.setMargins(0, a.dp(16), 0, 0);
        body.addView(UiKit.sectionHeader(a, "Вкусы", null, null), thlp);
        if (!fp.showTaste) {
            TextView hid = UiKit.tv(a, "Скрыто настройками приватности", 12.5f, UiKit.SUB, Fonts.uiRegular());
            hid.setPadding(0, a.dp(6), 0, a.dp(2));
            body.addView(hid);
        } else if (fp.topArtists.isEmpty()) {
            TextView em = UiKit.tv(a, "Пока недостаточно прослушиваний", 12.5f, UiKit.SUB, Fonts.uiRegular());
            em.setPadding(0, a.dp(6), 0, a.dp(2));
            body.addView(em);
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, a.dp(10), 0, a.dp(2));

            for (final String arName : fp.topArtists) {
                LinearLayout aCard = new LinearLayout(a);
                aCard.setOrientation(LinearLayout.VERTICAL);
                aCard.setGravity(Gravity.CENTER_HORIZONTAL);
                aCard.setClickable(true);
                aCard.setOnClickListener(v -> a.openArtistPage(arName, "", new ArrayList<>()));

                SpotifyApi.ArtistOverview ov = ArtistPreloader.getCached(a, arName);
                String avatarUrl = (ov != null && ov.avatar != null && !ov.avatar.isEmpty()) ? ov.avatar : "";
                if (avatarUrl.isEmpty()) {
                    String dz = dzAvatars.get(arName.toLowerCase());
                    if (dz != null && !dz.isEmpty()) avatarUrl = dz;
                    else fetchArtistAvatarAsync(arName);
                }
                if (!avatarUrl.isEmpty()) {
                    ImageView iv = new ImageView(a);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setBackgroundColor(UiKit.ART_PLACEHOLDER);
                    UiKit.round(a, iv, 44f);
                    aCard.addView(iv, new LinearLayout.LayoutParams(a.dp(88), a.dp(88)));
                    ArtLoader.load(a, iv, avatarUrl);
                } else {
                    int col = Social.AVATAR_COLORS[Math.abs(arName.hashCode()) % Social.AVATAR_COLORS.length];
                    String ini = arName.trim().isEmpty() ? "?" : arName.trim().substring(0, 1).toUpperCase();
                    TextView av = UiKit.tv(a, ini, 28f, Color.WHITE, Fonts.titleXBold());
                    av.setGravity(Gravity.CENTER);
                    av.setBackground(UiKit.circle(col));
                    aCard.addView(av, new LinearLayout.LayoutParams(a.dp(88), a.dp(88)));
                }

                TextView nm = UiKit.tv(a, arName, 13f, UiKit.TEXT, Fonts.uiBold());
                nm.setSingleLine(true);
                nm.setEllipsize(TextUtils.TruncateAt.END);
                nm.setGravity(Gravity.CENTER);
                nm.setPadding(0, a.dp(7), 0, 0);
                aCard.addView(nm, new LinearLayout.LayoutParams(a.dp(92), ViewGroup.LayoutParams.WRAP_CONTENT));

                TextView sub = UiKit.tv(a, UiKit.artistSub(ov, true), 11.5f, UiKit.SUB, Fonts.uiRegular());
                sub.setGravity(Gravity.CENTER);
                sub.setPadding(0, a.dp(2), 0, 0);
                aCard.addView(sub);

                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.setMargins(0, 0, a.dp(12), 0);
                row.addView(aCard, clp);
            }
            hsv.addView(row);
            body.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // ---- Плейлисты: как у пользователя — вне карточки, горизонтальная карусель coverCard 132dp
        LinearLayout.LayoutParams phlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        phlp.setMargins(0, a.dp(18), 0, 0);
        body.addView(UiKit.sectionHeader(a, "Плейлисты", null, null), phlp);
        if (!fp.showPlaylists) {
            TextView hid = UiKit.tv(a, "Скрыто настройками приватности", 12.5f, UiKit.SUB, Fonts.uiRegular());
            hid.setPadding(0, a.dp(6), 0, a.dp(4));
            body.addView(hid);
        } else if (fp.playlists.isEmpty()) {
            TextView em = UiKit.tv(a, "Публичных плейлистов пока нет", 12.5f, UiKit.SUB, Fonts.uiRegular());
            em.setPadding(0, a.dp(6), 0, a.dp(4));
            body.addView(em);
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, a.dp(10), 0, a.dp(2));
            int w = 132;
            for (final UserPlaylists.Playlist pl : fp.playlists) {
                String sub = pl.isBlend
                        ? ("Blend · " + pl.tracks.size() + " " + UiKit.tracksWord(pl.tracks.size()))
                        : (pl.tracks.size() + " " + UiKit.tracksWord(pl.tracks.size()));
                View c = UiKit.coverCard(a, pl.coverArt(), pl.name, sub, w, v -> {
                    a.openPage(new CollectionPage(a, CollectionPage.KIND_PLAYLIST, pl.name, "От " + dName, pl.coverArt(), pl.tracks, null, null));
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, a.dp(12), 0);
                row.addView(c, lp);
            }
            hsv.addView(row);
            body.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void fetchArtistAvatarAsync(final String arName) {
        if (arName == null || arName.trim().isEmpty()) return;
        final String key = arName.trim().toLowerCase();
        if (!dzRequested.add(key)) return;
        new Thread(() -> {
            try {
                // Сначала пробуем Spotify (если есть токен), затем Deezer (без токена)
                String url = "";
                String tok = a.authToken;
                if (tok != null && !tok.isEmpty()) {
                    try {
                        SpotifyApi.Results r = SpotifyApi.search(arName, tok);
                        if (r != null && r.artists != null) {
                            for (SpotifyApi.Item ai : r.artists) {
                                if (ai != null && ai.art != null && !ai.art.isEmpty()) {
                                    url = ai.art;
                                    break;
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                if (url.isEmpty()) {
                    java.util.List<Track> found = Recs.searchDeezer(arName, 3);
                    for (Track t : found) {
                        if (t != null && t.art != null && !t.art.isEmpty()) { url = t.art; break; }
                    }
                }
                if (!url.isEmpty()) {
                    dzAvatars.put(key, url);
                    a.runOnUiThread(() -> refresh(true));
                }
            } catch (Throwable ignored) {}
        }, "sp-friend-art").start();
    }

    private void copyFriendId(String id) {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("SpicyPlayer ID", Social.formatId(id)));
            a.toast("ID скопирован");
        } catch (Throwable ignored) {}
    }

    private void createBlend(Social.Friend f) {
        UserPlaylists.Playlist pl = Social.get(a).buildBlend(f);
        if (pl == null) { a.toast("Недостаточно треков для Blend"); return; }
        a.refreshHome();
        a.toast("Создан Blend · совпадение " + pl.blendMatchPct + "%");
        a.openUserPlaylist(pl);
    }

    private void showMenu() {
        final Social.Friend f = findFriend();
        if (f == null) return;
        String[] opts = { "Создать Blend", "Отправить трек", "Отправить плейлист", "Удалить из друзей" };
        new AlertDialog.Builder(a)
                .setTitle(f.name == null || f.name.isEmpty() ? Social.formatId(f.id) : f.name)
                .setItems(opts, (d, w) -> {
                    if (w == 0) createBlend(f);
                    else if (w == 1) a.friends.pickTrackFor(f);
                    else if (w == 2) a.friends.pickPlaylistFor(f);
                    else {
                        new AlertDialog.Builder(a)
                                .setTitle("Удалить из друзей?")
                                .setMessage("Убрать " + (f.name == null || f.name.isEmpty() ? Social.formatId(f.id) : f.name) + " из списка друзей?")
                                .setPositiveButton("Удалить", (d2, w2) -> {
                                    Social.get(a).removeFriend(f.id);
                                    a.toast("Удалён из друзей");
                                    a.closeFriendProfile();
                                })
                                .setNegativeButton("Отмена", null)
                                .show();
                    }
                })
                .show();
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(UiKit.gd(a, UiKit.ELEV, ThemeEngine.current().cardRadiusDp));
        c.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, a.dp(10), 0, 0);
        return lp;
    }

    private TextView sectionTitle(String s) {
        TextView t = UiKit.tv(a, s, 12f, UiKit.SUB, Fonts.uiBold());
        t.setLetterSpacing(0.06f);
        return t;
    }

    private void addBtnWithGap(LinearLayout row, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(a.dp(8), 0, 0, 0);
        row.addView(v, lp);
    }

    private TextView btn(String label, int bg, int fg, Runnable r) {
        TextView t = UiKit.tv(a, label, 13f, fg, Fonts.uiBold());
        t.setBackground(UiKit.gd(a, bg, ThemeEngine.current().chipRadiusDp));
        t.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        t.setSingleLine(true);
        t.setClickable(true);
        t.setOnClickListener(v -> r.run());
        return t;
    }
}
