package dev.mrpauk.spicyplayer;

import android.app.AlertDialog;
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

/** Полноэкранный профиль друга: аватарка, статус, «Сейчас слушает», вкусы, плейлисты и действия. */
final class FriendProfilePage {

    private final MainActivity a;
    final FrameLayout root;
    final String friendId;
    private final LinearLayout body;
    private String lastSig = "";

    FriendProfilePage(MainActivity a, String friendId) {
        this.a = a;
        this.friendId = friendId;

        root = new FrameLayout(a);
        root.setBackgroundColor(UiKit.BG);
        root.setClickable(true);

        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.BG);

        // Верхняя панель
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(4));
        top.addView(UiKit.tapIcon(a, R.drawable.encore_icon_arrow_left, Color.WHITE, 24, v -> a.closeFriendProfile()));
        TextView hdr = UiKit.tv(a, "Профиль друга", 18f, UiKit.TEXT, Fonts.titleBold());
        hdr.setPadding(a.dp(6), 0, 0, 0);
        top.addView(hdr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(UiKit.tapIcon(a, R.drawable.encore_icon_more_android, Color.WHITE, 22, v -> showMenu()));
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

        // ---- Шапка профиля друга
        LinearLayout hero = card();
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout avWrap = new FrameLayout(a);
        FriendsScreen.bindFriendAvatar(a, avWrap, dName, f, 76, UiKit.ELEV, true, online);
        head.addView(avWrap, new LinearLayout.LayoutParams(a.dp(76), a.dp(76)));

        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(a.dp(14), 0, 0, 0);
        TextView nameTv = UiKit.tv(a, dName, 23f, UiKit.TEXT, Fonts.titleXBold());
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(nameTv);

        TextView idTv = UiKit.tv(a, "ID: " + Social.formatId(f.id), 12.5f, UiKit.GREEN, Fonts.uiBold());
        idTv.setPadding(0, a.dp(3), 0, 0);
        info.addView(idTv);

        String stText = online
                ? ((p.room != null && !p.room.isEmpty()) ? "в сети · в группе" : "в сети")
                : "не в сети";
        TextView stTv = UiKit.tv(a, stText, 12.5f, online ? UiKit.TEXT : UiKit.SUB, Fonts.uiRegular());
        stTv.setPadding(0, a.dp(3), 0, 0);
        info.addView(stTv);
        head.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(head);

        FlowLayout acts = new FlowLayout(a, a.dp(8), a.dp(8));
        acts.setPadding(0, a.dp(14), 0, 0);
        acts.addView(btn("Пригласить слушать", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
            if (s.inviteToGroup(f.id)) a.toast("Приглашение отправлено: " + dName);
        }));
        acts.addView(btn("Создать Blend", UiKit.WHITE12, UiKit.TEXT, () -> {
            UserPlaylists.Playlist pl = s.buildBlend(f);
            if (pl == null) { a.toast("Недостаточно треков для Blend"); return; }
            a.refreshHome();
            a.toast("Создан Blend · совпадение " + pl.blendMatchPct + "%");
            a.openUserPlaylist(pl);
        }));
        acts.addView(btn("Трек", UiKit.WHITE12, UiKit.TEXT, () -> a.friends.pickTrackFor(f)));
        acts.addView(btn("Плейлист", UiKit.WHITE12, UiKit.TEXT, () -> a.friends.pickPlaylistFor(f)));
        hero.addView(acts, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(hero, cardLp());

        // ---- Сейчас слушает
        if (online && p.track != null && p.track.id != null && !p.track.id.isEmpty()) {
            final Track tr = p.track;
            LinearLayout nowCard = card();
            nowCard.addView(sectionTitle(p.playing ? "СЕЙЧАС СЛУШАЕТ" : "НА ПАУЗЕ"));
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
            row.addView(art, new LinearLayout.LayoutParams(a.dp(52), a.dp(52)));

            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(a.dp(12), 0, a.dp(8), 0);
            TextView tt = UiKit.tv(a, tr.title, 15f, UiKit.GREEN, Fonts.uiBold());
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tt);
            TextView ar = UiKit.tv(a, tr.artists, 13f, UiKit.SUB, Fonts.uiRegular());
            ar.setSingleLine(true);
            ar.setEllipsize(TextUtils.TruncateAt.END);
            ar.setPadding(0, a.dp(2), 0, 0);
            col.addView(ar);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ImageView play = UiKit.icon(a, R.drawable.encore_icon_play, UiKit.GREEN, 22);
            row.addView(play);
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

        // ---- Вкусы друга
        LinearLayout tasteCard = card();
        tasteCard.addView(sectionTitle("ВКУСЫ"));
        if (!fp.showTaste) {
            TextView hid = UiKit.tv(a, "Скрыто настройками приватности", 13f, UiKit.SUB, Fonts.uiRegular());
            hid.setPadding(0, a.dp(8), 0, 0);
            tasteCard.addView(hid);
        } else if (fp.topArtists.isEmpty()) {
            TextView em = UiKit.tv(a, "Пока недостаточно прослушиваний", 13f, UiKit.SUB, Fonts.uiRegular());
            em.setPadding(0, a.dp(8), 0, 0);
            tasteCard.addView(em);
        } else {
            FlowLayout chips = new FlowLayout(a, a.dp(8), a.dp(8));
            chips.setPadding(0, a.dp(10), 0, 0);
            for (final String arName : fp.topArtists) {
                TextView ch = UiKit.chip(a, arName, false, 13f);
                ch.setOnClickListener(v -> a.openArtistPage(arName, "", new ArrayList<>()));
                chips.addView(ch);
            }
            tasteCard.addView(chips, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        body.addView(tasteCard, cardLp());

        // ---- Плейлисты друга
        LinearLayout plCard = card();
        plCard.addView(sectionTitle("ПЛЕЙЛИСТЫ"));
        if (!fp.showPlaylists) {
            TextView hid = UiKit.tv(a, "Скрыто настройками приватности", 13f, UiKit.SUB, Fonts.uiRegular());
            hid.setPadding(0, a.dp(8), 0, 0);
            plCard.addView(hid);
        } else if (fp.playlists.isEmpty()) {
            TextView em = UiKit.tv(a, "Публичных плейлистов пока нет", 13f, UiKit.SUB, Fonts.uiRegular());
            em.setPadding(0, a.dp(8), 0, 0);
            plCard.addView(em);
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, a.dp(10), 0, 0);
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
            plCard.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        body.addView(plCard, cardLp());
    }

    private void showMenu() {
        final Social.Friend f = findFriend();
        if (f == null) return;
        String[] opts = { "Создать Blend", "Отправить трек", "Отправить плейлист", "Удалить из друзей" };
        new AlertDialog.Builder(a)
                .setTitle(f.name == null || f.name.isEmpty() ? Social.formatId(f.id) : f.name)
                .setItems(opts, (d, w) -> {
                    if (w == 0) {
                        UserPlaylists.Playlist pl = Social.get(a).buildBlend(f);
                        if (pl == null) { a.toast("Недостаточно треков для Blend"); return; }
                        a.refreshHome();
                        a.toast("Создан Blend · совпадение " + pl.blendMatchPct + "%");
                        a.openUserPlaylist(pl);
                    } else if (w == 1) {
                        a.friends.pickTrackFor(f);
                    } else if (w == 2) {
                        a.friends.pickPlaylistFor(f);
                    } else {
                        Social.get(a).removeFriend(f.id);
                        a.toast("Удалён из друзей");
                        a.closeFriendProfile();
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
        TextView t = UiKit.tv(a, s, 11.5f, UiKit.SUB, Fonts.uiBold());
        t.setLetterSpacing(0.08f);
        return t;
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
