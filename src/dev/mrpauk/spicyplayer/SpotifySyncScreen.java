package dev.mrpauk.spicyplayer;

import android.app.AlertDialog;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Экран «Spotify» — синхронизация с оригинальным Spotify:
 *  - Рекомендации: секции главной страницы Spotify (плейлисты, альбомы, исполнители);
 *  - Плейлисты: медиатека пользователя + лайкнутые треки;
 *  - Друзья: подписки и активность друзей (кто что слушает).
 *
 * Данные берёт {@link SpotifySync}; снимок кэшируется, поэтому экран открывается мгновенно,
 * а обновление идёт в фоне.
 */
final class SpotifySyncScreen {

    private static final String TAG = "SpicySync";

    private final MainActivity a;
    final View view;
    final List<Runnable> binders = new ArrayList<>();

    private final LinearLayout body;
    private final TextView chipReco, chipPlaylists, chipFriends, statusTv;
    private LinearLayout pcCard;
    private ImageView pcIcon;
    private TextView pcTitle, pcSub, pcToggle;
    private TextView syncBtn;

    private SpotifySync.Snapshot snap;
    private boolean loading = false;
    private int tab = 0;
    private String errorText = "";

    SpotifySyncScreen(MainActivity a) {
        this.a = a;

        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.BG);

