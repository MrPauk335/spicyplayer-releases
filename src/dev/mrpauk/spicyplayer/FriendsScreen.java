package dev.mrpauk.spicyplayer;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Вкладка «Друзья»: профиль (ID + имя), добавление друга по ID, заявки,
 * список друзей (кто что слушает; отправить трек/плейлист лично; пригласить в группу),
 * группа «слушаем вместе» (временная сессия, состав участников) и входящие.
 */
final class FriendsScreen implements Social.Listener {

    private final MainActivity a;
    final View view;
    private final ScrollView sv;
    private final View onlineDot;
    private final TextView nameTv;
    private final TextView idTv;
    private final TextView statsTv;
    private final ImageView avatarImg;
    private final TextView avatarLetter;
    private final EditText addInput;
    private final LinearLayout artistsBox, playlistsBox, reqBox, outBox, friendsBox, roomBox, inboxBox;
    private TextView connStatusTv;
    private String reqSig = "", outSig = "", frSig = "", roomSig = "", inSig = "", artSig = "", plSig = "";
    private boolean dirty = true;
    private android.graphics.Bitmap cachedAvatarBmp = null;
    private long cachedAvatarMtime = -1L;
    private static final int[] AVATAR_COLORS = {
            0xFF5E5CE6, 0xFF38BDF8, 0xFFEC4899, 0xFFF59E0B, 0xFF2E6F5E, 0xFF6B2D2D, 0xFF1ED760
    };

