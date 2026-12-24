package dev.mrpauk.spicyplayer;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Состояние автозагрузки полных треков на телефоне. Пишет сама программа (DeviceSync) в
 * files/sync_state.json: { updated, src:"device", pass, current:{id,title,artists,stage,progress,index,total},
 * queue:[ids], failed:{id:msg}, used_mb, max_mb, cached }.
 * Приложение читает файл в UI-тике и показывает «загружается / в очереди / готово» вместо немого превью.
 */
public final class SyncStatus {

    /** Файл считается «свежим» (DeviceSync жив и пишет heartbeat), если он моложе этого времени. */
    public static final long FRESH_MS = 30000;

    public static final class State {
        public long updatedMs = 0;
        public boolean fresh = false;
        public boolean pass = false;
        public String currentId = "";
        public String currentTitle = "";
        public String currentArtists = "";
        public String stage = "";
        public int progress = 0;
        public int index = 0;
        public int total = 0;
        /** Занято кэшем полных треков на телефоне, МБ. */
        public double usedMb = 0;
        /** Лимит кэша на телефоне, МБ (0 = без лимита). */
        public int maxMb = 0;
        /** Сколько полных треков сейчас лежит на устройстве. */
        public int cached = 0;
        /** id -> позиция в очереди (с 1). */
        public final Map<String, Integer> queuePos = new HashMap<>();
        /** id -> текст ошибки загрузки. */
        public final Map<String, String> failed = new HashMap<>();

        public boolean hasCurrent() {
            return currentId != null && !currentId.isEmpty();
        }

        public String stageRu() {
            if ("search".equals(stage)) return "поиск трека";
            if ("download".equals(stage)) return "скачивание";
            if ("convert".equals(stage)) return "конвертация";
            if ("push".equals(stage)) return "передача на телефон";
            return "подготовка";
        }
    }

    /** Статусы полного трека для UI/уведомления. */
    public static final int ST_LOCAL = 0, ST_DOWNLOADING = 1, ST_QUEUED = 2, ST_FAILED = 3, ST_WAITING = 4, ST_PREVIEW = 5;

    private static State last = null;

    private SyncStatus() {}

    /** Статус конкретного трека с учётом наличия полного файла и состояния автозагрузки на телефоне. */
    public static int codeFor(Context c, Track t, State st) {
        if (t == null) return ST_PREVIEW;
        if (LocalLibrary.has(c, t.id)) return ST_LOCAL;
        if (st == null || !st.fresh) return ST_PREVIEW;
        if (t.id != null && t.id.equals(st.currentId)) return ST_DOWNLOADING;
        if (t.id != null && st.queuePos.containsKey(t.id)) return ST_QUEUED;
        if (t.id != null && st.failed.containsKey(t.id)) return ST_FAILED;
        return ST_WAITING;
    }

    /** Прогресс загрузки полной версии для пробного (превью) трека, 0–100. */
    public static int trialProgress(Context c, Track t, State st) {
        if (t == null || LocalLibrary.has(c, t.id)) return 0;
        if (st == null || !st.fresh) return 0;
        if (codeFor(c, t, st) != ST_DOWNLOADING) return 0;
        return Math.max(0, Math.min(100, st.progress));
    }

    /** Подпись загрузки для трека, который качается сейчас. */
    public static String trialText(Context c, Track t, State st) {
        int code = codeFor(c, t, st);
        if (code == ST_DOWNLOADING) {
            return "Скачивается: " + trialProgress(c, t, st) + "%";
        }
        return "";
    }

    /** Короткая строка статуса для строк треков (только для трека, который качается сейчас). */
    public static String text(Context c, Track t, State st, boolean detailed) {
        if (t == null || LocalLibrary.has(c, t.id)) return "";
        if (codeFor(c, t, st) == ST_LOCAL) return "";
        return trialText(c, t, st);
    }

    /** Статус для уведомления плеера: исполнитель, либо прогресс если трек прямо сейчас качается. */
    public static String notificationText(Context c, Track t, boolean local, State st) {
        if (t == null) return "";
        String art = t.artists == null ? "" : t.artists;
        if (local || LocalLibrary.has(c, t.id)) return art;
        if (codeFor(c, t, st) == ST_DOWNLOADING) {
            return "Скачивается: " + trialProgress(c, t, st) + "%";
        }
        return art;
    }

    public static File file(Context c) {
        return new File(LocalLibrary.baseDir(c), "sync_state.json");
    }

    /** Прочитать состояние синхронизации; никогда не возвращает null и не бросает исключений. */
    public static State read(Context c) {
        State s = new State();
        try {
            File f = file(c);
            if (f.exists() && f.length() > 0 && f.length() < 256 * 1024) {
                byte[] buf = new byte[(int) f.length()];
                try (FileInputStream in = new FileInputStream(f)) {
                    int off = 0;
                    while (off < buf.length) {
                        int n = in.read(buf, off, buf.length - off);
                        if (n < 0) break;
                        off += n;
                    }
                }
                JSONObject o = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                s.updatedMs = o.optLong("updated", 0);
                s.pass = o.optBoolean("pass", false);
                s.usedMb = o.optDouble("used_mb", 0);
                s.maxMb = o.optInt("max_mb", 0);
                s.cached = o.optInt("cached", 0);
                JSONObject cur = o.optJSONObject("current");
                if (cur != null) {
                    s.currentId = cur.optString("id", "");
                    s.currentTitle = cur.optString("title", "");
                    s.currentArtists = cur.optString("artists", "");
                    s.stage = cur.optString("stage", "");
                    s.progress = Math.max(0, Math.min(100, cur.optInt("progress", 0)));
                    s.index = cur.optInt("index", 0);
                    s.total = cur.optInt("total", 0);
                }
                JSONArray q = o.optJSONArray("queue");
                if (q != null) {
                    for (int i = 0; i < q.length(); i++) {
                        String id = q.optString(i, "");
                        if (!id.isEmpty()) s.queuePos.put(id, i + 1);
                    }
                }
                JSONObject fl = o.optJSONObject("failed");
                if (fl != null) {
                    java.util.Iterator<String> it = fl.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        s.failed.put(k, fl.optString(k, "ошибка"));
                    }
                }
                long now = System.currentTimeMillis();
                s.fresh = s.updatedMs > 0 && now >= s.updatedMs - 5000 && (now - s.updatedMs) < FRESH_MS;
                if (s.total <= 0) s.total = s.queuePos.size() + (s.hasCurrent() ? 1 : 0);
                last = s;
                return s;
            }
        } catch (Throwable ignored) {
            // файл мог читаться в момент записи — отдаём прошлый снимок, если он свежий
        }
        if (last != null && System.currentTimeMillis() - last.updatedMs < 60000) return last;
        return s;
    }
}