        // заголовок + кнопка обновления
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(a.dp(16), a.dp(10), a.dp(10), 0);
        TextView title = UiKit.tv(a, "Spotify", 27f, UiKit.TEXT, Fonts.titleXBold());
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        syncBtn = UiKit.tv(a, "Обновить", 13f, UiKit.SUB, Fonts.uiBold());
        syncBtn.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        syncBtn.setClickable(true);
        syncBtn.setOnClickListener(v -> startSync(true));
        head.addView(syncBtn);
        page.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // чипсы вкладок
        LinearLayout chips = new LinearLayout(a);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(4));
        chipReco = UiKit.chip(a, "Рекомендации", true, 13f);
        chipPlaylists = UiKit.chip(a, "Плейлисты", false, 13f);
        chipFriends = UiKit.chip(a, "Друзья", false, 13f);
        chipReco.setOnClickListener(v -> showTab(0));
        chipPlaylists.setOnClickListener(v -> showTab(1));
        chipFriends.setOnClickListener(v -> showTab(2));
        chips.addView(chipReco);
        chips.addView(chipPlaylists);
        chips.addView(chipFriends);
        page.addView(chips, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusTv = UiKit.tv(a, "Вход в Spotify необязателен — нужен только для импорта твоих плейлистов.", 12f, UiKit.SUB, Fonts.uiRegular());
        statusTv.setPadding(a.dp(16), a.dp(2), a.dp(16), a.dp(6));
        statusTv.setMaxLines(2);
        statusTv.setEllipsize(TextUtils.TruncateAt.END);
        page.addView(statusTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Карточка ПК скрыта по умолчанию: приложение полностью автономно на телефоне, ПК не нужен.
        pcCard = new LinearLayout(a);
        pcCard.setVisibility(View.GONE);
        pcIcon = UiKit.icon(a, R.drawable.encore_icon_devices, UiKit.SUB, 20);
        pcTitle = UiKit.tv(a, "", 13.5f, UiKit.TEXT, Fonts.uiBold());
        pcSub = UiKit.tv(a, "", 11f, UiKit.SUB, Fonts.uiRegular());
        pcToggle = UiKit.tv(a, "", 12.5f, UiKit.ACCENT_TEXT, Fonts.uiBold());
        page.addView(pcCard);

        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, a.dp(4), 0, a.dp(28));
        sv.addView(body, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        view = page;
    }

    // =================================================================== state

    void showTab(int i) {
        tab = i;
        UiKit.styleChip(chipReco, i == 0);
        UiKit.styleChip(chipPlaylists, i == 1);
        UiKit.styleChip(chipFriends, i == 2);
        render();
    }

    /** Вызывается из MainActivity при открытии вкладки. */
    void refresh() {
        if (snap == null) {
            snap = SpotifySync.readCache(a);
        }
        // Spotify Connect: обновляем карточку ПК, когда приходит новый cluster
        SpicyConnect.get(a).setListener(new SpicyConnect.Listener() {
            @Override public void onCluster(List<SpicyConnect.Device> devices, SpicyConnect.PlayerState state) {
                a.runOnUiThread(SpotifySyncScreen.this::updatePcCard);
            }
            @Override public void onStatus(String status) {
                a.runOnUiThread(SpotifySyncScreen.this::updatePcCard);
            }
        });
        render();
        boolean stale = snap == null || snap.isEmpty()
                || System.currentTimeMillis() - snap.updatedMs > 30 * 60_000L;
        if (stale && !loading) startSync(false);
    }

    void onTokenReady() {
        if (loading) return;
        if (errorText.contains("Нет токена") || snap == null || snap.isEmpty()
                || System.currentTimeMillis() - snap.updatedMs > 30 * 60_000L) {
            startSync(false);
        }
    }

    void startSync(final boolean manual) {
        if (loading) return;
        if (!a.isOnline()) {
            errorText = "Нет интернета — показан кэш";
            render();
            if (manual) a.toast("Нет интернета — показаны сохранённые данные");
            return;
        }
        final String token = a.authToken;
        if (token == null || token.isEmpty()) {
            errorText = "Нет токена Spotify — войдите, чтобы обновить";
            render();
            if (manual) a.showLogin();
            return;
        }
        loading = true;
        errorText = "";
        render();
        new Thread(() -> {
            SpotifySync.Snapshot s = null;
            String err = null;
            boolean expired = false;
            try {
                s = SpotifySync.sync(a.getApplicationContext(), token);
            } catch (SpotifyApi.AuthException ae) {
                expired = true;
                err = "Токен Spotify истёк — нужен повторный вход";
            } catch (Throwable t) {
                Log.w(TAG, "sync: " + t);
                err = "Не удалось синхронизировать: " + shortMsg(t);
            }
            final SpotifySync.Snapshot res = s;
            final String e = err;
            final boolean exp = expired;
            a.runOnUiThread(() -> {
                loading = false;
                if (res != null) {
                    snap = res;
                    errorText = "";
                    a.refreshAfterSpotifySync(res);
                } else {
                    errorText = e == null ? "Не удалось синхронизировать" : e;
                }
                render();
                if (exp) a.onTokenExpired();
                else if (manual && res != null) a.toast("Spotify синхронизирован");
            });
        }, "sp-sync").start();
    }

    private static String shortMsg(Throwable t) {
        String m = t == null ? "" : t.getMessage();
        if (m == null || m.isEmpty()) m = t == null ? "" : t.getClass().getSimpleName();
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    // =================================================================== render

    private void render() {
        binders.clear();
        body.removeAllViews();
        updateStatus();
        updatePcCard();
        binders.add(this::updatePcCard);

        if (loading && (snap == null || snap.isEmpty())) {
            body.addView(centerText("Синхронизируем с Spotify…"));
            return;
        }
        if (snap == null || snap.isEmpty()) {
            body.addView(centerText(errorText.isEmpty()
                    ? "Нажмите «Обновить», чтобы загрузить рекомендации, плейлисты и друзей"
                    : errorText));
            return;
        }
        if (tab == 0) renderReco();
        else if (tab == 1) renderPlaylists();
        else renderFriends();
    }

    private void updateStatus() {
        if (loading) {
            statusTv.setText("Синхронизация…");
            statusTv.setTextColor(UiKit.GREEN);
            syncBtn.setAlpha(0.4f);
            return;
        }
        syncBtn.setAlpha(1f);
        if (!errorText.isEmpty()) {
            statusTv.setText(errorText);
            statusTv.setTextColor(UiKit.RED);
            return;
        }
        if (snap == null || snap.updatedMs == 0) {
            statusTv.setText("");
            return;
        }
        long min = (System.currentTimeMillis() - snap.updatedMs) / 60000L;
        String when = min <= 0 ? "только что" : (min + " мин назад");
        String who = snap.userName.isEmpty() ? "" : snap.userName + " · ";
        statusTv.setText(who + "обновлено " + when + " · "
                + snap.sections.size() + " " + UiKit.plural(snap.sections.size(), "раздел", "раздела", "разделов") + ", "
                + snap.playlists.size() + " " + UiKit.plural(snap.playlists.size(), "плейлист", "плейлиста", "плейлистов") + ", "
                + snap.liked.size() + " " + UiKit.plural(snap.liked.size(), "лайк", "лайка", "лайков"));
        statusTv.setTextColor(UiKit.SUB);
    }

    /** Карточка «Синхронизация с Spotify на ПК»: вкл/выкл, статус Connect и список устройств. */
    private void updatePcCard() {
        if (pcCard == null) return;
        boolean on = PcSync.enabled(a);
        SpicyConnect sc = SpicyConnect.get(a);
        boolean ready = sc.ready();
        List<SpicyConnect.Device> devs = sc.devices();

        pcToggle.setText(on ? "Вкл" : "Выкл");
        pcToggle.setTextColor(on ? UiKit.ACCENT_TEXT : UiKit.SUB);
        pcToggle.setBackground(UiKit.gd(a, on ? UiKit.GREEN : UiKit.WHITE12, 16f));
        pcIcon.setColorFilter(ready && on ? UiKit.GREEN : UiKit.SUB);

        if (!on) {
            pcSub.setText("Выключено — синхронизация со Spotify отключена");
            return;
        }
        if (ready) {
            boolean selfOnly = SpicyConnect.TARGET_SELF.equals(sc.target());
            String target = sc.effectiveTarget();
            String targetName = "";
            for (SpicyConnect.Device d : devs) if (d.id.equals(target)) targetName = d.title();
            SpicyConnect.PlayerState st = sc.state();
            StringBuilder b = new StringBuilder();
            if (selfOnly || (targetName.isEmpty() && sc.isSelfPlayerSupported())) {
                b.append("Spotify Connect: автономно на телефоне");
                if (sc.isSelfActive()) b.append(" · активно");
            } else {
                b.append("Spotify Connect: устройств — ").append(devs.size());
                if (!targetName.isEmpty()) b.append(" · цель: ").append(targetName);
            }
            if (st != null && st.trackUri != null && !st.trackUri.isEmpty()) {
                b.append(st.paused ? "\nВ Spotify пауза" : "\nВ Spotify играет трек");
            }
            b.append("\nНажми, чтобы выбрать режим / устройство");
            pcSub.setText(b.toString());
            return;
        }
        String err = sc.lastError();
        pcSub.setText("Подключение к Spotify Connect…"
                + (err == null || err.isEmpty() ? "" : "\n" + err)
                + "\nНажми, чтобы обновить список устройств");
    }

    /** Диалог выбора устройства Spotify Connect (куда уходит «На ПК»). */
    private void showDevicesDialog() {
        SpicyConnect sc = SpicyConnect.get(a);
        sc.refreshCluster();
        List<SpicyConnect.Device> devs = sc.devices();
        final List<String> ids = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        ids.add(SpicyConnect.TARGET_AUTO);
        labels.add("Авто (ПК если открыт, иначе этот телефон)");
        ids.add(SpicyConnect.TARGET_SELF);
        labels.add("Только этот телефон (автономно без ПК)");
        for (SpicyConnect.Device d : devs) {
            ids.add(d.id);
            String type = d.type.isEmpty() ? "" : " · " + d.type;
            labels.add(d.title() + type + (d.active ? " · играет" : "") + (d.controllable ? "" : " · только чтение"));
        }
        String current = sc.target();
        int checked = Math.max(0, ids.indexOf(current));
        new AlertDialog.Builder(a)
                .setTitle("Устройства Spotify")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (dlg, which) -> {
                    sc.setTarget(ids.get(which));
                    updatePcCard();
                    dlg.dismiss();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private TextView centerText(String s) {        TextView t = UiKit.tv(a, s, 15f, UiKit.SUB, Fonts.uiRegular());
        t.setGravity(Gravity.CENTER);
        t.setPadding(a.dp(28), a.dp(48), a.dp(28), a.dp(28));
        return t;
    }

    // ------------------------------------------------------------------- рекомендации

    private void renderReco() {
        if (snap.sections.isEmpty()) {
            body.addView(centerText("Spotify не вернул рекомендаций"));
            return;
        }
        for (SpotifySync.Section s : snap.sections) {
            String title = s.title.isEmpty() ? "Рекомендации" : s.title;
            LinearLayout h = UiKit.sectionHeader(a, title, null, null);
            h.setPadding(a.dp(16), a.dp(14), a.dp(16), a.dp(8));
            body.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            HorizontalScrollView hsv = new HorizontalScrollView(a);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(a.dp(16), 0, a.dp(16), a.dp(4));
            for (final SpotifySync.Entity e : s.items) {
                row.addView(UiKit.coverCard(a, e.art, e.name, subtitleFor(e), 132f, v -> openEntity(e)),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                View gap = new View(a);
                row.addView(gap, new LinearLayout.LayoutParams(a.dp(12), 1));
            }
            hsv.addView(row);
            body.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private String subtitleFor(SpotifySync.Entity e) {
        if (e.isPlaylist()) return e.owner.isEmpty() ? "Плейлист" : e.owner;
        if (e.isAlbum()) {
            String s = e.subtitle == null ? "" : e.subtitle;
            int i = s.indexOf("· ");
            return i >= 0 ? s.substring(i + 2) : "Альбом";
        }
        if (e.isArtist()) return "Исполнитель";
        return e.subtitle == null ? "" : e.subtitle;
    }

    // ------------------------------------------------------------------- плейлисты

    private void renderPlaylists() {
        // лайкнутые в Spotify
        if (!snap.liked.isEmpty()) {
            LinearLayout h = UiKit.sectionHeader(a, "Мне нравится в Spotify", null, null);
            h.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(6));
            body.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            body.addView(likedRow(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        LinearLayout h2 = UiKit.sectionHeader(a, "Мои плейлисты", null, null);
        h2.setPadding(a.dp(16), a.dp(18), a.dp(16), a.dp(6));
        body.addView(h2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (snap.playlists.isEmpty()) {
            body.addView(centerText("В медиатеке Spotify нет плейлистов"));
        } else {
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(a.dp(16), 0, a.dp(16), 0);
            for (final SpotifySync.Entity e : snap.playlists) {
                box.addView(entityRow(e, v -> openEntity(e)),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            body.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        if (!snap.artists.isEmpty()) {
            LinearLayout h3 = UiKit.sectionHeader(a, "Исполнители в медиатеке", null, null);
            h3.setPadding(a.dp(16), a.dp(18), a.dp(16), a.dp(6));
            body.addView(h3, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(a.dp(16), 0, a.dp(16), 0);
            for (final SpotifySync.Entity e : snap.artists) {
                box.addView(entityRow(e, v -> openEntity(e)),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            body.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private View likedRow() {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(16), a.dp(6), a.dp(16), a.dp(6));
        row.setClickable(true);
        row.setOnClickListener(v -> openTrackList("Мне нравится в Spotify", "Spotify", likedArt(), snap.liked));

        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        UiKit.round(a, art, 4f);
        art.setImageResource(R.drawable.encore_icon_heart_active);
        art.setColorFilter(UiKit.GREEN);
        art.setPadding(a.dp(18), a.dp(18), a.dp(18), a.dp(18));
        row.addView(art, new LinearLayout.LayoutParams(a.dp(56), a.dp(56)));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(a.dp(12), 0, 0, 0);
        TextView t = UiKit.tv(a, "Мне нравится в Spotify", 15.5f, UiKit.TEXT, Fonts.uiBold());
        TextView s = UiKit.tv(a, snap.liked.size() + " " + UiKit.tracksWord(snap.liked.size()) + " · синхронизировано", 13f, UiKit.SUB, Fonts.uiRegular());
        s.setPadding(0, a.dp(2), 0, 0);
        col.addView(t);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private String likedArt() {
        for (Track t : snap.liked) {
            if (t.art != null && !t.art.isEmpty()) return t.art;
        }
        return "";
    }

    private View entityRow(final SpotifySync.Entity e, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, a.dp(6), 0, a.dp(6));
        row.setClickable(true);
        row.setOnClickListener(click);

        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        UiKit.round(a, art, e.isArtist() ? 28f : 4f);
        ArtLoader.load(a, art, e.art);
        row.addView(art, new LinearLayout.LayoutParams(a.dp(52), a.dp(52)));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(a.dp(12), 0, 0, 0);
        TextView t = UiKit.tv(a, e.name, 15.5f, UiKit.TEXT, Fonts.uiRegular());
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        String sub = e.isPlaylist()
                ? (e.owner.isEmpty() ? "Плейлист" : "Плейлист · " + e.owner)
                : (e.isArtist() ? "Исполнитель" : (e.subtitle == null ? "" : e.subtitle));
        if (e.count > 0) {
            sub = sub + " · " + (e.isArtist()
                    ? (UiKit.fmtNum(e.count) + " " + UiKit.followersWord(e.count))
                    : (e.count + " " + UiKit.tracksWord(e.count)));
        }
        TextView s = UiKit.tv(a, sub, 13f, UiKit.SUB, Fonts.uiRegular());
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(0, a.dp(2), 0, 0);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // ------------------------------------------------------------------- друзья

    private void renderFriends() {
        // активность друзей
        LinearLayout h = UiKit.sectionHeader(a, "Сейчас слушают", null, null);
        h.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(6));
        body.addView(h, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (snap.friends.isEmpty()) {
            TextView none = UiKit.tv(a, "Друзей, которые сейчас что-то слушают, нет.\n"
                    + "Добавьте друзей в Spotify — их активность появится здесь.", 13.5f, UiKit.SUB, Fonts.uiRegular());
            none.setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(12));
            body.addView(none, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(a.dp(16), 0, a.dp(16), 0);
            for (final SpotifySync.Friend f : snap.friends) {
                box.addView(friendRow(f), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            body.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // подписки
        LinearLayout h2 = UiKit.sectionHeader(a, "Подписки", null, null);
        h2.setPadding(a.dp(16), a.dp(18), a.dp(16), a.dp(6));
        body.addView(h2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (snap.following.isEmpty()) {
            body.addView(centerText("Подписок нет"));
        } else {
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(a.dp(16), 0, a.dp(16), 0);
            for (final SpotifySync.Entity e : snap.following) {
                box.addView(entityRow(e, v -> openEntity(e)),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            body.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private View friendRow(final SpotifySync.Friend f) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, a.dp(7), 0, a.dp(7));
        row.setClickable(true);
        row.setOnClickListener(v -> {
            if (f.trackId == null || f.trackId.isEmpty()) {
                a.toast(f.name + " сейчас ничего не слушает");
                return;
            }
            Track t = new Track();
            t.id = f.trackId;
            t.title = f.trackTitle;
            t.artists = f.trackArtists;
            t.art = f.trackArt;
            List<Track> one = new ArrayList<>();
            one.add(t);
            a.playFromList(one, 0);
        });

        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        UiKit.round(a, art, 4f);
        ArtLoader.load(a, art, f.trackArt.isEmpty() ? f.art : f.trackArt);
        row.addView(art, new LinearLayout.LayoutParams(a.dp(52), a.dp(52)));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(a.dp(12), 0, 0, 0);
        TextView t = UiKit.tv(a, f.name, 15.5f, UiKit.TEXT, Fonts.uiBold());
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        String what = f.trackTitle.isEmpty()
                ? "ничего не слушает"
                : (f.trackTitle + (f.trackArtists.isEmpty() ? "" : " · " + f.trackArtists));
        TextView s = UiKit.tv(a, what, 13f, UiKit.GREEN, Fonts.uiRegular());
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(0, a.dp(2), 0, 0);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // =================================================================== actions

    private void openEntity(final SpotifySync.Entity e) {
        if (e.isPlaylist()) {
            openPlaylist(e);
        } else if (e.isAlbum()) {
            String artist = subtitleFor(e);
            a.openAlbumPage(e.name, artist, e.art, null, e.uri);
        } else if (e.isArtist()) {
            a.openArtistPage(e.name, e.art, null, e.uri);
        } else if (e.isUser()) {
            a.toast(e.name + " — профиль Spotify");
        }
    }

    /** Плейлист Spotify: подтягиваем треки и открываем страницу коллекции. */
    private void openPlaylist(final SpotifySync.Entity e) {
        a.openSpotifyPlaylist(e);
    }

    private void openTrackList(String title, String sub, String art, List<Track> tracks) {
        if (tracks == null || tracks.isEmpty()) {
            a.toast("Треков нет");
            return;
        }
        SpotifySync.addSavedTracks(a.getApplicationContext(), tracks);
        a.openPage(new CollectionPage(a, CollectionPage.KIND_PLAYLIST, title, sub, art, tracks, null, null));
    }

    // =================================================================== words

    private static String tracksWord(int n) {
        return UiKit.tracksWord(n);
    }

    private static String followersWord(int n) {
        return UiKit.followersWord(n);
    }
}
