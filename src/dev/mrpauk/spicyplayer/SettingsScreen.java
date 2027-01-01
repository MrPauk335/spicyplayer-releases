package dev.mrpauk.spicyplayer;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.List;

/**
 * Отдельная вкладка «Настройки» (модульная):
 *  0) Магазин (Spicetify-style Marketplace: темы с полной сменой раскладки + JS-плагины);
 *  1) Конструктор UI (свободная настройка макета плеера, навигации, мини-плеера и модулей Главной);
 *  2) Приватность (перенесена из Профиля);
 *  3) Система (кэш, автоскачка, экспорт в AIMP/Music, Spicy Lyrics, импорт Spotify).
 */
final class SettingsScreen {

    private final MainActivity a;
    final View view;
    private final LinearLayout body;
    private final TextView[] tabs = new TextView[4];
    private int curTab = 0;

    SettingsScreen(MainActivity a) {
        this(a, 0);
    }

    SettingsScreen(MainActivity a, int initialTab) {
        this.a = a;
        if (initialTab >= 0 && initialTab < tabs.length) curTab = initialTab;
        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.BG);

        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(4));
        TextView title = UiKit.tv(a, "Настройки", 27f, UiKit.TEXT, Fonts.titleXBold());
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout tabRow = new LinearLayout(a);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(a.dp(16), a.dp(6), a.dp(16), a.dp(6));
        String[] names = { "Магазин", "Конструктор UI", "Друзья", "Система" };
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            tabs[i] = UiKit.chip(a, names[i], i == curTab, 13f);
            tabs[i].setOnClickListener(v -> showTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, a.dp(8), 0);
            tabRow.addView(tabs[i], lp);
        }
        hsv.addView(tabRow);
        page.addView(hsv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(32));
        sv.addView(body);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        view = page;
        refresh();
    }

    int getCurTab() {
        return curTab;
    }

    void showTab(int idx) {
        if (idx < 0 || idx >= tabs.length) return;
        curTab = idx;
        for (int k = 0; k < tabs.length; k++) UiKit.styleChip(tabs[k], k == idx);
        refresh();
    }

    void refresh() {
        body.removeAllViews();
        if (curTab == 0) renderMarketplace();
        else if (curTab == 1) renderUiBuilder();
        else if (curTab == 2) renderPrivacy();
        else renderSystem();
    }

    // ------------------------------------------------------------ 0. Магазин (Spicetify Marketplace)

    private void renderMarketplace() {
        // Темы
        LinearLayout tCard = card();
        tCard.addView(sectionTitle("МАГАЗИН · ТЕМЫ И МАКЕТЫ"));
        TextView th = UiKit.tv(a, "Каждая тема меняет не только цвета, но и сам макет плеера (Full-Bleed обложка, Винил, Минимализм, плавающая навигация, углы).", 12f, UiKit.SUB, Fonts.uiRegular());
        th.setPadding(0, a.dp(4), 0, a.dp(10));
        tCard.addView(th);

        ThemeEngine.Theme cur = ThemeEngine.current();
        for (final ThemeEngine.Theme t : ThemeEngine.all(a)) {
            boolean active = t.id.equals(cur.id);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.gd(a, active ? UiKit.WHITE12 : UiKit.BG, ThemeEngine.current().cardRadiusDp));
            row.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));
            row.setClickable(true);
            row.setOnClickListener(v -> {
                ThemeEngine.select(a, t.id);
                a.toast("Установлена тема: " + t.name);
                a.recreate();
            });

            FrameLayout sw = new FrameLayout(a);
            sw.setBackground(UiKit.circle(t.bg));
            View dot = new View(a);
            dot.setBackground(UiKit.circle(t.accent));
            sw.addView(dot, new FrameLayout.LayoutParams(a.dp(14), a.dp(14), Gravity.CENTER));
            row.addView(sw, new LinearLayout.LayoutParams(a.dp(32), a.dp(32)));

            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(a.dp(10), 0, a.dp(8), 0);
            col.addView(UiKit.tv(a, t.name + (active ? "  ✓" : ""), 14.5f, active ? UiKit.GREEN : UiKit.TEXT, Fonts.uiBold()));
            TextView meta = UiKit.tv(a, playerStyleRu(t.playerStyle) + " · " + navStyleRu(t.navStyle) + " · " + miniStyleRu(t.miniPlayerStyle), 11f, UiKit.GREEN, Fonts.uiRegular());
            meta.setPadding(0, a.dp(2), 0, 0);
            col.addView(meta);
            TextView d = UiKit.tv(a, t.description, 11.5f, UiKit.SUB, Fonts.uiRegular());
            d.setPadding(0, a.dp(2), 0, 0);
            col.addView(d);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, a.dp(8));
            tCard.addView(row, rlp);
        }
        tCard.addView(pillBtn("+ Создать / вставить JSON-тему", UiKit.GREEN, UiKit.ACCENT_TEXT, this::openThemeEditor));
        body.addView(tCard, cardLp());

        // Плагины
        LinearLayout pCard = card();
        pCard.addView(sectionTitle("МАГАЗИН · ПЛАГИНЫ (JS ENGINE)"));
        TextView ph = UiKit.tv(a, "Устанавливай готовые плагины или пиши свои на JS с доступом к SpicyAPI и fetch(). Тап по плагину показывает его исходник.", 12f, UiKit.SUB, Fonts.uiRegular());
        ph.setPadding(0, a.dp(4), 0, a.dp(10));
        pCard.addView(ph);

        PluginManager pm = PluginManager.get(a);
        for (final PluginManager.PluginInfo p : pm.list()) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.gd(a, UiKit.BG, ThemeEngine.current().cardRadiusDp));
            row.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));

            LinearLayout col = new LinearLayout(a);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setClickable(true);
            col.setOnClickListener(v -> showPluginCodeDialog(p));
            col.addView(UiKit.tv(a, p.name, 14f, UiKit.TEXT, Fonts.uiBold()));
            TextView d = UiKit.tv(a, p.description, 11.5f, UiKit.SUB, Fonts.uiRegular());
            d.setPadding(0, a.dp(2), 0, 0);
            col.addView(d);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            row.addView(pillBtn(p.enabled ? "Вкл" : "Установить",
                    p.enabled ? UiKit.GREEN : UiKit.WHITE12,
                    p.enabled ? UiKit.ACCENT_TEXT : UiKit.TEXT,
                    () -> {
                        pm.setEnabled(p.id, !p.enabled);
                        a.toast(p.name + ": " + (!p.enabled ? "активен" : "отключён"));
                        a.refreshHome();
                        refresh();
                    }));

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, 0, 0, a.dp(8));
            pCard.addView(row, rlp);
        }
        pCard.addView(pillBtn("+ Написать свой JS-плагин", UiKit.GREEN, UiKit.ACCENT_TEXT, () ->
                openPluginEditor("", "// @name Мой плагин\n// @desc Описание\nSpicyAPI.on('trackChange', function(t) {\n  SpicyAPI.toast('Играет: ' + t.title);\n});\n")));
        body.addView(pCard, cardLp());
    }

    // ------------------------------------------------------------ 1. Конструктор UI (свобода над плеером)

    private void renderUiBuilder() {
        ThemeEngine.Theme cur = ThemeEngine.current();

        // 1. Макет экрана «Сейчас играет»
        LinearLayout c1 = card();
        c1.addView(sectionTitle("МАКЕТ ПЛЕЕРА (NOW PLAYING)"));
        addOptionRow(c1, new String[]{"classic", "fullbleed", "vinyl", "minimal"},
                new String[]{"Классика", "Full-Bleed фон", "Винил", "Минимализм"},
                cur.playerStyle, val -> {
                    ThemeEngine.setOverride(a, "ov_player", val);
                    a.recreate();
                });
        body.addView(c1, cardLp());

        // 2. Нижняя навигация
        LinearLayout c2 = card();
        c2.addView(sectionTitle("СТИЛЬ НАВИГАЦИИ"));
        addOptionRow(c2, new String[]{"bottom", "pill", "icons_only"},
                new String[]{"Нижний бар", "Плавающая капсула", "Только иконки"},
                cur.navStyle, val -> {
                    ThemeEngine.setOverride(a, "ov_nav", val);
                    a.recreate();
                });
        body.addView(c2, cardLp());

        // 3. Мини-плеер
        LinearLayout c3 = card();
        c3.addView(sectionTitle("СТИЛЬ МИНИ-ПЛЕЕРА"));
        addOptionRow(c3, new String[]{"floating", "docked", "compact"},
                new String[]{"Плавающий", "Во всю ширину", "Компактный"},
                cur.miniPlayerStyle, val -> {
                    ThemeEngine.setOverride(a, "ov_mini", val);
                    a.recreate();
                });
        body.addView(c3, cardLp());

        // 4. Модули Главной
        LinearLayout c4 = card();
        c4.addView(sectionTitle("МОДУЛИ ГЛАВНОЙ СТРАНИЦЫ"));
        TextView hint = UiKit.tv(a, "Включай и отключай любые блоки Главной, чтобы собрать свой идеальный экран:", 12f, UiKit.SUB, Fonts.uiRegular());
        hint.setPadding(0, a.dp(4), 0, a.dp(8));
        c4.addView(hint);
        String[][] mods = {
                {"tiles", "Быстрые плитки 2×N"},
                {"playlists", "Полка «Плейлисты»"},
                {"recs", "Рекомендации по вкусу"},
                {"forYou", "Карусель «Для тебя»"},
                {"albums", "Альбомы"}
        };
        for (final String[] m : mods) {
            final boolean on = cur.hasHomeModule(m[0]);
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, a.dp(6), 0, a.dp(6));
            row.addView(UiKit.tv(a, m[1], 14f, UiKit.TEXT, Fonts.uiRegular()),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(pillBtn(on ? "Показан" : "Скрыт",
                    on ? UiKit.GREEN : UiKit.WHITE12,
                    on ? UiKit.ACCENT_TEXT : UiKit.SUB,
                    () -> toggleHomeModule(m[0], !on)));
            c4.addView(row);
        }
        body.addView(c4, cardLp());

        if (ThemeEngine.hasOverrides(a)) {
            LinearLayout resetCard = card();
            resetCard.addView(sectionTitle("СБРОС КОНСТРУКТОРА"));
            TextView rh = UiKit.tv(a, "Сейчас активны ручные настройки поверх темы «" + cur.name + "».", 12f, UiKit.SUB, Fonts.uiRegular());
            rh.setPadding(0, a.dp(4), 0, a.dp(10));
            resetCard.addView(rh);
            resetCard.addView(pillBtn("Сбросить к макету темы", UiKit.WHITE12, UiKit.TEXT, () -> {
                ThemeEngine.clearOverrides(a);
                a.toast("Макет сброшен к теме «" + ThemeEngine.current().name + "»");
                a.recreate();
            }));
            body.addView(resetCard, cardLp());
        }
    }

    private void addOptionRow(LinearLayout parent, String[] values, String[] labels, String current,
                              final java.util.function.Consumer<String> onPick) {
        FlowLayout row = new FlowLayout(a, a.dp(8), a.dp(8));
        row.setPadding(0, a.dp(10), 0, 0);
        for (int i = 0; i < values.length; i++) {
            final String v = values[i];
            boolean act = v.equals(current);
            TextView b = pillBtn(labels[i], act ? UiKit.GREEN : UiKit.WHITE12, act ? UiKit.ACCENT_TEXT : UiKit.TEXT, () -> onPick.accept(v));
            row.addView(b);
        }
        parent.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void toggleHomeModule(String mod, boolean enable) {
        String[] all = {"tiles", "playlists", "recs", "forYou", "albums"};
        ThemeEngine.Theme cur = ThemeEngine.current();
        StringBuilder sb = new StringBuilder();
        for (String m : all) {
            boolean keep = m.equals(mod) ? enable : cur.hasHomeModule(m);
            if (keep) {
                if (sb.length() > 0) sb.append(',');
                sb.append(m);
            }
        }
        String val = sb.length() == 0 ? "none" : sb.toString();
        ThemeEngine.setOverride(a, "ov_home", val);
        a.refreshHome();
        refresh();
    }

    // ------------------------------------------------------------ 2. Приватность (перенесено из Профиля)

    private void renderPrivacy() {
        final Social s = Social.get(a);
        LinearLayout card = card();
        card.addView(sectionTitle("ПРИВАТНОСТЬ ПРОФИЛЯ"));
        TextView h = UiKit.tv(a, "Управляй тем, что видят твои друзья в твоём профиле и статусе.", 12f, UiKit.SUB, Fonts.uiRegular());
        h.setPadding(0, a.dp(4), 0, a.dp(10));
        card.addView(h);

        addToggleRow(card, "Показывать мои плейлисты", "Друзья смогут открывать твои публичные плейлисты", s.isShowPlaylists(), v -> { s.setShowPlaylists(v); refresh(); });
        addToggleRow(card, "Показывать вкусы и Blend", "Топ-артисты и расчёт совпадения в Blend-миксах", s.isShowTaste(), v -> { s.setShowTaste(v); refresh(); });
        addToggleRow(card, "Показывать текущий трек", "Статус «что ты слушаешь прямо сейчас» у друзей", s.isShowNowPlaying(), v -> { s.setShowNowPlaying(v); refresh(); });
        body.addView(card, cardLp());

        // Список друзей и быстрая ссылка-приглашение прямо в Настройках
        LinearLayout fCard = card();
        fCard.addView(sectionTitle("ДРУЗЬЯ И СОВМЕСТНОЕ ПРОСЛУШИВАНИЕ"));
        List<Social.Friend> fl = s.friends();
        TextView fInfo = UiKit.tv(a, fl.isEmpty()
                ? "Друзей пока нет — добавь друга по ID в Профиле или отправь ссылку-приглашение."
                : "Друзей: " + fl.size() + " · Приглашения приходят системным уведомлением и передают всю очередь треков.",
                12.5f, UiKit.SUB, Fonts.uiRegular());
        fInfo.setPadding(0, a.dp(6), 0, a.dp(10));
        fCard.addView(fInfo);
        LinearLayout fRow = new LinearLayout(a);
        fRow.setOrientation(LinearLayout.HORIZONTAL);
        fRow.addView(pillBtn("Открыть друзей", UiKit.WHITE12, UiKit.TEXT, () -> a.showTab(3)));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMargins(a.dp(8), 0, 0, 0);
        fRow.addView(pillBtn("Ссылка-приглашение", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
            String link = s.createInviteLink();
            android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(android.content.Intent.EXTRA_TEXT, "Слушаем музыку вместе в SpicyPlayer: " + link);
            try { a.startActivity(android.content.Intent.createChooser(send, "Пригласить")); } catch (Throwable ignored) {}
        }), flp);
        fCard.addView(fRow);
        body.addView(fCard, cardLp());
    }

    private void addToggleRow(LinearLayout parent, String title, String sub, final boolean on,
                              final java.util.function.Consumer<Boolean> onToggle) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, a.dp(8), 0, a.dp(8));
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(UiKit.tv(a, title, 14f, UiKit.TEXT, Fonts.uiBold()));
        col.addView(UiKit.tv(a, sub, 11.5f, UiKit.SUB, Fonts.uiRegular()));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(pillBtn(on ? "Открыто" : "Скрыто",
                on ? UiKit.GREEN : UiKit.WHITE12,
                on ? UiKit.ACCENT_TEXT : UiKit.SUB,
                () -> onToggle.accept(!on)));
        parent.addView(row);
    }

    // ------------------------------------------------------------ 3. Система

    private void renderSystem() {
        // Оффлайн и AIMP
        LinearLayout c1 = card();
        c1.addView(sectionTitle("ВОСПРОИЗВЕДЕНИЕ И ОФФЛАЙН"));
        DeviceSync ds = DeviceSync.get(a);
        boolean auto = ds.isAutoDownloadEnabled();
        boolean econ = ds.isEconomyQuality();
        DeviceSync.StorageStats st = ds.storageStats();
        int libLocal = a.localTracks().size();
        int diskLocal = LocalLibrary.count(a);
        long mb = st.usedMb();
        int lim = st.maxMb;
        String countText = libLocal + " " + UiKit.tracksWord(libLocal);
        if (diskLocal > libLocal) countText += " (+" + (diskLocal - libLocal) + " временных)";
        boolean askDl = ds.isAskBeforeDownload();
        String limText = lim == 0 ? "без лимита" : (lim + " МБ");
        String note = "Сохранено: " + countText + " · " + mb + " МБ (лимит " + limText + ").\n"
                + "Защищено: " + st.protectedMb() + " МБ (лайки, недавние, ручные) · кэш: " + st.evictableMb() + " МБ.\n"
                + (lim > 0 && st.protectedMb() >= lim
                ? "Лимит полностью занят защищёнными треками — автоскачка на паузе, а новые ручные загрузки могут превысить лимит."
                : "Защищённые треки не удаляются автоматически; при нехватке места сначала очищается кэш.");
        TextView info = UiKit.tv(a, note, 12.5f, (lim > 0 && st.protectedMb() >= lim) ? UiKit.AMBER : UiKit.SUB, Fonts.uiRegular());
        info.setPadding(0, a.dp(6), 0, a.dp(10));
        c1.addView(info);
        FlowLayout r1 = new FlowLayout(a, a.dp(8), a.dp(8));
        r1.addView(pillBtn("Очистить лишние", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
            int[] res = ds.cleanupNonPreferred();
            a.toast(res[0] > 0
                    ? ("Удалено лишних: " + res[0] + " " + UiKit.tracksWord(res[0]) + " (" + res[1] + " МБ)")
                    : "Все скачанные треки из плейлистов и рекомендаций");
            refresh();
        }));
        r1.addView(pillBtn("Очистить редкие", UiKit.WHITE12, UiKit.TEXT, () -> {
            long freed = ds.cleanupRarelyPlayed();
            a.toast(freed > 0 ? ("Освобождено " + freed + " МБ") : "Все скачанные треки в недавних/лайках");
            refresh();
        }));
        r1.addView(pillBtn(auto ? "Автоскачка: Вкл" : "Автоскачка: Выкл",
                auto ? UiKit.GREEN : UiKit.WHITE12, auto ? UiKit.ACCENT_TEXT : UiKit.TEXT,
                () -> a.openAutoDownloadDialog(this::refresh)));
        r1.addView(pillBtn(askDl ? "Спрашивать: Вкл" : "Спрашивать: Выкл",
                askDl ? UiKit.GREEN : UiKit.WHITE12, askDl ? UiKit.ACCENT_TEXT : UiKit.TEXT,
                () -> { ds.setAskBeforeDownload(!askDl); refresh(); }));
        r1.addView(pillBtn("В Music (AIMP)", UiKit.WHITE12, UiKit.TEXT, this::exportAllToMusic));
        c1.addView(r1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addOptionRow(c1, new String[]{"512", "1024", "2048", "0"},
                new String[]{"512 МБ", "1 ГБ", "2 ГБ", "Без лимита"},
                String.valueOf(lim), val -> {
                    try { ds.setMaxMb(Integer.parseInt(val)); } catch (Throwable ignored) {}
                    a.toast("0".equals(val) ? "Лимит снят — всё недостающее докачается" : ("Лимит: " + val + " МБ"));
                    refresh();
                });
        TextView qLbl = UiKit.tv(a, "КАЧЕСТВО ЗАГРУЗКИ (для новых треков)", 11f, UiKit.SUB, Fonts.uiBold());
        qLbl.setLetterSpacing(0.06f);
        qLbl.setPadding(0, a.dp(10), 0, a.dp(4));
        c1.addView(qLbl);
        addOptionRow(c1, new String[]{"high", "econ"},
                new String[]{"Обычное (128 кбит/с)", "Эконом (48 кбит/с)"},
                econ ? "econ" : "high", val -> {
                    boolean on = "econ".equals(val);
                    ds.setEconomyQuality(on);
                    a.toast(on ? "Новые треки будут качаться в 48 кбит/с (~в 2.5× меньше места)"
                            : "Новые треки будут качаться в 128 кбит/с");
                    refresh();
                });
        body.addView(c1, cardLp());

        // Тексты песен
        LinearLayout c2 = card();
        c2.addView(sectionTitle("ТЕКСТЫ ПЕСЕН"));
        boolean hasKey = !SpicyLyricsApi.getKey(a).isEmpty();
        TextView lInfo = UiKit.tv(a, hasKey
                ? "Подключены послоговые тексты. Всё сохраняется для работы без интернета."
                : "Тексты подгружаются автоматически и сохраняются для работы без интернета.", 12.5f, UiKit.SUB, Fonts.uiRegular());
        lInfo.setPadding(0, a.dp(6), 0, a.dp(10));
        c2.addView(lInfo);
        c2.addView(pillBtn("Очистить сохранённые тексты", UiKit.WHITE12, UiKit.TEXT, () -> {
            LyricsRepository.clearCache(a);
            a.toast("Сохранённые тексты очищены");
        }));
        body.addView(c2, cardLp());

        // Обновления приложения (облако GitHub Releases)
        LinearLayout cUpd = card();
        cUpd.addView(sectionTitle("ОБНОВЛЕНИЯ ПРИЛОЖЕНИЯ"));
        String vName = Updater.currentVersionName(a);
        long vCode = Updater.currentVersionCode(a);
        TextView uInfo = UiKit.tv(a, "Установлена версия " + vName + " (сборка " + vCode + ").\nНовые версии приходят автоматически из облака.", 12.5f, UiKit.SUB, Fonts.uiRegular());
        uInfo.setPadding(0, a.dp(6), 0, a.dp(10));
        cUpd.addView(uInfo);
        LinearLayout ru = new LinearLayout(a);
        ru.setOrientation(LinearLayout.HORIZONTAL);
        ru.addView(pillBtn("Проверить обновления", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> Updater.check(a, true)));
        LinearLayout.LayoutParams lpu = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpu.setMargins(a.dp(8), 0, 0, 0);
        ru.addView(pillBtn("Ссылка для друзей", UiKit.WHITE12, UiKit.TEXT, () -> {
            android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(android.content.Intent.EXTRA_TEXT, "Скачай SpicyPlayer (Android): " + Updater.DOWNLOAD_PAGE_URL + "\nПрямая ссылка на APK: " + Updater.DIRECT_APK_URL);
            try { a.startActivity(android.content.Intent.createChooser(send, "Поделиться SpicyPlayer")); } catch (Throwable ignored) {}
        }), lpu);
        cUpd.addView(ru);
        body.addView(cUpd, cardLp());

        // Привязка к Spotify и перенос профиля на другое устройство
        LinearLayout cBak = card();
        cBak.addView(sectionTitle("ПРОФИЛЬ И СОХРАНЕНИЕ"));
        Social soc = Social.get(a);
        String spStatus;
        if (soc.isSpotifyLinked()) {
            String spName = soc.linkedSpotifyName().isEmpty() ? soc.linkedSpotifyId() : soc.linkedSpotifyName();
            long ms = soc.lastCloudSyncMs();
            String when = ms <= 0 ? "сохранится автоматически"
                    : ((System.currentTimeMillis() - ms) < 60_000L ? "только что"
                    : (((System.currentTimeMillis() - ms) / 60_000L) + " мин назад"));
            spStatus = "Привязан к Spotify: " + spName + "\nСохранено автоматически: " + when
                    + ".\nПри смене телефона просто войди в Spotify — друзья, плейлисты и лайки вернутся сами.";
        } else {
            spStatus = "Войди в Spotify ниже — друзья, плейлисты и лайки сохранятся сами и вернутся на новом телефоне.";
        }
        TextView bInfo = UiKit.tv(a, spStatus, 12.5f, UiKit.SUB, Fonts.uiRegular());
        bInfo.setPadding(0, a.dp(6), 0, a.dp(10));
        cBak.addView(bInfo);
        FlowLayout rb = new FlowLayout(a, a.dp(8), a.dp(8));
        if (soc.isSpotifyLinked()) {
            rb.addView(pillBtn("Сохранить в облако", UiKit.GREEN, UiKit.ACCENT_TEXT, () -> {
                soc.syncCloudNow();
                refresh();
            }));
            rb.addView(pillBtn("Отвязать", UiKit.WHITE12, UiKit.TEXT, () -> {
                soc.unlinkSpotifyAccount();
                a.toast("Spotify отвязан от облачного бэкапа");
                refresh();
            }));
        }
        rb.addView(pillBtn("Сохранить копию", UiKit.WHITE12, UiKit.TEXT, a::exportBackup));
        rb.addView(pillBtn("Восстановить копию", UiKit.WHITE12, UiKit.TEXT, a::pickBackupFile));
        cBak.addView(rb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(cBak, cardLp());

        // Синхронизация воспроизведения со Spotify (автономно на телефоне без ПК и на компьютере)
        LinearLayout cMirror = card();
        cMirror.addView(sectionTitle("СИНХРОНИЗАЦИЯ СО SPOTIFY"));
        boolean mOn = PcSync.enabled(a);
        boolean mFocus = PcSync.ignoreFocus(a);
        SpicyConnect sc = SpicyConnect.get(a);
        boolean selfOnly = SpicyConnect.TARGET_SELF.equals(sc.target());
        String targetId = sc.effectiveTarget();
        String targetName = "";
        for (SpicyConnect.Device d : sc.devices()) {
            if (d.id.equals(targetId)) { targetName = d.title(); break; }
        }
        String mStatus;
        if (!sc.ready()) {
            mStatus = "Войди в Spotify ниже — синхронизация заработает автономно прямо на телефоне.";
        } else if (selfOnly) {
            mStatus = sc.isSelfPlayerSupported()
                    ? (sc.isSelfActive()
                        ? "Режим: автономно на телефоне (активно, без ПК)."
                        : "Режим: автономно на телефоне (без ПК) — включи любой трек.")
                    : "Автономный режим отклонён Spotify (" + sc.selfError() + ").";
        } else if (!targetName.isEmpty()) {
            mStatus = "Подключено к устройству: " + targetName + " (без него переключится на телефон).";
        } else if (sc.isSelfPlayerSupported()) {
            mStatus = sc.isSelfActive()
                    ? "Работает автономно на этом телефоне (без ПК)."
                    : "Готово: работает автономно на телефоне без ПК (и подхватит ПК, если он открыт).";
        } else {
            mStatus = "Открой Spotify на ПК или другом устройстве.";
        }
        TextView mInfo = UiKit.tv(a,
                "Передаёт текущий трек в твой аккаунт Spotify для Discord, друзей и других устройств — работает автономно прямо на телефоне без ПК.\n" + mStatus,
                12.5f, UiKit.SUB, Fonts.uiRegular());
        mInfo.setPadding(0, a.dp(6), 0, a.dp(10));
        cMirror.addView(mInfo);
        FlowLayout rm = new FlowLayout(a, a.dp(8), a.dp(8));
        rm.addView(pillBtn(mOn ? "Синхронизация: Вкл" : "Синхронизация: Выкл",
                mOn ? UiKit.GREEN : UiKit.WHITE12, mOn ? UiKit.ACCENT_TEXT : UiKit.TEXT, () -> {
                    PcSync.setEnabled(a, !mOn);
                    if (mOn) PcSync.onStop(a);
                    refresh();
                }));
        rm.addView(pillBtn(mFocus ? "Не ставить паузу при Spotify" : "Пауза при другом плеере",
                mFocus ? UiKit.GREEN : UiKit.WHITE12, mFocus ? UiKit.ACCENT_TEXT : UiKit.TEXT, () -> {
                    PcSync.setIgnoreFocus(a, !mFocus);
                    a.toast(!mFocus ? "Музыка не встанет на паузу, когда играет Spotify" : "Обычная пауза при запуске другого плеера");
                    refresh();
                }));
        rm.addView(pillBtn("Режим / устройство", UiKit.WHITE12, UiKit.TEXT, this::openSpotifyDevicesDialog));
        rm.addView(pillBtn("Отправить сейчас", UiKit.WHITE12, UiKit.TEXT, () -> {
            final Track cur = a.currentTrack();
            if (cur == null) { a.toast("Сейчас ничего не играет"); return; }
            PlayerService ps = PlayerService.instance;
            PcSync.sendNow(a, cur, ps != null ? ps.positionMs() : 0, (ok, res) -> {
                a.toast(ok ? "В Spotify (" + res + "): " + cur.title : "Не удалось: " + res);
                refresh();
            });
        }));
        cMirror.addView(rm, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(cMirror, cardLp());

        // Аккаунт Spotify
        LinearLayout c3 = card();
        c3.addView(sectionTitle("АККАУНТ SPOTIFY"));
        boolean connected = a.authToken != null && !a.authToken.isEmpty();
        TextView sInfo = UiKit.tv(a, connected
                ? "Spotify подключён — плейлисты, друзья и автономная синхронизация на телефоне работают."
                : "Войди, чтобы подтянуть свои плейлисты, не терять друзей при смене телефона и включить автономную синхронизацию со Spotify.", 12.5f, UiKit.SUB, Fonts.uiRegular());
        sInfo.setPadding(0, a.dp(6), 0, a.dp(10));
        c3.addView(sInfo);
        LinearLayout r3 = new LinearLayout(a);
        r3.setOrientation(LinearLayout.HORIZONTAL);
        r3.addView(pillBtn("Открыть Spotify-синк", UiKit.WHITE12, UiKit.TEXT, a::openSpotifySyncOverlay));
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp3.setMargins(a.dp(8), 0, 0, 0);
        r3.addView(pillBtn(connected ? "Обновить вход" : "Войти", UiKit.WHITE12, UiKit.TEXT, a::showLogin), lp3);
        c3.addView(r3);
        body.addView(c3, cardLp());
    }

    // ------------------------------------------------------------ диалоги редакторов

    private void openSpotifyDevicesDialog() {
        SpicyConnect sc = SpicyConnect.get(a);
        sc.refreshCluster();
        List<SpicyConnect.Device> devs = sc.devices();
        final List<String> ids = new java.util.ArrayList<>();
        final List<String> labels = new java.util.ArrayList<>();
        ids.add(SpicyConnect.TARGET_AUTO);
        labels.add("Авто (ПК если открыт, иначе этот телефон)");
        ids.add(SpicyConnect.TARGET_SELF);
        labels.add("Только этот телефон (автономно без ПК)");
        for (SpicyConnect.Device d : devs) {
            ids.add(d.id);
            String type = d.type.isEmpty() ? "" : " · " + d.type;
            labels.add(d.title() + type + (d.active ? " · играет" : "") + (d.controllable ? "" : " · только чтение"));
        }
        int checked = Math.max(0, ids.indexOf(sc.target()));
        new AlertDialog.Builder(a)
                .setTitle("Синхронизация со Spotify")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (dlg, which) -> {
                    sc.setTarget(ids.get(which));
                    // Если прямо сейчас играет трек и включена синхронизация — сразу применяем выбранный режим
                    PlayerService ps = PlayerService.instance;
                    if (PcSync.enabled(a) && ps != null && ps.track != null && ps.playing) {
                        PcSync.onTrackStart(a, ps.track, ps.positionMs());
                    }
                    refresh();
                    dlg.dismiss();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void openThemeEditor() {
        final EditText et = new EditText(a);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(12f);
        et.setMinLines(9);
        et.setMaxLines(14);
        ThemeEngine.Theme sample = ThemeEngine.Theme.fromJson(ThemeEngine.current().toJson(), true);
        sample.id = "my_theme";
        sample.name = "Моя тема";
        try {
            et.setText(sample.toJson().toString(2));
        } catch (Throwable ignored) {
            et.setText(sample.toJson().toString());
        }
        FrameLayout box = new FrameLayout(a);
        box.setPadding(a.dp(18), a.dp(8), a.dp(18), 0);
        box.addView(et);
        new AlertDialog.Builder(a)
                .setTitle("Своя тема (JSON)")
                .setMessage("Редактируй цвета, радиусы, playerStyle (classic/fullbleed/vinyl/minimal), navStyle (bottom/pill/icons_only), miniPlayerStyle (floating/docked/compact) и homeModules.")
                .setView(box)
                .setPositiveButton("Сохранить и применить", (d, w) -> {
                    try {
                        ThemeEngine.Theme saved = ThemeEngine.saveCustomJson(a, et.getText().toString());
                        a.toast("Тема «" + saved.name + "» применена");
                        a.recreate();
                    } catch (Throwable e) {
                        a.toast("Ошибка JSON: " + e.getMessage());
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void showPluginCodeDialog(final PluginManager.PluginInfo p) {
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle(p.name)
                .setMessage(p.code)
                .setNegativeButton("Закрыть", null);
        if (!p.builtin) {
            b.setPositiveButton("Редактировать", (d, w) -> openPluginEditor(p.id.replace("user_", ""), p.code));
            b.setNeutralButton("Удалить", (d, w) -> {
                PluginManager.get(a).deleteUserPlugin(p.id);
                a.toast("Плагин удалён");
                refresh();
            });
        } else {
            b.setPositiveButton("Копировать в свой", (d, w) -> openPluginEditor(p.id.replace("builtin_", "") + "_custom", p.code));
        }
        b.show();
    }

    private void openPluginEditor(String initName, String initCode) {
        final EditText nameEt = new EditText(a);
        nameEt.setSingleLine(true);
        nameEt.setHint("Имя файла (латиница, напр. my_plugin)");
        nameEt.setText(initName);
        final EditText codeEt = new EditText(a);
        codeEt.setTypeface(Typeface.MONOSPACE);
        codeEt.setTextSize(12f);
        codeEt.setMinLines(8);
        codeEt.setMaxLines(14);
        codeEt.setText(initCode);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(a.dp(18), a.dp(8), a.dp(18), 0);
        box.addView(nameEt);
        box.addView(codeEt);
        new AlertDialog.Builder(a)
                .setTitle("JS-плагин")
                .setView(box)
                .setPositiveButton("Сохранить и запустить", (d, w) -> {
                    try {
                        PluginManager.get(a).saveUserPlugin(nameEt.getText().toString(), codeEt.getText().toString());
                        a.toast("Плагин сохранён и запущен");
                        refresh();
                    } catch (Throwable e) {
                        a.toast("Ошибка: " + e.getMessage());
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void exportAllToMusic() {
        final List<Track> loc = a.localTracks();
        if (loc.isEmpty()) { a.toast("Нет скачанных треков"); return; }
        new Thread(() -> {
            int ok = 0;
            for (Track t : loc) if (LocalLibrary.exportToPublicMusic(a, t)) ok++;
            final int n = ok;
            a.runOnUiThread(() -> a.toast("Готово: " + n + " " + UiKit.tracksWord(n) + " в Music/SpicyPlayer (видно в AIMP)"));
        }, "sp-export-all").start();
    }

    // ------------------------------------------------------------ helpers

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(UiKit.gd(a, UiKit.CARD, ThemeEngine.current().cardRadiusDp));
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

    private TextView pillBtn(String label, int bg, int fg, Runnable click) {
        TextView t = UiKit.tv(a, label, 12.5f, fg, Fonts.uiBold());
        t.setBackground(UiKit.gd(a, bg, ThemeEngine.current().chipRadiusDp));
        t.setPadding(a.dp(13), a.dp(8), a.dp(13), a.dp(8));
        t.setSingleLine(true);
        t.setClickable(true);
        t.setOnClickListener(v -> click.run());
        return t;
    }

    private static String playerStyleRu(String s) {
        if ("fullbleed".equals(s)) return "Full-Bleed";
        if ("vinyl".equals(s)) return "Винил";
        if ("minimal".equals(s)) return "Минимализм";
        return "Классика";
    }

    private static String navStyleRu(String s) {
        if ("pill".equals(s)) return "Капсула";
        if ("icons_only".equals(s)) return "Только иконки";
        return "Нижний бар";
    }

    private static String miniStyleRu(String s) {
        if ("docked".equals(s)) return "Во всю ширину";
        if ("compact".equals(s)) return "Компактный";
        return "Плавающий";
    }

    private static long dirSizeMb(File dir) {
        long bytes = 0;
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.getName().endsWith(LocalLibrary.EXT) && f.length() > 8192) bytes += f.length();
            }
        }
        return bytes / (1024L * 1024L);
    }
}
