package dev.mrpauk.spicyplayer;

import android.graphics.Color;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Вкладка «Поиск»: строка поиска, недавние запросы, жанры, результаты (треки/исполнители/альбомы/плейлисты). */
final class SearchScreen {

    private static final String TAG = "SpicyPlayer";
    private static final String[] GENRES = {
            "Хиты", "Новинки", "Русский рэп", "Поп", "Рок", "Lo-fi", "Электроника", "Джаз", "Инди", "Рэп"
    };
    private static final int[] GENRE_COLORS = {
            0xFF1E5B4A, 0xFF3B2E7A, 0xFF6B2D2D, 0xFF7A4A1E, 0xFF2D3E6B,
            0xFF3F4A2E, 0xFF5A2D6B, 0xFF1E4E6B, 0xFF6B4A2D, 0xFF2E3B3B
    };

    final MainActivity a;
    final View view;
    final EditText input;
    private final ImageView clear;
    private final LinearLayout idleBox, resultsBox;
    private final List<Track> resultTracks = new ArrayList<>();
    private final List<SpotifyApi.Item> resultArtists = new ArrayList<>();
    private final List<SpotifyApi.Item> resultAlbums = new ArrayList<>();
    private int searchGen = 0;
    private String lastQuery = "";
    private Runnable pendingSearch;

    SearchScreen(MainActivity a) {
        this.a = a;
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.BG);