    FriendsScreen(MainActivity a) {
        this.a = a;
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.BG);

        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(2));
        TextView title = UiKit.tv(a, "Профиль", 27f, UiKit.TEXT, Fonts.titleXBold());
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sv = new ScrollView(a);
        sv.setFillViewport(true);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(32));

        // ---- шапка профиля: аватарка с зелёным кружком онлайна + никнейм с карандашиком + ID
        LinearLayout prof = card();
        LinearLayout profHead = new LinearLayout(a);
        profHead.setOrientation(LinearLayout.HORIZONTAL);
        profHead.setGravity(Gravity.CENTER_VERTICAL);

        android.widget.FrameLayout avWrap = new android.widget.FrameLayout(a);
        avWrap.setClickable(true);
        avWrap.setOnClickListener(v -> openAvatarMenu());
        avatarLetter = UiKit.tv(a, "С", 26f, Color.WHITE, Fonts.titleXBold());
        avatarLetter.setGravity(Gravity.CENTER);
        avatarLetter.setBackground(UiKit.circle(AVATAR_COLORS[0]));
        avWrap.addView(avatarLetter, new android.widget.FrameLayout.LayoutParams(a.dp(68), a.dp(68)));
        avatarImg = new ImageView(a);
        avatarImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        UiKit.round(a, avatarImg, 34f);
        avatarImg.setVisibility(View.GONE);
        avWrap.addView(avatarImg, new android.widget.FrameLayout.LayoutParams(a.dp(68), a.dp(68)));
        // Зелёный кружочек статуса прямо около аватарки (вместо текстовой строки «в сети»)
        onlineDot = new View(a);
        onlineDot.setBackground(UiKit.ring(UiKit.ELEV, UiKit.GREEN, 2.5f));
        android.widget.FrameLayout.LayoutParams dlp = new android.widget.FrameLayout.LayoutParams(a.dp(16), a.dp(16), Gravity.BOTTOM | Gravity.END);
        avWrap.addView(onlineDot, dlp);
        profHead.addView(avWrap, new LinearLayout.LayoutParams(a.dp(68), a.dp(68)));

        LinearLayout infoCol = new LinearLayout(a);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        infoCol.setPadding(a.dp(14), 0, 0, 0);

        LinearLayout nameRow = new LinearLayout(a);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        nameTv = UiKit.tv(a, "", 22f, UiKit.TEXT, Fonts.titleXBold());
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nameTv.setClickable(true);
        nameTv.setOnClickListener(v -> openProfileEditMenu());
        nameRow.addView(nameTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ImageView editPencil = UiKit.tapIcon(a, R.drawable.sp_ic_edit, UiKit.SUB, 16, v -> openProfileEditMenu());
        nameRow.addView(editPencil);
        infoCol.addView(nameRow);

        idTv = UiKit.tv(a, "", 13f, UiKit.GREEN, Fonts.uiBold());
        idTv.setPadding(0, a.dp(2), 0, 0);
        idTv.setClickable(true);
        idTv.setOnClickListener(v -> copyId());
        infoCol.addView(idTv);

        statsTv = UiKit.tv(a, "", 12.5f, UiKit.SUB, Fonts.uiRegular());
        statsTv.setPadding(0, a.dp(3), 0, 0);
        infoCol.addView(statsTv);
        profHead.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        prof.addView(profHead);

        android.widget.HorizontalScrollView profScroll = new android.widget.HorizontalScrollView(a);
        profScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout profRow = new LinearLayout(a);
        profRow.setOrientation(LinearLayout.HORIZONTAL);
        profRow.setPadding(0, a.dp(12), 0, 0);
        profRow.addView(btn("Поделиться ID", UiKit.WHITE12, UiKit.TEXT, this::shareId));
        LinearLayout.LayoutParams lpLink = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpLink.setMargins(a.dp(8), 0, 0, 0);
        profRow.addView(btn("Ссылка-приглашение", UiKit.GREEN, UiKit.ACCENT_TEXT, this::shareInviteLink), lpLink);
        profScroll.addView(profRow);
        prof.addView(profScroll);
        col.addView(prof, cardLp());

        connStatusTv = UiKit.tv(a, "", 12f, UiKit.AMBER, Fonts.uiRegular());
        connStatusTv.setPadding(a.dp(4), a.dp(8), 0, 0);
        connStatusTv.setVisibility(View.GONE);
        col.addView(connStatusTv);

        // ---- входящие заявки в друзья и приглашения слушать вместе (сразу наверху!)
        reqBox = new LinearLayout(a);
        reqBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(reqBox, cardLp());
        inboxBox = new LinearLayout(a);
        inboxBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(inboxBox, cardLp());

        // ---- твои вкусы: карточки любимых артистов (кликабельные профили Spotify)
        artistsBox = new LinearLayout(a);
        artistsBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(artistsBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- твои плейлисты и Blend
        playlistsBox = new LinearLayout(a);
        playlistsBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(playlistsBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- добавить друга
        LinearLayout add = card();
        add.addView(sectionTitle("Добавить друга"));
        LinearLayout addRow = new LinearLayout(a);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        addRow.setPadding(0, a.dp(8), 0, 0);
        addInput = input("ID друга, напр. ABCD-EFGH", true);
        addInput.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(9)});
        addRow.addView(addInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView bAdd = btn("Добавить", UiKit.GREEN, UiKit.ACCENT_TEXT, this::doAddFriend);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(a.dp(8), 0, 0, 0);
        addRow.addView(bAdd, alp);
        add.addView(addRow);
        outBox = new LinearLayout(a);
        outBox.setOrientation(LinearLayout.VERTICAL);
        add.addView(outBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(add, cardLp());

        // ---- динамические секции
        friendsBox = new LinearLayout(a);
        friendsBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(friendsBox, cardLp());
        roomBox = new LinearLayout(a);
        roomBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(roomBox, cardLp());

        sv.addView(col);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        view = page;
        refresh();
    }

    // ------------------------------------------------------------ helpers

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

    private TextView btn(String label, int bg, int fg, Runnable r) {
        TextView t = UiKit.tv(a, label, 13f, fg, Fonts.uiBold());
        t.setBackground(UiKit.gd(a, bg, ThemeEngine.current().chipRadiusDp));
        t.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        t.setSingleLine(true);
        t.setClickable(true);
        t.setOnClickListener(v -> { try { r.run(); } catch (Throwable e) { a.toast("Ошибка: " + e); } });
        return t;
    }

    private EditText input(String hint, boolean caps) {
        EditText e = new EditText(a);
        e.setHint(hint);
        e.setHintTextColor(UiKit.HINT);
        e.setTextColor(UiKit.TEXT);
        e.setTextSize(14f);
        e.setTypeface(Fonts.uiRegular());
        e.setBackground(UiKit.gd(a, UiKit.CARD, 12f));
        e.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        int type = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        if (caps) type |= InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS;
        e.setInputType(type);
        e.setSingleLine(true);
        return e;
    }

    // ------------------------------------------------------------ actions

    private void editName() {
        final EditText et = new EditText(a);
        et.setHintTextColor(UiKit.HINT);
        et.setTextColor(UiKit.TEXT);
        et.setHint("Как тебя показывать друзьям");
        et.setText(Social.get(a).myName());
        et.setSingleLine(true);
        int pad = a.dp(16);
        android.widget.FrameLayout wrap = new android.widget.FrameLayout(a);
        wrap.setPadding(pad, a.dp(8), pad, 0);
        wrap.addView(et);
        new AlertDialog.Builder(a)
                .setTitle("Имя в профиле")
                .setView(wrap)
                .setPositiveButton("Сохранить", (d, w) -> {
                    Social.get(a).setName(et.getText().toString());
                    refresh();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void copyId() {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("SpicyPlayer ID", Social.formatId(Social.get(a).myId())));
            a.toast("ID скопирован");
        } catch (Throwable e) {
            a.toast("Не удалось скопировать");
        }
    }

    private void shareId() {
        try {
            String id = Social.formatId(Social.get(a).myId());
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, "Добавь меня в SpicyPlayer — мой ID: " + id + " (Профиль → Добавить друга)");
            Intent chooser = Intent.createChooser(send, "Поделиться ID");
            a.startActivity(chooser);
        } catch (Throwable ignored) {}
    }

    private void doAddFriend() {
        String raw = addInput.getText().toString();
        if (Social.normalizeId(raw).length() != 8) { a.toast("ID друга — 8 символов (ABCD-EFGH)"); return; }
        Social.get(a).addFriend(raw);
        addInput.setText("");
        refresh();
    }

    void pickTrackFor(final Social.Friend f) {
        List<Track> pool = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Track t : a.mergedLibrary()) {
            if (t != null && !t.id.isEmpty() && seen.add(t.id)) pool.add(t);
        }
        if (pool.isEmpty()) { a.toast("Нет треков в «Недавних» и «Мне нравится»"); return; }
        String[] titles = new String[pool.size()];
        for (int i = 0; i < pool.size(); i++) {
            Track t = pool.get(i);
            titles[i] = t.title + " — " + t.artists;
        }
        final List<Track> list = pool;
        new AlertDialog.Builder(a)
                .setTitle("Какой трек отправить: " + displayName(f))
                .setItems(titles, (d, which) -> {
                    Track t = list.get(which);
                    boolean ok = Social.get(a).sendTrack(f.id, t);
                    a.toast(ok ? "Отправлено: " + t.title : "Не удалось отправить (нет сети?)");
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    void pickPlaylistFor(final Social.Friend f) {
        final List<Track> liked = Store.getLiked(a);
        final List<Track> recent = Store.getRecent(a);
        final List<UserPlaylists.Playlist> mine = UserPlaylists.getAll(a);
        final List<SpotifySync.Entity> sp = new ArrayList<>();
        try {
            SpotifySync.Snapshot snap = SpotifySync.readCache(a);
            if (snap != null) for (SpotifySync.Entity e : snap.playlists) if (e.isPlaylist()) sp.add(e);
        } catch (Throwable ignored) {}
        List<String> names = new ArrayList<>();
        names.add("Мне нравится (" + liked.size() + ")");
        names.add("Недавние (" + recent.size() + ")");
        for (UserPlaylists.Playlist p : mine) names.add("Мой: " + p.name + " (" + p.tracks.size() + ")");
        for (SpotifySync.Entity e : sp) names.add("Spotify · " + e.name + (e.count > 0 ? " (" + e.count + ")" : ""));
        final String[] arr = names.toArray(new String[0]);
        final int spOffset = 2 + mine.size();
        new AlertDialog.Builder(a)
                .setTitle("Какой плейлист отправить: " + displayName(f))
                .setItems(arr, (d, which) -> {
                    if (which == 0) {
                        if (liked.isEmpty()) { a.toast("«Мне нравится» пуст"); return; }
                        boolean ok = Social.get(a).sendPlaylist(f.id, "Мне нравится", liked);
                        a.toast(ok ? "Плейлист отправлен (" + liked.size() + " " + UiKit.tracksWord(liked.size()) + ")" : "Не удалось отправить");
                    } else if (which == 1) {
                        if (recent.isEmpty()) { a.toast("«Недавние» пусты"); return; }
                        boolean ok = Social.get(a).sendPlaylist(f.id, "Недавние", recent);
                        a.toast(ok ? "Плейлист отправлен (" + recent.size() + " " + UiKit.tracksWord(recent.size()) + ")" : "Не удалось отправить");
                    } else if (which < spOffset) {
                        UserPlaylists.Playlist p = mine.get(which - 2);
                        if (p.tracks.isEmpty()) { a.toast("Плейлист пуст"); return; }
                        boolean ok = Social.get(a).sendPlaylist(f.id, p.name, p.tracks);
                        a.toast(ok ? "Плейлист отправлен (" + p.tracks.size() + " " + UiKit.tracksWord(p.tracks.size()) + ")" : "Не удалось отправить");
                    } else {
                        final SpotifySync.Entity e = sp.get(which - spOffset);
                        final String token = a.authToken;
                        if (token == null || token.isEmpty()) { a.toast("Нужен вход в Spotify (токен ещё не получен)"); return; }
                        new Thread(() -> {
                            String err = null;
                            int n = 0;
                            try {
                                List<Track> tracks = SpotifySync.playlistTracks(e.uri, token, 100);
                                n = tracks.size();
                                if (tracks.isEmpty()) err = "Плейлист пуст или недоступен";
                                else if (!Social.get(a).sendPlaylist(f.id, e.name, tracks)) err = "Не удалось отправить (нет сети?)";
                            } catch (Throwable ex) {
                                err = "Ошибка Spotify: " + ex.getMessage();
                            }
                            final String ferr = err;
                            final int fn = n;
                            a.runOnUiThread(() -> a.toast(ferr == null ? "Плейлист «" + e.name + "» отправлен (" + fn + " " + UiKit.tracksWord(fn) + ")" : ferr));
                        }, "SpicySharePl").start();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void openAvatarMenu() {
        String[] opts = { "Выбрать фото из галереи", "Сменить цвет аватарки", "Убрать фото" };
        new AlertDialog.Builder(a)
                .setTitle("Аватарка профиля")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        a.pickProfileAvatar();
                    } else if (which == 1) {
                        android.content.SharedPreferences sp = a.getSharedPreferences("sp_social", Context.MODE_PRIVATE);
                        int next = (sp.getInt("avatar_color_idx", 0) + 1) % AVATAR_COLORS.length;
                        sp.edit().putInt("avatar_color_idx", next).apply();
                        java.io.File f = new java.io.File(a.getFilesDir(), "profile_avatar.jpg");
                        if (f.exists()) f.delete();
                        updateAvatarView(Social.get(a).myName());
                        Social.get(a).publishProfile();
                    } else {
                        java.io.File f = new java.io.File(a.getFilesDir(), "profile_avatar.jpg");
                        if (f.exists()) f.delete();
                        updateAvatarView(Social.get(a).myName());
                        Social.get(a).publishProfile();
                        a.toast("Фото сброшено");
                    }
                })
                .show();
    }

    private void updateAvatarView(String name) {
        java.io.File f = new java.io.File(a.getFilesDir(), "profile_avatar.jpg");
        if (f.exists() && f.length() > 0) {
            long mt = f.lastModified();
            if (cachedAvatarBmp == null || cachedAvatarMtime != mt) {
                cachedAvatarBmp = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
                cachedAvatarMtime = mt;
            }
            if (cachedAvatarBmp != null) {
                avatarImg.setImageBitmap(cachedAvatarBmp);
                avatarImg.setVisibility(View.VISIBLE);
                avatarLetter.setVisibility(View.GONE);
                return;
            }
        }
        cachedAvatarBmp = null;
        cachedAvatarMtime = -1L;
        avatarImg.setVisibility(View.GONE);
        avatarLetter.setVisibility(View.VISIBLE);
        avatarLetter.setText(initial(name));
        int idx = a.getSharedPreferences("sp_social", Context.MODE_PRIVATE).getInt("avatar_color_idx", 0);
        int col = AVATAR_COLORS[Math.abs(idx) % AVATAR_COLORS.length];
        avatarLetter.setBackground(UiKit.circle(col));
        double lum = (0.299 * Color.red(col) + 0.587 * Color.green(col) + 0.114 * Color.blue(col)) / 255.0;
        avatarLetter.setTextColor(lum > 0.65 ? UiKit.BLACK : Color.WHITE);
    }

    /** Горизонтальная карусель карточек любимых исполнителей (тап открывает профиль артиста Spotify). */
    private void renderTopArtists() {
        List<TasteProfile.ArtistScore> top = TasteProfile.topArtists(a, 10);
        StringBuilder sig = new StringBuilder();
        for (TasteProfile.ArtistScore s : top) sig.append(s.name).append('|').append(s.trackCount).append(';');
        if (sig.toString().equals(artSig) && !dirty) return;
        artSig = sig.toString();
        artistsBox.removeAllViews();
        if (top.isEmpty()) return;

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, a.dp(16), 0, 0);
        artistsBox.addView(UiKit.sectionHeader(a, "Твои вкусы", null, null), hlp);

        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(10), 0, a.dp(2));

        List<Track> all = a.mergedLibrary();
        for (final TasteProfile.ArtistScore ar : top) {
            LinearLayout card = new LinearLayout(a);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setClickable(true);
            card.setOnClickListener(v -> {
                List<Track> known = new ArrayList<>();
                for (Track t : all) if (t != null && ar.name.equalsIgnoreCase(t.artistMain())) known.add(t);
                a.openArtistPage(ar.name, ar.art, known);
            });

            SpotifyApi.ArtistOverview ov = ArtistPreloader.getCached(a, ar.name);
            final String avatarUrl = (ov != null && ov.avatar != null && !ov.avatar.isEmpty()) ? ov.avatar : ar.art;
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundColor(UiKit.ART_PLACEHOLDER);
            UiKit.round(a, iv, 44f);
            card.addView(iv, new LinearLayout.LayoutParams(a.dp(88), a.dp(88)));
            ArtLoader.load(a, iv, avatarUrl);

            TextView nm = UiKit.tv(a, ar.name, 13f, UiKit.TEXT, Fonts.uiBold());
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            nm.setGravity(Gravity.CENTER);
            nm.setPadding(0, a.dp(7), 0, 0);
            card.addView(nm, new LinearLayout.LayoutParams(a.dp(92), ViewGroup.LayoutParams.WRAP_CONTENT));

            String subTxt = UiKit.artistSub(ov, true);
            TextView sub = UiKit.tv(a, subTxt, 11.5f, UiKit.SUB, Fonts.uiRegular());
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, a.dp(2), 0, 0);
            card.addView(sub);

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMargins(0, 0, a.dp(12), 0);
            row.addView(card, clp);
        }
        hsv.addView(row);
        artistsBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** Горизонтальная карусель плейлистов и Blend-миксов внутри Профиля. */
    private void renderProfilePlaylists(List<UserPlaylists.Playlist> myPls, SpotifySync.Snapshot spSnap) {
        StringBuilder sig = new StringBuilder();
        for (UserPlaylists.Playlist p : myPls) sig.append(p.id).append(':').append(p.tracks.size()).append(';');
        if (spSnap != null) for (SpotifySync.Entity e : spSnap.playlists) sig.append(e.uri).append(':').append(e.count).append(';');
        if (sig.toString().equals(plSig) && !dirty) return;
        plSig = sig.toString();
        playlistsBox.removeAllViews();

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, a.dp(18), 0, 0);
        playlistsBox.addView(UiKit.sectionHeader(a, "Плейлисты", "+ Создать", () -> a.openCreatePlaylistDialog(null)), hlp);

        boolean hasSp = spSnap != null && !spSnap.playlists.isEmpty();
        if (myPls.isEmpty() && !hasSp) {
            TextView empty = UiKit.tv(a, "Пока нет плейлистов — создай свой или импортируй из другого приложения.", 12.5f, UiKit.SUB, Fonts.uiRegular());
            empty.setPadding(0, a.dp(6), 0, a.dp(4));
            playlistsBox.addView(empty);
            return;
        }

        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, a.dp(10), 0, a.dp(2));
        int w = 132;
        for (final UserPlaylists.Playlist up : myPls) {
            String sub = up.isBlend ? ("Blend · " + up.blendMatchPct + "%") : (up.tracks.size() + " " + UiKit.tracksWord(up.tracks.size()));
            View c = UiKit.coverCard(a, up.coverArt(), up.name, sub, w, v -> a.openUserPlaylist(up));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(12), 0);
            row.addView(c, lp);
        }
        if (hasSp) {
            for (final SpotifySync.Entity e : spSnap.playlists) {
                String sub = e.owner.isEmpty() ? "Spotify" : e.owner;
                if (e.count > 0) sub = sub + " · " + e.count + " " + UiKit.tracksWord(e.count);
                View c = UiKit.coverCard(a, e.art, e.name, sub, w, v -> a.openSpotifyPlaylist(e));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 0, a.dp(12), 0);
                row.addView(c, lp);
            }
        }
        hsv.addView(row);
        playlistsBox.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    static void bindFriendAvatar(MainActivity a, android.widget.FrameLayout wrap, String name,
                                 Social.Friend f, int sizeDp, int dotBg, boolean showDot, boolean online) {
        wrap.removeAllViews();
        int px = a.dp(sizeDp);
        Social.FriendProfile fp = f == null ? null : f.profile;
        if (fp != null && fp.avatarBmp != null && !fp.avatarBmp.isRecycled()) {
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(fp.avatarBmp);
            UiKit.round(a, iv, sizeDp / 2f);
            wrap.addView(iv, new android.widget.FrameLayout.LayoutParams(px, px));
        } else {
            int col = (fp != null && fp.avatarColor != 0)
                    ? fp.avatarColor
                    : Social.AVATAR_COLORS[Math.abs((f == null ? name : f.id).hashCode()) % Social.AVATAR_COLORS.length];
            double lum = (0.299 * Color.red(col) + 0.587 * Color.green(col) + 0.114 * Color.blue(col)) / 255.0;
            TextView av = UiKit.tv(a, initial(name), Math.max(14f, sizeDp * 0.40f), lum > 0.65 ? UiKit.BLACK : Color.WHITE, Fonts.uiBold());
            av.setGravity(Gravity.CENTER);
            av.setBackground(UiKit.circle(col));
            wrap.addView(av, new android.widget.FrameLayout.LayoutParams(px, px));
        }
        if (showDot) {
            int d = Math.max(10, Math.round(sizeDp * 0.25f));
            View fDot = new View(a);
            fDot.setBackground(UiKit.ring(dotBg, online ? UiKit.GREEN : UiKit.HINT, sizeDp >= 60 ? 2.5f : 2f));
            wrap.addView(fDot, new android.widget.FrameLayout.LayoutParams(a.dp(d), a.dp(d), Gravity.BOTTOM | Gravity.END));
        }
    }

    private void openProfileEditMenu() {
        String[] opts = { "Сменить никнейм", "Сменить аватарку", "Сохранить бэкап профиля", "Восстановить из бэкапа" };
        new AlertDialog.Builder(a)
                .setTitle("Редактировать профиль")
                .setItems(opts, (d, which) -> {
                    if (which == 0) editName();
                    else if (which == 1) openAvatarMenu();
                    else if (which == 2) a.exportBackup();
                    else a.pickBackupFile();
                })
                .show();
    }

    private void shareInviteLink() {
        String link = Social.get(a).createInviteLink();
        if (link.isEmpty()) return;
        refresh();
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, "Слушаем музыку вместе в SpicyPlayer! Переходи по ссылке: " + link);
        try {
            a.startActivity(Intent.createChooser(send, "Пригласить слушать вместе"));
        } catch (Throwable e) {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("SpicyPlayer Invite", link));
            a.toast("Ссылка-приглашение скопирована");
        }
    }

    private void openPrivacyDialog() {
        final Social s = Social.get(a);
        final String[] labels = {
                "Показывать мои плейлисты друзьям",
                "Показывать мои вкусы (топ-артисты и Blend)",
                "Показывать, что я сейчас слушаю"
        };
        final boolean[] checked = { s.isShowPlaylists(), s.isShowTaste(), s.isShowNowPlaying() };
        new AlertDialog.Builder(a)
                .setTitle("Приватность профиля")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Сохранить", (d, w) -> {
                    s.setShowPlaylists(checked[0]);
                    s.setShowTaste(checked[1]);
                    s.setShowNowPlaying(checked[2]);
                    a.toast("Настройки приватности сохранены");
                    refresh();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void createBlendWith(Social.Friend f) {
        UserPlaylists.Playlist pl = Social.get(a).buildBlend(f);
        if (pl == null) {
            a.toast("Недостаточно треков для Blend — послушай пару песен");
            return;
        }
        a.refreshHome();
        a.toast("Создан Blend · совпадение " + pl.blendMatchPct + "%");
        a.openUserPlaylist(pl);
    }

    private void showFriendProfile(final Social.Friend f) {
        a.openFriendProfile(f);
    }

    private static String displayName(Social.Friend f) {
        return f.name == null || f.name.isEmpty() ? Social.formatId(f.id) : f.name;
    }

    // ------------------------------------------------------------ refresh

    void refresh() {
        Social s = Social.get(a);
        onlineDot.setBackground(UiKit.ring(UiKit.ELEV, s.isConnected() ? UiKit.GREEN : UiKit.HINT, 2.5f));
        if (connStatusTv != null) connStatusTv.setVisibility(s.isConnected() ? View.GONE : View.VISIBLE);
        nameTv.setText(s.myName());
        idTv.setText("ID: " + Social.formatId(s.myId()));
        updateAvatarView(s.myName());

        List<UserPlaylists.Playlist> myPls = UserPlaylists.getAll(a);
        SpotifySync.Snapshot spSnap = SpotifySync.readCache(a);
        int spPlCnt = spSnap == null ? 0 : spSnap.playlists.size();
        int totalPl = myPls.size() + spPlCnt;
        int frCount = s.friends().size();
        statsTv.setText(totalPl + " " + plural(totalPl, "плейлист", "плейлиста", "плейлистов")
                + " · " + frCount + " " + plural(frCount, "друг", "друга", "друзей"));

        renderTopArtists();
        renderProfilePlaylists(myPls, spSnap);

        // ---- заявки
        List<Social.Request> reqs = s.requests();
        StringBuilder rs = new StringBuilder();
        for (Social.Request r : reqs) rs.append(r.id).append('|').append(r.name).append(';');
        if (!rs.toString().equals(reqSig) || dirty) {
            reqSig = rs.toString();
            reqBox.removeAllViews();
            if (!reqs.isEmpty()) {
                reqBox.setVisibility(View.VISIBLE);
                reqBox.setBackground(UiKit.gd(a, UiKit.ELEV, ThemeEngine.current().cardRadiusDp));
                reqBox.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
                reqBox.addView(sectionTitle("Заявки в друзья · " + reqs.size()));
                for (Social.Request r : reqs) {
                    LinearLayout row = new LinearLayout(a);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, a.dp(10), 0, 0);
                    LinearLayout c = new LinearLayout(a);
                    c.setOrientation(LinearLayout.VERTICAL);
                    c.addView(UiKit.tv(a, r.name == null || r.name.isEmpty() ? Social.formatId(r.id) : r.name, 15f, UiKit.TEXT, Fonts.uiBold()));
                    c.addView(UiKit.tv(a, Social.formatId(r.id), 12f, UiKit.SUB, Fonts.uiRegular()));
                    row.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(btn("Принять", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> { s.accept(r); refresh(); }));
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    dlp.setMargins(a.dp(6), 0, 0, 0);
                    row.addView(btn("✕", UiKit.WHITE12, UiKit.SUB, () -> { s.decline(r); refresh(); }), dlp);
                    reqBox.addView(row);
                }
            } else {
                reqBox.setVisibility(View.GONE);
            }
        }

        // ---- исходящие заявки
        List<String> outs = s.outgoing();
        StringBuilder os = new StringBuilder();
        for (String oid : outs) os.append(oid).append(';');
        if (!os.toString().equals(outSig) || dirty) {
            outSig = os.toString();
            outBox.removeAllViews();
            if (!outs.isEmpty()) {
                TextView ot = UiKit.tv(a, "Ожидают ответа:", 11.5f, UiKit.SUB, Fonts.uiBold());
                ot.setPadding(0, a.dp(10), 0, a.dp(2));
                outBox.addView(ot);
                for (final String oid : outs) {
                    LinearLayout row = new LinearLayout(a);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, a.dp(6), 0, 0);
                    row.addView(UiKit.tv(a, Social.formatId(oid), 13.5f, UiKit.TEXT, Fonts.uiRegular()),
                            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(btn("Повторить", UiKit.WHITE12, UiKit.TEXT, () -> s.resendOutgoing(oid)));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    clp.setMargins(a.dp(6), 0, 0, 0);
                    row.addView(btn("✕", UiKit.WHITE12, UiKit.SUB, () -> { s.cancelOutgoing(oid); refresh(); }), clp);
                    outBox.addView(row);
                }
            }
        }

        // ---- друзья
        List<Social.Friend> fs = s.friends();
        StringBuilder fsn = new StringBuilder();
        for (Social.Friend f : fs) {
            fsn.append(f.id).append('|').append(f.name).append('|');
            Social.Presence p = f.presence;
            if (p != null) fsn.append(p.online()).append('|').append(p.playing).append('|')
                    .append(p.track == null ? "" : p.track.id).append('|').append(p.room).append('|').append(p.name);
            if (f.profile != null) fsn.append("|pf=").append(f.profile.updatedAt)
                    .append(':').append(f.profile.playlists.size())
                    .append(':').append(f.profile.avatarColor)
                    .append(':').append(f.profile.avatarB64.length());
            fsn.append(';');
        }
        fsn.append("host=").append(s.isHost()).append(";guest=").append(s.isGuest()).append(';');
        if (!fsn.toString().equals(frSig) || dirty) {
            frSig = fsn.toString();
            friendsBox.removeAllViews();
            if (!fs.isEmpty()) {
                friendsBox.setVisibility(View.VISIBLE);
                friendsBox.addView(sectionTitle("Друзья · " + fs.size()));
            } else {
                friendsBox.setVisibility(View.GONE);
            }
            for (final Social.Friend f : fs) {
                LinearLayout row = new LinearLayout(a);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(0, a.dp(10), 0, a.dp(2));
                LinearLayout top = new LinearLayout(a);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);
                Social.Presence p = f.presence;
                boolean fOnline = p != null && p.online();
                android.widget.FrameLayout fAvWrap = new android.widget.FrameLayout(a);
                bindFriendAvatar(a, fAvWrap, displayName(f), f, 40, UiKit.ELEV, true, fOnline);
                top.addView(fAvWrap, new LinearLayout.LayoutParams(a.dp(40), a.dp(40)));
                LinearLayout c = new LinearLayout(a);
                c.setOrientation(LinearLayout.VERTICAL);
                c.setPadding(a.dp(10), 0, 0, 0);
                c.addView(UiKit.tv(a, displayName(f), 15.5f, UiKit.TEXT, Fonts.uiBold()));
                String st;
                int stc = UiKit.SUB;
                if (!fOnline) {
                    st = "не в сети";
                } else if (p.track != null && !p.track.id.isEmpty()) {
                    st = (p.playing ? "▶ " : "⏸ ") + p.track.title + " — " + p.track.artists;
                    stc = p.playing ? UiKit.GREEN : UiKit.SUB;
                } else {
                    st = "в сети";
                }
                if (p != null && p.online() && p.room != null && !p.room.isEmpty()) st = st + " · в группе";
                TextView stv = UiKit.tv(a, st, 12.5f, stc, Fonts.uiRegular());
                stv.setSingleLine(true);
                stv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                stv.setPadding(0, a.dp(2), 0, 0);
                c.addView(stv);
                top.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                top.setClickable(true);
                top.setOnClickListener(v -> showFriendProfile(f));
                row.addView(top);

                android.widget.HorizontalScrollView actScroll = new android.widget.HorizontalScrollView(a);
                actScroll.setHorizontalScrollBarEnabled(false);
                LinearLayout acts = new LinearLayout(a);
                acts.setOrientation(LinearLayout.HORIZONTAL);
                acts.setPadding(a.dp(48), a.dp(8), 0, 0);
                acts.addView(btn("Blend", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> createBlendWith(f)));
                LinearLayout.LayoutParams lp0 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp0.setMargins(a.dp(6), 0, 0, 0);
                acts.addView(btn("Трек", UiKit.WHITE12, UiKit.TEXT, () -> pickTrackFor(f)), lp0);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(a.dp(6), 0, 0, 0);
                acts.addView(btn("Плейлист", UiKit.WHITE12, UiKit.TEXT, () -> pickPlaylistFor(f)), lp);
                boolean canInvite = !s.isGuest();
                TextView bInv = btn("В группу", canInvite ? UiKit.WHITE12 : UiKit.CARD, canInvite ? UiKit.TEXT : UiKit.SUB, () -> {
                    boolean ok = s.inviteToGroup(f.id);
                    if (ok) a.toast("Приглашение в группу отправлено: " + displayName(f));
                });
                LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp3.setMargins(a.dp(6), 0, 0, 0);
                acts.addView(bInv, lp3);
                LinearLayout.LayoutParams lp4 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp4.setMargins(a.dp(6), 0, 0, 0);
                acts.addView(btn("✕", UiKit.WHITE12, UiKit.SUB, () -> {
                    new AlertDialog.Builder(a)
                            .setTitle("Удалить из друзей?")
                            .setMessage("Убрать " + displayName(f) + " из списка друзей?")
                            .setPositiveButton("Удалить", (d, w) -> {
                                s.removeFriend(f.id);
                                a.toast("Удалён из друзей");
                                refresh();
                            })
                            .setNegativeButton("Отмена", null)
                            .show();
                }), lp4);
                actScroll.addView(acts);
                row.addView(actScroll);
                friendsBox.addView(row);
            }
        }

        // ---- группа (временная сессия)
        Social.RoomInfo room = s.room();
        Social.RoomState rst = s.roomState();
        List<Social.Member> mem = s.members();
        StringBuilder rms = new StringBuilder();
        if (room != null) rms.append(room.code).append('|').append(room.role).append('|').append(room.hostName);
        if (rst != null) rms.append('|').append(rst.track == null ? "" : rst.track.id).append('|').append(rst.playing);
        for (Social.Member m : mem) rms.append('|').append(m.id).append(':').append(m.name).append(':').append(m.online());
        rms.append("|fs=").append(fs.size());
        if (!rms.toString().equals(roomSig) || dirty) {
            roomSig = rms.toString();
            roomBox.removeAllViews();
            if (room == null) {
                // Отдельной кнопки «Создать группу» нет: совместное прослушивание запускается
                // через профиль друга («Пригласить слушать») или кнопкой «Ссылка-приглашение».
                roomBox.setVisibility(View.GONE);
            } else if ("host".equals(room.role)) {
                roomBox.setVisibility(View.VISIBLE);
                roomBox.addView(sectionTitle("СОВМЕСТНОЕ ПРОСЛУШИВАНИЕ"));
                roomBox.addView(UiKit.tv(a, "Музыку ставишь ты", 17f, UiKit.GREEN, Fonts.uiBold()));
                PlayerService ps = PlayerService.instance;
                String now = ps != null && ps.track != null
                        ? (ps.playing ? "▶ " : "⏸ ") + ps.track.title + " — " + ps.track.artists
                        : "включи любой трек — друзья услышат его";
                TextView nt = UiKit.tv(a, now, 13f, UiKit.TEXT, Fonts.uiRegular());
                nt.setPadding(0, a.dp(6), 0, a.dp(8));
                roomBox.addView(nt);
                roomBox.addView(membersView(mem, "Пока никого — пригласи друзей из списка выше"));
                LinearLayout rrow = new LinearLayout(a);
                rrow.setOrientation(LinearLayout.HORIZONTAL);
                rrow.setPadding(0, a.dp(10), 0, 0);
                rrow.addView(btn("Пригласить всех (" + fs.size() + ")", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
                    int sent = 0;
                    for (Social.Friend f : s.friends()) if (s.inviteToGroup(f.id)) sent++;
                    a.toast(sent > 0 ? "Приглашения отправлены: " + sent : "Нет друзей для приглашения");
                    refresh();
                }));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.setMargins(a.dp(8), 0, 0, 0);
                rrow.addView(btn("Закрыть группу", UiKit.WHITE12, UiKit.TEXT, () -> { s.leaveGroup(); refresh(); }), rlp);
                roomBox.addView(rrow);
            } else {
                roomBox.setVisibility(View.VISIBLE);
                roomBox.addView(sectionTitle("СОВМЕСТНОЕ ПРОСЛУШИВАНИЕ"));
                roomBox.addView(UiKit.tv(a, "Группа · хост " + (room.hostName.isEmpty() ? "друг" : room.hostName), 17f, UiKit.GREEN, Fonts.uiBold()));
                String now;
                if (rst == null) now = "ждём хоста…";
                else if (rst.track == null) now = "хост ещё не включил трек";
                else now = (rst.playing ? "▶ " : "⏸ ") + rst.track.title + " — " + rst.track.artists + " · синхронизировано";
                TextView nt = UiKit.tv(a, now, 13f, UiKit.TEXT, Fonts.uiRegular());
                nt.setPadding(0, a.dp(6), 0, a.dp(8));
                roomBox.addView(nt);
                roomBox.addView(membersView(mem, "ты пока один — хост приглашает друзей"));
                LinearLayout grow = new LinearLayout(a);
                grow.setOrientation(LinearLayout.HORIZONTAL);
                grow.setPadding(0, a.dp(10), 0, 0);
                grow.addView(btn("Выйти из группы", UiKit.WHITE12, UiKit.TEXT, () -> { s.leaveGroup(); refresh(); }));
                roomBox.addView(grow);
            }
        }

        // ---- входящие
        List<Social.InboxItem> inbox = s.inbox();
        StringBuilder is = new StringBuilder();
        for (Social.InboxItem it : inbox) is.append(it.id).append(',');
        if (!is.toString().equals(inSig) || dirty) {
            inSig = is.toString();
            inboxBox.removeAllViews();
            if (!inbox.isEmpty()) {
                inboxBox.setVisibility(View.VISIBLE);
                LinearLayout h = new LinearLayout(a);
                h.setOrientation(LinearLayout.HORIZONTAL);
                h.setGravity(Gravity.CENTER_VERTICAL);
                TextView t = sectionTitle("Входящие · " + inbox.size());
                h.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                h.addView(btn("Очистить", UiKit.WHITE12, UiKit.SUB, () -> { s.clearInbox(); refresh(); }));
                inboxBox.addView(h);
                for (final Social.InboxItem it : inbox) inboxBox.addView(inboxRow(it, s));
            } else {
                inboxBox.setVisibility(View.GONE);
            }
        }
        dirty = false;
    }

    private View membersView(List<Social.Member> mem, String emptyText) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, a.dp(2), 0, 0);
        if (mem == null || mem.isEmpty()) {
            box.addView(UiKit.tv(a, "Участники: " + emptyText, 12.5f, UiKit.SUB, Fonts.uiRegular()));
            return box;
        }
        box.addView(sectionTitle("Участники · " + mem.size()));
        for (Social.Member m : mem) {
            String n = m.name == null || m.name.isEmpty() ? Social.formatId(m.id) : m.name;
            TextView t = UiKit.tv(a, (m.online() ? "● " : "○ ") + n, 13.5f, m.online() ? UiKit.TEXT : UiKit.SUB, Fonts.uiRegular());
            t.setPadding(0, a.dp(4), 0, 0);
            box.addView(t);
        }
        return box;
    }

    private View inboxRow(final Social.InboxItem it, final Social s) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, a.dp(10), 0, a.dp(2));
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        String fromName = it.fromName == null || it.fromName.isEmpty() ? Social.formatId(it.from) : it.fromName;
        if ("track".equals(it.kind) && it.track != null) {
            ImageView art = new ImageView(a);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
            UiKit.round(a, art, 4f);
            ArtLoader.load(a, art, it.track.art);
            top.addView(art, new LinearLayout.LayoutParams(a.dp(42), a.dp(42)));
            LinearLayout c = new LinearLayout(a);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(a.dp(10), 0, 0, 0);
            TextView tt = UiKit.tv(a, it.track.title, 14.5f, UiKit.TEXT, Fonts.uiBold());
            tt.setSingleLine(true);
            tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(tt);
            c.addView(UiKit.tv(a, it.track.artists + " · от " + fromName, 12f, UiKit.SUB, Fonts.uiRegular()));
            top.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        } else {
            String icon = "playlist".equals(it.kind) ? "≡" : "🎧";
            TextView ic = UiKit.tv(a, icon, 18f, Color.WHITE, Fonts.uiBold());
            ic.setGravity(Gravity.CENTER);
            ic.setBackground(UiKit.circle(it.kind.equals("playlist") ? 0xFF5A7A4A : 0xFF4A5A8A));
            top.addView(ic, new LinearLayout.LayoutParams(a.dp(42), a.dp(42)));
            LinearLayout c = new LinearLayout(a);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(a.dp(10), 0, 0, 0);
            String title = "playlist".equals(it.kind) ? "Плейлист «" + it.name + "»" : "Приглашение в группу";
            TextView tt = UiKit.tv(a, title, 14.5f, UiKit.TEXT, Fonts.uiBold());
            tt.setSingleLine(true);
            tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(tt);
            int itCnt = it.tracks == null ? 0 : it.tracks.size();
            String sub = "playlist".equals(it.kind)
                    ? itCnt + " " + UiKit.tracksWord(itCnt) + " · от " + fromName
                    : "от " + fromName + " · слушаем вместе";
            c.addView(UiKit.tv(a, sub, 12f, UiKit.SUB, Fonts.uiRegular()));
            top.addView(c, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        row.addView(top);

        LinearLayout acts = new LinearLayout(a);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setPadding(a.dp(52), a.dp(8), 0, 0);
        if ("track".equals(it.kind) && it.track != null) {
            acts.addView(btn("▶ Слушать", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
                List<Track> one = new ArrayList<>();
                one.add(it.track);
                a.playFromList(one, 0);
            }));
            acts.addView(btn("♥", UiKit.WHITE12, UiKit.TEXT, () -> {
                boolean liked = a.toggleLikeTrack(it.track);
                a.toast(liked ? "Добавлено в «Мне нравится»" : "Удалено из «Мне нравится»");
            }));
        } else if ("playlist".equals(it.kind) && it.tracks != null) {
            acts.addView(btn("▶ Слушать", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> a.playFromList(it.tracks, 0)));
            acts.addView(btn("Открыть", UiKit.WHITE12, UiKit.TEXT, () -> {
                String art = it.tracks.isEmpty() ? "" : it.tracks.get(0).art;
                a.openPage(new CollectionPage(a, CollectionPage.KIND_PLAYLIST, it.name, "От " + fromName, art, it.tracks, null, null));
            }));
        } else if ("room".equals(it.kind)) {
            acts.addView(btn("Присоединиться", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
                s.joinGroup(it.roomCode, it.hostId, it.fromName);
                s.removeInboxItem(it.id);
                refresh();
            }));
        }
        TextView bDel = btn("✕", UiKit.WHITE12, UiKit.SUB, () -> { s.removeInboxItem(it.id); refresh(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(a.dp(6), 0, 0, 0);
        acts.addView(bDel, lp);
        row.addView(acts);
        return row;
    }

    private static String initial(String name) {
        if (name == null || name.isEmpty()) return "?";
        return name.substring(0, 1).toUpperCase();
    }

    private static String plural(int n, String one, String few, String many) {
        return UiKit.plural(n, one, few, many);
    }

    // ------------------------------------------------------------ Social.Listener

    @Override public void onSocialChanged() {
        if (a.resumed) {
            refresh();
            a.refreshFriendProfile();
        }
    }

    @Override public void onSocialToast(String msg) {
        if (a.resumed) a.toast(msg);
    }
}
