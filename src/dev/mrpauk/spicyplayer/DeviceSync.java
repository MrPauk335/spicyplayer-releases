package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaMetadataRetriever;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Автозагрузка полных треков прямо на телефоне — без ПК, adb, yt-dlp и ffmpeg.
 *
 *  - берёт библиотеку из самого приложения: «Недавние» (первыми), «Мне нравится» и треки из
 *    синхронизации Spotify (плейлисты/рекомендации/лайки);
 *  - чего нет в files/music/&lt;id&gt;.m4a — ищет на YouTube (YouTubeAudio), качает audio/mp4 (AAC) и
 *    кладёт в music/&lt;id&gt;.m4a (сначала .part, потом переименование — недокачанный файл не подхватится);
 *  - пишет files/sync_state.json ("src":"device") с heartbeat каждую секунду — UI (баннер, статусы строк,
 *    уведомление) показывает прогресс загрузки;
 *  - держит лимит кэша (по умолчанию 2 ГБ): вытесняет самые старые файлы LRU, не трогая лайкнутые,
 *    топ-20 недавних и те, что качаются прямо сейчас; вытесненные неделю не перекачиваются, пока трек
 *    снова не включат.
 *
 * Поток-планировщик живёт в процессе приложения (запускается из MainActivity и PlayerService), так что
 * загрузка идёт и в фоне, пока играет музыка. Когда полный файл появляется, PlayerService сам
 * переключает играющее превью на полный трек (upgradeCheck).
 */
public final class DeviceSync {

    private static final String TAG = "SpicyPlayer";
    public static final int DEFAULT_MAX_MB = 512;
    public static final int SCOPE_RECS_PLAYLISTS = 0;
    public static final int SCOPE_PLAYLISTS_ONLY = 1;
    private static final int KEEP_RECENT = 15;
    private static final int MAX_WORKERS = 1;
    private static final long FAIL_TTL_MS = 30 * 60 * 1000L;
    private static final long RETRY_TTL_MS = 5 * 60 * 1000L;
    private static final long EVICT_TTL_MS = 7L * 24 * 3600 * 1000L;
    private static final String PREFS = "sp_device_sync";
    /** Версия подбора аудио: 3 — транслитерация кириллица↔латиница + строгий фильтр исполнителя (см. YouTubeAudio). */
    private static final int PICKER_VER = 3;
    /** Файлы с другой длительностью (не студийная версия) перекачиваем: текст синхронизирован под версию Spotify. */
    private static final double DUR_TOL_SEC = 2.5;

    private static DeviceSync inst;

    public static synchronized DeviceSync get(Context c) {
        if (inst == null) inst = new DeviceSync(c.getApplicationContext());
        return inst;
    }

    private static final class Job {
        String id, title, artists;
        String stage = "search";
        int progress = 0, index = 0, total = 0;
    }

    private static final class FailInfo {
        long at;
        String msg;
        /** Сколько не повторять попытку: «не нашёл аудио» — долго, сетевые/403 — несколько минут. */
        long ttlMs = FAIL_TTL_MS;
    }

    private final Context app;
    private final SharedPreferences sp;
    private final Object lock = new Object();
    private final Map<String, Job> active = new LinkedHashMap<>();
    private final List<String> queue = new ArrayList<>();
    private final Map<String, Track> manualQueue = new LinkedHashMap<>();
    private final Map<String, FailInfo> failed = new HashMap<>();
    private final Map<String, Long> evicted = new HashMap<>();
    private final ExecutorService pool;
    private volatile boolean started = false;
    private volatile boolean wake = false;