        // ---- верхняя панель: домой + строка поиска
        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(6));

        FrameLayout homeBtn = new FrameLayout(a);
        homeBtn.setBackground(UiKit.circle(UiKit.CARD));
        ImageView hi = new ImageView(a);
        hi.setImageResource(R.drawable.encore_icon_home);
        hi.setColorFilter(Color.WHITE);
        homeBtn.addView(hi, new FrameLayout.LayoutParams(a.dp(20), a.dp(20), Gravity.CENTER));
        homeBtn.setClickable(true);
        homeBtn.setOnClickListener(v -> a.showTab(0));
        top.addView(homeBtn, new LinearLayout.LayoutParams(a.dp(40), a.dp(40)));

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(UiKit.gd(a, UiKit.CARD, ThemeEngine.current().chipRadiusDp));
        box.setPadding(a.dp(14), 0, a.dp(10), 0);

        box.addView(UiKit.icon(a, R.drawable.encore_icon_search, UiKit.SUB, 19));

        input = new EditText(a);
        input.setBackground(null);
        input.setHint("Что хочешь включить?");
        input.setHintTextColor(UiKit.HINT);
        input.setTextColor(UiKit.TEXT);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setTypeface(Fonts.uiRegular());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(a.dp(9), 0, a.dp(6), 0);
        input.setIncludeFontPadding(false);
        box.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        clear = UiKit.icon(a, R.drawable.encore_icon_x, UiKit.SUB, 18);
        clear.setVisibility(View.GONE);
        clear.setClickable(true);
        clear.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        clear.setOnClickListener(v -> {
            input.setText("");
            resultTracks.clear();
            lastQuery = "";
            showIdle();
        });
        box.addView(clear);

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        blp.setMargins(a.dp(10), 0, 0, 0);
        top.addView(box, blp);
        page.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString().trim();
                clear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                a.ui.removeCallbacks(pendingSearch);
                if (q.isEmpty()) {
                    searchGen++;
                    lastQuery = "";
                    showIdle();
                    return;
                }
                pendingSearch = () -> doSearch(q, 0);
                a.ui.postDelayed(pendingSearch, 380);
            }
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                String q = input.getText().toString().trim();
                if (!q.isEmpty()) {
                    a.ui.removeCallbacks(pendingSearch);
                    Store.addSearch(a, q);
                    doSearch(q, 0);
                    a.hideKeyboard();
                }
                return true;
            }
            return false;
        });

        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        LinearLayout container = new LinearLayout(a);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(28));

        idleBox = new LinearLayout(a);
        idleBox.setOrientation(LinearLayout.VERTICAL);
        container.addView(idleBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        resultsBox = new LinearLayout(a);
        resultsBox.setOrientation(LinearLayout.VERTICAL);
        container.addView(resultsBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sv.addView(container);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        view = page;
        showIdle();
    }

    void focusInput() {
        try {
            input.requestFocus();
            input.postDelayed(() -> {
                try {
                    android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager)
                            a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                    if (im != null) im.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                } catch (Throwable ignored) {}
            }, 150);
        } catch (Throwable ignored) {}
    }

    void showIdle() {
        idleBox.setVisibility(View.VISIBLE);
        resultsBox.removeAllViews();
        a.searchBinders.clear();
        idleBox.removeAllViews();
        List<String> recent = Store.getSearches(a);
        if (!recent.isEmpty()) {
            idleBox.addView(UiKit.bigSectionTitle(a, "Недавние запросы"));
            FlowLayout flow = new FlowLayout(a, a.dp(8), a.dp(8));
            for (final String q : recent) {
                TextView chip = UiKit.chip(a, q, false, 13.5f);
                chip.setOnClickListener(v -> startSearch(q));
                flow.addView(chip);
            }
            idleBox.addView(flow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            idleBox.addView(UiKit.spacer(a, 22));
        }
        idleBox.addView(UiKit.bigSectionTitle(a, "Обзор жанров"));
        // сетка жанров 2 колонки
        for (int i = 0; i < GENRES.length; i += 2) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, a.dp(10));
            for (int k = 0; k < 2; k++) {
                int idx = i + k;
                if (idx >= GENRES.length) break;
                final String g = GENRES[idx];
                TextView cell = UiKit.tv(a, g, 16f, Color.WHITE, Fonts.titleBold());
                cell.setBackground(UiKit.gd(a, GENRE_COLORS[idx % GENRE_COLORS.length], ThemeEngine.current().cardRadiusDp));
                cell.setPadding(a.dp(14), a.dp(16), a.dp(10), a.dp(16));
                cell.setSingleLine(true);
                cell.setEllipsize(TextUtils.TruncateAt.END);
                cell.setClickable(true);
                cell.setOnClickListener(v -> startSearch(g));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, a.dp(58), 1f);
                if (k == 0) clp.setMargins(0, 0, a.dp(5), 0); else clp.setMargins(a.dp(5), 0, 0, 0);
                row.addView(cell, clp);
            }
            idleBox.addView(row, rlp);
        }
    }

    void startSearch(String q) {
        a.showTab(1);
        input.setText(q);
        input.setSelection(q.length());
        a.ui.removeCallbacks(pendingSearch);
        Store.addSearch(a, q);
        doSearch(q, 0);
        a.hideKeyboard();
    }

    /** Вызывается из MainActivity, когда WebView поймал токен. */
    void onTokenReady() {
        if (!lastQuery.isEmpty() && input.getText().length() > 0) doSearch(lastQuery, 0);
    }

    void doSearch(final String q, final int attempt) {
        lastQuery = q;
        final int gen = ++searchGen;
        idleBox.setVisibility(View.GONE);
        resultsBox.removeAllViews();
        a.searchBinders.clear();
        if (!a.isOnline()) {
            renderOfflineResults(q);
            return;
        }
        if (a.authToken.isEmpty()) {
            // Без входа в Spotify поиск всё равно работает через публичный каталог Deezer (ПК и Spotify не нужны!)
            resultsBox.addView(centerMsg("Ищем…", UiKit.SUB));
            new Thread(() -> {
                final SpotifyApi.Results r = Recs.searchFullDeezer(q);
                a.runOnUiThread(() -> {
                    if (gen != searchGen) return;
                    renderResults(r, q);
                });
            }, "sp-dz-search").start();
            return;
        }
        resultsBox.addView(centerMsg("Ищем…", UiKit.SUB));
        new Thread(() -> {
            try {
                final SpotifyApi.Results r = SpotifyApi.search(q, a.authToken);
                a.runOnUiThread(() -> { if (gen == searchGen) renderResults(r, q); });
            } catch (final SpotifyApi.AuthException ae) {
                a.runOnUiThread(() -> {
                    if (gen != searchGen) return;
                    a.onTokenExpired();
                    resultsBox.removeAllViews();
                    if (attempt < 4) {
                        resultsBox.addView(centerMsg("Обновляем сессию Spotify…", UiKit.SUB));
                        a.ui.postDelayed(() -> { if (gen == searchGen) doSearch(q, attempt + 1); }, 2500);
                        return;
                    }
                    resultsBox.addView(centerMsg("Сессия Spotify истекла — войдите заново.", UiKit.SUB));
                    resultsBox.addView(loginButton());
                });
            } catch (final Throwable e) {
                Log.w(TAG, "search: " + e);
                a.runOnUiThread(() -> {
                    if (gen != searchGen) return;
                    resultsBox.removeAllViews();
                    resultsBox.addView(centerMsg("Ошибка сети: " + e.getMessage(), UiKit.SUB));
                });
            }
        }, "sp-search").start();
    }

    private void renderOfflineResults(String q) {
        String needle = q.toLowerCase();
        List<Track> localHits = new ArrayList<>();
        List<Track> otherHits = new ArrayList<>();
        for (Track t : a.mergedLibrary()) {
            if (t == null) continue;
            String hay = ((t.title == null ? "" : t.title) + " " + (t.artists == null ? "" : t.artists)
                    + " " + (t.album == null ? "" : t.album)).toLowerCase();
            if (!hay.contains(needle)) continue;
            if (LocalLibrary.has(a, t.id)) localHits.add(t);
            else otherHits.add(t);
        }
        List<Track> hits = new ArrayList<>(localHits);
        hits.addAll(otherHits);
        resultsBox.removeAllViews();
        a.searchBinders.clear();
        resultTracks.clear();
        resultTracks.addAll(hits);
        if (hits.isEmpty()) {
            resultsBox.addView(centerMsg("Нет интернета — на устройстве ничего не найдено по запросу «" + q + "»", UiKit.SUB));
            return;
        }
        resultsBox.addView(sectionTitle("Найдено на устройстве (оффлайн)"));
        for (int i = 0; i < hits.size(); i++) {
            final int idx = i;
            final Track t = hits.get(i);
            resultsBox.addView(UiKit.trackRow(a, t, null, true, a.searchBinders,
                    v -> a.playFromList(resultTracks, idx),
                    v -> { a.openAddToPlaylistDialog(t); return true; }),
                    new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private TextView loginButton() {
        TextView btn = UiKit.tv(a, "  Войти в Spotify  ", 14f, UiKit.ACCENT_TEXT, Fonts.uiBold());
        btn.setBackground(UiKit.gd(a, UiKit.GREEN, 20f));
        btn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
        btn.setClickable(true);
        btn.setOnClickListener(v -> a.showLogin());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        btn.setLayoutParams(lp);
        return btn;
    }

    private TextView centerMsg(String s, int color) {
        TextView t = UiKit.tv(a, s, 15f, color, Fonts.uiRegular());
        t.setGravity(Gravity.CENTER);
        t.setPadding(a.dp(24), a.dp(36), a.dp(24), a.dp(20));
        t.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return t;
    }

    private void renderResults(final SpotifyApi.Results r, final String q) {
        resultsBox.removeAllViews();
        a.searchBinders.clear();
        resultTracks.clear();
        resultTracks.addAll(r.tracks);
        resultArtists.clear();
        resultArtists.addAll(r.artists);
        resultAlbums.clear();
        resultAlbums.addAll(r.albums);

        if (r.tracks.isEmpty() && r.artists.isEmpty() && r.albums.isEmpty() && r.playlists.isEmpty()) {
            resultsBox.addView(centerMsg("Ничего не найдено по запросу «" + q + "»", UiKit.SUB));
            return;
        }

        if (!r.tracks.isEmpty()) {
            resultsBox.addView(sectionTitle("Треки"));
            for (int i = 0; i < r.tracks.size(); i++) {
                final int idx = i;
                final Track t = r.tracks.get(i);
                resultsBox.addView(UiKit.trackRow(a, t, null, true, a.searchBinders,
                        v -> a.playFromList(resultTracks, idx),
                        v -> { a.openAddToPlaylistDialog(t); return true; }),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            resultsBox.addView(UiKit.spacer(a, 16));
        }
        if (!r.artists.isEmpty()) {
            resultsBox.addView(sectionTitle("Исполнители"));
            for (final SpotifyApi.Item ar : r.artists) {
                final List<Track> known = new ArrayList<>();
                for (Track t : r.tracks) if (t.artists != null && t.artists.toLowerCase().contains(ar.title.toLowerCase())) known.add(t);
                resultsBox.addView(itemRow(ar, true, v -> a.openArtistPage(ar.title, ar.art, known, ar.uri)));
            }
            resultsBox.addView(UiKit.spacer(a, 16));
        }
        if (!r.albums.isEmpty()) {
            resultsBox.addView(sectionTitle("Альбомы"));
            for (final SpotifyApi.Item al : r.albums) {
                final List<Track> known = new ArrayList<>();
                for (Track t : r.tracks) if (al.title.equalsIgnoreCase(t.album == null ? "" : t.album)) known.add(t);
                resultsBox.addView(itemRow(al, false, v -> {
                    String albArt = al.subtitle == null ? ""
                            : (al.subtitle.startsWith("Альбом · ") ? al.subtitle.substring("Альбом · ".length())
                            : ("Альбом".equals(al.subtitle) ? "" : al.subtitle));
                    a.openAlbumPage(al.title, albArt, al.art, known, al.uri);
                }));
            }
            resultsBox.addView(UiKit.spacer(a, 16));
        }
        if (!r.playlists.isEmpty()) {
            resultsBox.addView(sectionTitle("Плейлисты"));
            for (final SpotifyApi.Item pl : r.playlists) {
                resultsBox.addView(itemRow(pl, false, v -> {
                    if (pl.uri != null && pl.uri.startsWith("spotify:playlist:")) {
                        SpotifySync.Entity e = new SpotifySync.Entity();
                        e.kind = "playlist";
                        e.uri = pl.uri;
                        e.name = pl.title;
                        e.art = pl.art;
                        a.openSpotifyPlaylist(e);
                    } else {
                        startSearch(pl.title);
                    }
                }));
            }
        }
    }

    private TextView sectionTitle(String s) {
        TextView t = UiKit.tv(a, s, 20f, UiKit.TEXT, Fonts.titleBold());
        t.setPadding(0, a.dp(8), 0, a.dp(8));
        return t;
    }

    private View itemRow(final SpotifyApi.Item aItem, boolean roundArt, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, a.dp(5), 0, a.dp(5));
        row.setClickable(true);
        row.setOnClickListener(click);

        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        UiKit.round(a, art, roundArt ? 24f : 4f);
        row.addView(art, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
        ArtLoader.load(a, art, aItem.art);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(a.dp(12), 0, a.dp(8), 0);
        TextView title = UiKit.tv(a, aItem.title, 15.5f, UiKit.TEXT, Fonts.uiRegular());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        TextView sub = UiKit.tv(a, aItem.subtitle, 13f, UiKit.SUB, Fonts.uiRegular());
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(title);
        col.addView(sub, UiKit.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(2), 0, 0));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }
}