    private DeviceSync(Context app) {
        this.app = app;
        this.sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        // Одноразовый сброс старой слепой автоскачки: теперь качаем только после согласия пользователя
        if (sp.getInt("dl_policy_ver", 1) < 2) {
            sp.edit()
                    .putInt("dl_policy_ver", 2)
                    .putBoolean("auto_download", false)
                    .putBoolean("ask_before_dl", true)
                    .putString("last_asked_sig", "")
                    .apply();
        }
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(MAX_WORKERS, r -> {
            Thread t = new Thread(r, "SpicyDeviceSync-w" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        loadState();
    }

    // ------------------------------------------------------------------ persistence

    private void loadState() {
        synchronized (lock) {
            try {
                String f = sp.getString("failed", "");
                if (!f.isEmpty()) {
                    JSONObject o = new JSONObject(f);
                    Iterator<String> it = o.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        JSONObject v = o.optJSONObject(k);
                        if (v == null) continue;
                        FailInfo fi = new FailInfo();
                        fi.at = v.optLong("at", 0);
                        fi.msg = v.optString("msg", "ошибка");
                        fi.ttlMs = v.optLong("ttl", v.has("ttl") ? FAIL_TTL_MS
                                : (fi.msg.contains("403") || fi.msg.startsWith("скачивание не удалось") ? RETRY_TTL_MS : FAIL_TTL_MS));
                        if (System.currentTimeMillis() - fi.at < EVICT_TTL_MS) failed.put(k, fi);
                    }
                }
                String e = sp.getString("evicted", "");
                if (!e.isEmpty()) {
                    JSONObject o = new JSONObject(e);
                    Iterator<String> it = o.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        long at = o.optLong(k, 0);
                        if (System.currentTimeMillis() - at < EVICT_TTL_MS) evicted.put(k, at);
                    }
                }
                String mq = sp.getString("manual_queue", "");
                if (!mq.isEmpty()) {
                    for (Track t : Track.listFromJson(new JSONArray(mq))) {
                        if (t != null && t.id != null && !t.id.isEmpty() && !LocalLibrary.has(app, t.id)) {
                            manualQueue.put(t.id, t);
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "device sync load: " + t);
            }
        }
    }

    private void saveManualQueue() {
        try {
            List<Track> list;
            synchronized (lock) { list = new ArrayList<>(manualQueue.values()); }
            sp.edit().putString("manual_queue", Track.listToJson(list).toString()).apply();
        } catch (Throwable ignored) {}
    }

    private void saveFailed() {
        try {
            JSONObject o = new JSONObject();
            long now = System.currentTimeMillis();
            for (Map.Entry<String, FailInfo> e : failed.entrySet()) {
                if (now - e.getValue().at > EVICT_TTL_MS) continue;
                o.put(e.getKey(), new JSONObject().put("at", e.getValue().at).put("msg", e.getValue().msg)
                        .put("ttl", e.getValue().ttlMs));
            }
            sp.edit().putString("failed", o.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private void saveEvicted() {
        try {
            JSONObject o = new JSONObject();
            long now = System.currentTimeMillis();
            for (Map.Entry<String, Long> e : evicted.entrySet()) {
                if (now - e.getValue() > EVICT_TTL_MS) continue;
                o.put(e.getKey(), e.getValue());
            }
            sp.edit().putString("evicted", o.toString()).apply();
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ public API

    /** Запустить планировщик (идемпотентно). */
    public void start() {
        synchronized (lock) {
            if (started) return;
            started = true;
        }
        Thread t = new Thread(this::loop, "SpicyDeviceSync-sched");
        t.setDaemon(true);
        t.start();
    }

    /** Автозагрузка в фоне: по умолчанию выключена, пока пользователь явно не разрешит. */
    public boolean isAutoDownloadEnabled() {
        return sp.getBoolean("auto_download", false);
    }

    public void setAutoDownloadEnabled(boolean on) {
        sp.edit().putBoolean("auto_download", on).apply();
        kick();
    }

    /** Спрашивать ли пользователя перед скачиванием новых треков из плейлистов/рекомендаций. */
    public boolean isAskBeforeDownload() {
        return sp.getBoolean("ask_before_dl", true);
    }

    public void setAskBeforeDownload(boolean on) {
        sp.edit().putBoolean("ask_before_dl", on).apply();
    }

    /** Что качать в оффлайн: 0 — рекомендации + плейлисты + их артисты; 1 — только плейлисты и лайки + их артисты. */
    public int getDownloadScope() {
        return sp.getInt("dl_scope", SCOPE_RECS_PLAYLISTS);
    }

    public void setDownloadScope(int scope) {
        sp.edit().putInt("dl_scope", scope == SCOPE_PLAYLISTS_ONLY ? SCOPE_PLAYLISTS_ONLY : SCOPE_RECS_PLAYLISTS).apply();
        kick();
    }

    public String scopeLabel() {
        return getDownloadScope() == SCOPE_PLAYLISTS_ONLY
                ? "Плейлисты + лайки (и их артисты)"
                : "Рекомендации + плейлисты (и их артисты)";
    }

    public boolean shouldPromptSig(String sig) {
        if (!isAskBeforeDownload() || sig == null || sig.isEmpty()) return false;
        return !sig.equals(sp.getString("last_asked_sig", ""));
    }

    public void markPromptedSig(String sig) {
        sp.edit().putString("last_asked_sig", sig == null ? "" : sig).apply();
    }

    private static String normArtist(String name) {
        return name == null ? "" : name.trim().toLowerCase();
    }

    /**
     * Белый список автозагрузки: только треки из рекомендаций, плейлистов, лайков
     * и треки артистов, которые встречаются в этих плейлистах/рекомендациях.
     * Случайные «проходящие» артисты из spotify_tracks.json и старого recent не скачиваются.
     */
    public List<Track> buildAllowedTracks() {
        int scope = getDownloadScope();
        LinkedHashMap<String, Track> out = new LinkedHashMap<>();
        Set<String> allowedArtists = new HashSet<>();

        List<Track> liked = Store.getLiked(app);
        for (Track t : liked) {
            addWanted(out, t);
            String na = t == null ? "" : normArtist(t.artistMain());
            if (!na.isEmpty()) allowedArtists.add(na);
        }

        for (UserPlaylists.Playlist p : UserPlaylists.getAll(app)) {
            if (p == null || p.tracks == null) continue;
            for (Track t : p.tracks) {
                addWanted(out, t);
                String na = t == null ? "" : normArtist(t.artistMain());
                if (!na.isEmpty()) allowedArtists.add(na);
            }
        }

        if (scope == SCOPE_RECS_PLAYLISTS) {
            for (Recs.Shelf sh : RecsStore.load(app)) {
                if (sh == null || sh.tracks == null) continue;
                for (Track t : sh.tracks) {
                    addWanted(out, t);
                    String na = t == null ? "" : normArtist(t.artistMain());
                    if (!na.isEmpty()) allowedArtists.add(na);
                }
            }
        }

        if (!allowedArtists.isEmpty()) {
            for (Track t : Store.getRecent(app)) {
                if (t != null && allowedArtists.contains(normArtist(t.artistMain()))) addWanted(out, t);
            }
            for (Track t : SpotifySync.savedTracks(app)) {
                if (t != null && allowedArtists.contains(normArtist(t.artistMain()))) addWanted(out, t);
            }
            for (Track t : Store.getShared(app)) {
                if (t != null && allowedArtists.contains(normArtist(t.artistMain()))) addWanted(out, t);
            }
        }
        return new ArrayList<>(out.values());
    }

    /** Треки из белого списка (рекомендации/плейлисты/их артисты), которых ещё нет на устройстве. */
    public List<Track> pendingPreferredTracks() {
        Set<String> have = haveIds(LocalLibrary.dir(app));
        List<Track> out = new ArrayList<>();
        for (Track t : buildAllowedTracks()) {
            if (t != null && t.id != null && !t.id.isEmpty() && !have.contains(t.id)) {
                out.add(t);
            }
        }
        return out;
    }

    /** Удалить файлы, которых нет в плейлистах/рекомендациях/лайках и нет у их артистов (в т.ч. старые сироты). */
    public int[] cleanupNonPreferred() {
        Set<String> keep = new HashSet<>();
        for (Track t : buildAllowedTracks()) {
            if (t != null && t.id != null) keep.add(t.id);
        }
        synchronized (lock) {
            keep.addAll(active.keySet());
            keep.addAll(manualQueue.keySet());
        }
        int removed = 0;
        long freed = 0;
        File[] fs = LocalLibrary.dir(app).listFiles();
        if (fs != null) {
            for (File f : fs) {
                String nm = f.getName();
                if (!nm.endsWith(LocalLibrary.EXT)) continue;
                String id = nm.substring(0, nm.length() - LocalLibrary.EXT.length());
                if (keep.contains(id)) continue;
                long len = f.length();
                if (f.delete()) {
                    removed++;
                    freed += len;
                    evicted.remove(id);
                }
            }
        }
        saveEvicted();
        kick();
        return new int[]{removed, (int) (freed / (1024L * 1024L))};
    }

    /** Скачать конкретный трек вручную для оффлайна (даже если автозагрузка выключена). */
    public void downloadTrack(Track t) {
        if (t == null || t.id == null || t.id.isEmpty()) return;
        if (LocalLibrary.has(app, t.id)) return;
        start();
        synchronized (lock) {
            failed.remove(t.id);
            evicted.remove(t.id);
            manualQueue.put(t.id, t);
        }
        saveManualQueue();
        kick();
    }

    /** Скачать список треков (например, весь плейлист) для оффлайна. */
    public int downloadTracks(List<Track> list) {
        if (list == null || list.isEmpty()) return 0;
        start();
        int added = 0;
        synchronized (lock) {
            for (Track t : list) {
                if (t == null || t.id == null || t.id.isEmpty()) continue;
                if (LocalLibrary.has(app, t.id)) continue;
                failed.remove(t.id);
                evicted.remove(t.id);
                manualQueue.put(t.id, t);
                added++;
            }
        }
        if (added > 0) {
            saveManualQueue();
            writeState(System.currentTimeMillis(), getMaxMb());
            kick();
        }
        return added;
    }

    public int getMaxMb() {
        return sp.getInt("max_mb", DEFAULT_MAX_MB);
    }

    public void setMaxMb(int mb) {
        sp.edit().putInt("max_mb", mb).apply();
        kick();
    }

    /**
     * Умная очистка кэша: удаляет с диска редко слушаемые треки (все, кроме «Мне нравится» и топ-15 недавних).
     * Возвращает сколько мегабайт освобождено.
     */
    public long cleanupRarelyPlayed() {
        Set<String> keep = new HashSet<>();
        for (Track t : Store.getLiked(app)) if (t != null && t.id != null) keep.add(t.id);
        List<Track> rec = Store.getRecent(app);
        for (int i = 0; i < Math.min(KEEP_RECENT, rec.size()); i++) {
            Track t = rec.get(i);
            if (t != null && t.id != null) keep.add(t.id);
        }
        synchronized (lock) {
            keep.addAll(active.keySet());
            keep.addAll(manualQueue.keySet());
        }
        long freed = 0;
        long now = System.currentTimeMillis();
        File[] fs = LocalLibrary.dir(app).listFiles();
        if (fs != null) {
            for (File f : fs) {
                String nm = f.getName();
                if (nm.endsWith(".part") && now - f.lastModified() > 10 * 60_000L) {
                    long len = f.length();
                    if (f.delete()) freed += len;
                    continue;
                }
                if (!nm.endsWith(LocalLibrary.EXT)) continue;
                String id = nm.substring(0, nm.length() - LocalLibrary.EXT.length());
                if (keep.contains(id)) continue;
                long len = f.length();
                if (f.delete()) freed += len;
            }
        }
        kick();
        return freed / (1024L * 1024L);
    }

    /** Пометить трек удалённым пользователем, чтобы автоскачка не перекачала его обратно. */
    public void markDeleted(String id) {
        if (id == null || id.isEmpty()) return;
        synchronized (lock) {
            manualQueue.remove(id);
            evicted.put(id, System.currentTimeMillis());
        }
        saveManualQueue();
        saveEvicted();
        writeState(System.currentTimeMillis(), getMaxMb());
    }

    /** Разбудить планировщик (например, только что включили трек — он должен качаться первым). */
    public void kick() {
        wake = true;
    }

    // ------------------------------------------------------------------ scheduler

    private void loop() {
        while (true) {
            try {
                tick();
            } catch (Throwable e) {
                Log.w(TAG, "device sync tick: " + e);
            }
            long slept = 0;
            while (slept < 1000 && !wake) {
                try { Thread.sleep(100); } catch (InterruptedException e) { return; }
                slept += 100;
            }
            wake = false;
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();

        // 1) Что хотим иметь на устройстве: ручные загрузки (всегда) + автозагрузка библиотеки (только если включена).
        List<Track> recent = Store.getRecent(app);
        List<Track> liked = Store.getLiked(app);
        LinkedHashMap<String, Track> wantedMap = new LinkedHashMap<>();
        synchronized (lock) {
            for (Track t : manualQueue.values()) addWanted(wantedMap, t);
        }
        if (isAutoDownloadEnabled()) {
            for (Track t : buildAllowedTracks()) addWanted(wantedMap, t);
        }
        List<Track> wanted = new ArrayList<>(wantedMap.values());
        List<String> recentIds = ids(recent);
        Set<String> likedIds = new HashSet<>(ids(liked));

        // 2.5) Одноразово после обновления подбора: удалить файлы, скачанные в другой версии (клип/лайв/радио-
        //      версия с другой длительностью) — планировщик сразу перекачает точную студийную версию.
        migrateOldPicks(wanted);

        File dir = LocalLibrary.dir(app);
        Set<String> have = haveIds(dir);

        // 3) Лимит кэша (LRU).
        int maxMb = sp.getInt("max_mb", DEFAULT_MAX_MB);
        long maxBytes = maxMb > 0 ? maxMb * 1024L * 1024L : 0L;
        synchronized (lock) {
            Set<String> keep = new HashSet<>(active.keySet());
            keep.addAll(manualQueue.keySet());
            enforceBudget(dir, maxBytes, recentIds, likedIds, keep, now);
        }

        // 4) Очередь и запуск загрузок.
        synchronized (lock) {
            List<Track> todo = new ArrayList<>();
            for (Track t : wanted) {
                if (t.id == null || t.id.isEmpty()) continue;
                if (have.contains(t.id) || active.containsKey(t.id)) continue;
                FailInfo fi = failed.get(t.id);
                if (fi != null && now - fi.at < fi.ttlMs && !(now - fi.at > 60000 && inTopRecent(recentIds, t.id, 3))) continue;
                Long ev = evicted.get(t.id);
                if (ev != null && now - ev < EVICT_TTL_MS && !inTopRecent(recentIds, t.id)) continue;
                todo.add(t);
            }
            int totalNow = active.size() + todo.size();
            int slots = MAX_WORKERS - active.size();
            int idx = 0;
            for (Track t : todo) {
                if (slots <= 0) break;
                Job j = new Job();
                j.id = t.id;
                j.title = t.title == null ? "" : t.title;
                j.artists = t.artists == null ? "" : t.artists;
                j.stage = "search";
                j.progress = 0;
                j.index = ++idx;
                j.total = totalNow;
                active.put(t.id, j);
                slots--;
                final Track ft = t;
                pool.execute(() -> runJob(ft, j));
            }
            queue.clear();
            for (Track t : todo) {
                if (!active.containsKey(t.id)) queue.add(t.id);
            }
        }

        writeState(now, maxMb);
    }

    /**
     * Одноразовая миграция после обновления подбора аудио (PICKER_VER): если длительность файла на устройстве
     * не совпадает с длительностью трека Spotify больше чем на DUR_TOL_SEC — это другая версия (клип, лайв,
     * радио-редакция): под неё не подходит синхронизация текста. Удаляем — планировщик перекачает студийную.
     */
    private void migrateOldPicks(List<Track> wanted) {
        if (sp.getInt("picker_ver", 1) >= PICKER_VER) return;
        File dir = LocalLibrary.dir(app);
        int removed = 0;
        for (Track t : wanted) {
            if (t == null || t.id == null || t.id.isEmpty()) continue;
            double exp = t.durationMs / 1000.0;
            if (exp <= 25) continue;
            File f = new File(dir, t.id + LocalLibrary.EXT);
            if (!f.exists() || f.length() < 50000) continue;
            double real = probeDuration(f);
            if (real > 0 && Math.abs(real - exp) > DUR_TOL_SEC) {
                if (f.delete()) {
                    removed++;
                    Log.i(TAG, "device sync: old-version file removed: " + t.id + " (" + t.title + ") "
                            + Math.round(real) + "s vs " + Math.round(exp) + "s");
                }
            }
        }
        sp.edit().putInt("picker_ver", PICKER_VER).apply();
        if (removed > 0) Log.i(TAG, "device sync: removed " + removed + " old-version files, re-downloading");
    }

    private static void addWanted(Map<String, Track> map, Track t) {        if (t == null || t.id == null || t.id.isEmpty()) return;
        if (t.title == null || t.title.trim().isEmpty()) return;
        if (!map.containsKey(t.id)) map.put(t.id, t);
    }

    private static List<String> ids(List<Track> list) {
        List<String> out = new ArrayList<>();
        for (Track t : list) if (t != null && t.id != null && !t.id.isEmpty()) out.add(t.id);
        return out;
    }

    private static Set<String> haveIds(File dir) {
        Set<String> have = new HashSet<>();
        File[] fs = dir.listFiles();
        if (fs == null) return have;
        for (File f : fs) {
            String n = f.getName();
            if (n.endsWith(LocalLibrary.EXT) && f.length() > 8192) {
                have.add(n.substring(0, n.length() - LocalLibrary.EXT.length()));
            }
        }
        return have;
    }

    private static boolean inTopRecent(List<String> recentIds, String id) {
        return inTopRecent(recentIds, id, KEEP_RECENT);
    }

    private static boolean inTopRecent(List<String> recentIds, String id, int n) {
        int m = Math.min(n, recentIds.size());
        for (int i = 0; i < m; i++) if (recentIds.get(i).equals(id)) return true;
        return false;
    }

    // ------------------------------------------------------------------ LRU-лимит кэша

    private void enforceBudget(File dir, long maxBytes, List<String> recentIds, Set<String> likedIds,
                               Set<String> keepIds, long now) {
        File[] fs = dir.listFiles();
        if (fs == null || maxBytes <= 0) return;
        List<File> files = new ArrayList<>();
        long total = 0;
        for (File f : fs) {
            if (f.getName().endsWith(LocalLibrary.EXT) && f.length() > 8192) {
                files.add(f);
                total += f.length();
            }
        }
        if (total <= maxBytes) return;
        final Map<String, Integer> order = new HashMap<>();
        for (int i = 0; i < recentIds.size(); i++) order.put(recentIds.get(i), i);
        Set<String> protectedIds = new HashSet<>(keepIds);
        protectedIds.addAll(likedIds);
        for (int i = 0; i < Math.min(KEEP_RECENT, recentIds.size()); i++) protectedIds.add(recentIds.get(i));
        List<File> victims = new ArrayList<>();
        for (File f : files) {
            String id = f.getName().substring(0, f.getName().length() - LocalLibrary.EXT.length());
            if (!protectedIds.contains(id)) victims.add(f);
        }
        // сначала не слушавшиеся недавно (по возрасту файла), потом недавние с хвоста списка
        Collections.sort(victims, (a, b) -> {
            String ia = a.getName(), ib = b.getName();
            Integer oa = order.get(ia.substring(0, ia.length() - LocalLibrary.EXT.length()));
            Integer ob = order.get(ib.substring(0, ib.length() - LocalLibrary.EXT.length()));
            if (oa != null && ob == null) return 1;
            if (oa == null && ob != null) return -1;
            if (oa != null) return Integer.compare(ob, oa);
            return Long.compare(a.lastModified(), b.lastModified());
        });
        boolean changed = false;
        for (File f : victims) {
            if (total <= maxBytes) break;
            String id = f.getName().substring(0, f.getName().length() - LocalLibrary.EXT.length());
            long sz = f.length();
            if (f.delete()) {
                total -= sz;
                evicted.put(id, now);
                changed = true;
                Log.i(TAG, "device sync: вытеснен из кэша " + id + " (" + sz / 1024 + " КБ)");
            }
        }
        if (changed) saveEvicted();
    }

    // ------------------------------------------------------------------ загрузка одного трека

    private void runJob(Track t, Job j) {
        File dir = LocalLibrary.dir(app);
        File part = new File(dir, t.id + ".m4a.part");
        String err = "не удалось скачать";
        try {
            List<YouTubeAudio.Cand> cands = YouTubeAudio.findCandidates(t.title, t.artists, t.durationMs);
            if (cands.isEmpty()) {
                err = "не нашёл подходящего аудио на YouTube";
            } else {
                double exp = t.durationMs / 1000.0;
                for (YouTubeAudio.Cand c : cands) {
                    synchronized (lock) { j.stage = "download"; j.progress = 0; }
                    try {
                        YouTubeAudio.Stream s = YouTubeAudio.resolve(c.id);
                        if (s.durMs > 0 && exp > 60 && Math.abs(s.durMs / 1000.0 - exp) > Math.max(20.0, exp * 0.08)) {
                            err = "длительность не совпала";
                            continue;
                        }
                        if (part.exists()) part.delete();
                        try {
                            YouTubeAudio.download(s, part, pct -> { synchronized (lock) { j.progress = pct; } });
                        } catch (YouTubeAudio.UrlExpiredException ue) {
                            // ссылка протухла (или YouTube режет скачивание после 1 МБ для этого visitorData) —
                            // сбрасываем visitorData, получаем поток заново и качаем ещё раз
                            YouTubeAudio.refreshVisitor();
                            YouTubeAudio.Stream s2 = YouTubeAudio.resolve(c.id);
                            if (part.exists()) part.delete();
                            YouTubeAudio.download(s2, part, pct -> { synchronized (lock) { j.progress = pct; } });
                        }
                        long size = part.length();
                        if (size < 50000) {
                            err = "файл слишком маленький";
                            part.delete();
                            continue;
                        }
                        double real = probeDuration(part);
                        if (exp > 60 && real > 0 && Math.abs(real - exp) > Math.max(20.0, exp * 0.08)) {
                            err = "длительность не совпала (" + Math.round(real) + " c вместо " + Math.round(exp) + " c)";
                            part.delete();
                            continue;
                        }
                        File dst = new File(dir, t.id + LocalLibrary.EXT);
                        if (dst.exists()) dst.delete();
                        if (!part.renameTo(dst)) {
                            err = "не удалось сохранить файл";
                            part.delete();
                            continue;
                        }
                        err = null;
                        break;
                    } catch (YouTubeAudio.NoStreamException ne) {
                        err = "YouTube: " + ne.getMessage();
                    } catch (Throwable e) {
                        err = "скачивание не удалось: " + e.getMessage();
                    }
                }
            }
        } catch (Throwable e) {
            err = "ошибка: " + e;
        } finally {
            try {
                if (part.exists()) part.delete();
            } catch (Throwable ignored) {}
            boolean mqChanged = false;
            synchronized (lock) {
                active.remove(t.id);
                if (err == null) {
                    failed.remove(t.id);
                    evicted.remove(t.id);
                    mqChanged = (manualQueue.remove(t.id) != null);
                    saveFailed();
                    saveEvicted();
                    Log.i(TAG, "device sync OK: " + t.id + " (" + t.title + ")");
                } else {
                    FailInfo fi = new FailInfo();
                    fi.at = System.currentTimeMillis();
                    fi.msg = err;
                    // «не нашёл»/«YouTube: …» — повторять смысла нет долго; 403/сеть/файл — стоит попробовать через пару минут
                    fi.ttlMs = (err.startsWith("не нашёл") || err.startsWith("YouTube:")) ? FAIL_TTL_MS : RETRY_TTL_MS;
                    failed.put(t.id, fi);
                    saveFailed();
                    Log.w(TAG, "device sync FAIL: " + t.id + " (" + t.title + "): " + err);
                }
            }
            if (mqChanged) saveManualQueue();
            wake = true;
        }
    }

    private static double probeDuration(File f) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? 0 : Long.parseLong(d.trim()) / 1000.0;
        } catch (Throwable t) {
            return 0;
        } finally {
            try { r.release(); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------------ sync_state.json

    private void writeState(long now, int maxMb) {
        try {
            JSONObject o = new JSONObject();
            o.put("updated", now);
            o.put("src", "device");
            JSONObject cur = null;
            JSONArray q = new JSONArray();
            JSONObject fl = new JSONObject();
            int activeCount;
            synchronized (lock) {
                for (Job j : active.values()) {
                    JSONObject c = new JSONObject();
                    c.put("id", j.id);
                    c.put("title", j.title);
                    c.put("artists", j.artists);
                    c.put("stage", j.stage);
                    c.put("progress", j.progress);
                    c.put("index", j.index);
                    c.put("total", j.total);
                    cur = c;
                    break;
                }
                for (String id : queue) q.put(id);
                for (Map.Entry<String, FailInfo> e : failed.entrySet()) {
                    if (now - e.getValue().at < e.getValue().ttlMs) fl.put(e.getKey(), e.getValue().msg);
                }
                activeCount = active.size();
            }
            File dir = LocalLibrary.dir(app);
            long bytes = 0;
            int cnt = 0;
            File[] fs = dir.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (f.getName().endsWith(LocalLibrary.EXT) && f.length() > 8192) {
                        bytes += f.length();
                        cnt++;
                    }
                }
            }
            o.put("pass", true);
            o.put("current", cur == null ? JSONObject.NULL : cur);
            o.put("queue", q);
            o.put("failed", fl);
            o.put("total", cnt);
            o.put("active", activeCount);
            o.put("used_mb", Math.round(bytes / 1048576.0 * 10) / 10.0);
            o.put("max_mb", maxMb);
            o.put("cached", cnt);

            File base = LocalLibrary.baseDir(app);
            File tmp = new File(base, "sync_state.json.tmp");
            File dst = SyncStatus.file(app);
            byte[] data = o.toString().getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(data);
            }
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream fo = new FileOutputStream(dst)) {
                    fo.write(data);
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            Log.w(TAG, "device sync state: " + t);
        }
    }
}
