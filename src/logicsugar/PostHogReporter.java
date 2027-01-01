package logicsugar;

import arc.ApplicationListener;
import arc.Core;
import arc.Events;
import arc.func.Cons;
import arc.util.Log;
import arc.util.Strings;
import mindustry.Vars;
import mindustry.core.Version;
import mindustry.game.EventType;
import mindustry.mod.Mods;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Anonymous usage reporting and user feedback for LogicSugar.
 *
 * <p>Reporting is split into two independent streams:</p>
 * <ul>
 *   <li>{@code logicsugar_daily_active}: one presence event per player per local calendar day,
 *       recorded as soon as active play starts (never gated on session length) and retried until
 *       accepted. Its timestamp is the day's first active moment, even if an upload is retried
 *       later.</li>
 *   <li>{@code logicsugar_session_end}: wall-clock active-play minutes accumulated into one
 *       pending bucket per local day and uploaded as periodic usage checkpoint chunks (every
 *       {@link #uploadIntervalSeconds} of active play), when leaving gameplay, on app pause,
 *       dispose and shutdown. Despite the historical event name (kept for dashboard
 *       compatibility) it is <em>not</em> one event per game session: each upload is an
 *       incremental checkpoint chunk, stamped with the actual checkpoint/upload moment in UTC,
 *       while {@code properties.active_date} remains the local-day bucket key. Newly accumulated
 *       usage alone never triggers an upload; after a failed upload the pending state stays
 *       persisted per day and is retried after {@link #retryPendingMillis}.</li>
 * </ul>
 *
 * <p>Play time is measured with {@link System#nanoTime()} only while the game is actually
 * playing and not in the editor; pause menus, the map editor, frame-rate drops, MindustryX game
 * speed controls and focus loss no longer distort usage. Pending state is persisted with
 * {@link Core#settings} and uploaded by a single daemon worker; shutdown paths wait only for a
 * short bounded budget so the game can still exit promptly.</p>
 *
 * <p>Usage events never include {@code player_name}; only user-initiated feedback carries it.
 * Player UUIDs never leave the machine: {@link #hashId(String)} turns them into an unsalted
 * {@code sha256:<hex>} distinct id before any payload is built. Country is not sent by the mod:
 * PostHog derives {@code $geoip_country_name} from the request IP on ingestion. This class only
 * observes the client; it never touches saved processor programs or gameplay state.</p>
 *
 * <p>Telemetry can be opted out with {@link #keyTelemetryEnabled} ({@code false}); the setting is
 * checked dynamically before scheduling and before each request in a batch, so disabling it
 * mid-session stops further uploads promptly. When off at startup no listeners, shutdown hook or
 * uploads are installed at all; enabling it after such a startup therefore takes effect on the
 * next game launch. Explicit user feedback still works while telemetry is off. In the Neon
 * aggregate form ({@link LogicSugarMod#bekBundled}) LogicSugar's reporter is not installed at
 * all: the host's own reporter owns telemetry there.</p>
 */
public final class PostHogReporter{
    static final String eventSessionEnd = "logicsugar_session_end";
    static final String eventDailyActive = "logicsugar_daily_active";
    static final String eventFeedback = "logicsugar_feedback";
    /** Bumped whenever the meaning/unit of a property changes; PostHog queries key on this. */
    static final int telemetryVersion = 2;

    private static final String logTag = "[LogicSugar/PostHog]";
    private static final String apiKey = "phc_ry3vePCjmUFcy9oQ765tTDA2FagUXVrMcw3DWPsVCkn9";
    private static final String endpoint = "https://us.i.posthog.com/i/v0/e/";
    static final String keyTelemetryEnabled = "logicsugar-telemetry-enabled";
    static final String keyStablePlayerId = "logicsugar.posthog.playerId";
    static final String keyPendingActive = "logicsugar.posthog.pendingActive.v2";
    static final String keyPendingUsage = "logicsugar.posthog.pendingUsage.v2";
    static final String keyReportedDates = "logicsugar.posthog.reportedActiveDates.v2";
    /** Prefix marking a distinct id that is already a local SHA-256 digest. */
    static final String hashedIdPrefix = "sha256:";

    static final int checkpointSeconds = 30;
    static final int uploadIntervalSeconds = 15 * 60;
    static final int retryPendingMillis = 60 * 1000;
    static final long maxTickGapNanos = 5_000_000_000L;
    static final int maxReportedDates = 16;
    static final long maxPendingSeconds = 2L * 24L * 3600L;
    static final int uploadRequestTimeoutMs = 1200;
    static final int feedbackHttpTimeoutMs = 2500;
    static final long exitFlushBudgetMs = 1300L;
    static final long mobilePauseFlushBudgetMs = 1000L;

    private static final PostHogReporter instance = new PostHogReporter();

    private final Object stateLock = new Object();
    private boolean installed;
    private ExecutorService uploadExecutor;
    private volatile UploadTask lastTask;
    private volatile long lastUploadAttemptMillis;
    private volatile boolean lastUploadFailed;
    private volatile PlayerId cachedPlayerId;

    // Main-thread timing state, also guarded by stateLock when snapshots/persists are built.
    private long lastTickNanos;
    private long activeNanos;
    private long activeSinceUploadNanos;
    private String activeDate = "";
    private String activeTimestamp = "";
    private long lastDateCheckMillis;

    // Persistent state: pending retries plus presence de-duplication per local day.
    private final Map<String, String> pendingActive = new LinkedHashMap<>();
    private final Map<String, UsageEntry> pendingUsage = new LinkedHashMap<>();
    private final LinkedHashSet<String> reportedDates = new LinkedHashSet<>();
    private final LinkedHashSet<String> inFlightActive = new LinkedHashSet<>();

    private PostHogReporter(){}

    /**
     * Installs the usage reporter once per client process. Headless servers report nothing, and
     * bundled Neon builds skip installation because the host's reporter owns telemetry there.
     */
    public static void install(){
        instance.onClientLoad();
    }

    /** Dynamic opt-out check, mirroring Neon's {@code neon-telemetry-enabled} handling. */
    static boolean isTelemetryEnabled(){
        return Core.settings == null || Core.settings.getBool(keyTelemetryEnabled, true);
    }

    private void onClientLoad(){
        if(installed || Vars.headless || LogicSugarMod.bekBundled) return;
        installed = true;

        Core.settings.defaults(keyTelemetryEnabled, true);
        Core.settings.defaults(keyStablePlayerId, "");
        Core.settings.defaults(keyPendingActive, "");
        Core.settings.defaults(keyPendingUsage, "");
        Core.settings.defaults(keyReportedDates, "");
        if(!isTelemetryEnabled()){
            Log.info(logTag + " disabled by " + keyTelemetryEnabled + "=false; skipping telemetry install.");
            return;
        }
        synchronized(stateLock){
            loadStateLocked();
        }

        uploadExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "logicsugar-posthog-upload");
            thread.setDaemon(true);
            return thread;
        });
        Events.run(EventType.Trigger.update, this::onUpdate);
        Events.on(EventType.DisposeEvent.class, e -> flushSync("dispose-event", exitFlushBudgetMs));
        ApplicationListener lifecycle = new ApplicationListener(){
            // Android desugars ApplicationListener default methods to abstract; override them explicitly.
            @Override public void init(){}
            @Override public void resize(int width, int height){}
            @Override public void update(){}
            @Override public void dispose(){}
            @Override public void exit(){}
            @Override public void fileDropped(arc.files.Fi file){}

            @Override
            public void pause(){
                onAppPause();
            }

            @Override
            public void resume(){
                onAppResume();
            }
        };
        try{
            Core.app.addListener(lifecycle);
        }catch(Throwable t){
            Log.warn(logTag + " failed to install lifecycle listener", t);
        }
        installShutdownHook();

        cachedPlayerId = resolvePlayerId();
        boolean hasPending;
        int activeCount;
        int usageCount;
        synchronized(stateLock){
            hasPending = hasUploadablePendingLocked();
            activeCount = pendingActive.size();
            usageCount = pendingUsage.size();
        }
        Log.info(logTag + " initialized. pendingActiveDays=" + activeCount + ", pendingUsageDays=" + usageCount
            + ", player_id_source=" + cachedPlayerId.source);
        if(hasPending) scheduleAsyncUpload();
    }

    private static boolean isActivePlay(){
        return Vars.state != null && Vars.state.isPlaying() && !Vars.state.isEditor();
    }

    private void onUpdate(){
        if(!installed || !isTelemetryEnabled()) return;
        long nano = System.nanoTime();
        long millis = System.currentTimeMillis();
        boolean active = isActivePlay();
        boolean schedule = false;
        boolean persist = false;

        synchronized(stateLock){
            if(active){
                if(lastTickNanos == 0L){
                    lastTickNanos = nano;
                }else{
                    long delta = nano - lastTickNanos;
                    lastTickNanos = nano;
                    long counted = countableDeltaNanos(delta, maxTickGapNanos);
                    if(counted > 0L){
                        activeNanos += counted;
                        activeSinceUploadNanos += counted;
                    }
                }

                if(activeDate.isEmpty() || millis - lastDateCheckMillis >= 1000L){
                    lastDateCheckMillis = millis;
                    String today = localDate(millis, TimeZone.getDefault());
                    if(!today.equals(activeDate)){
                        rollActiveLocked();
                        activeDate = today;
                        activeTimestamp = utcTimestamp(millis);
                        if(recordPresenceLocked(today, activeTimestamp)){
                            persist = true;
                            schedule = true;
                        }
                    }
                }

                if(activeNanos >= checkpointSeconds * 1_000_000_000L){
                    rollActiveLocked();
                    persist = true;
                }
                if(activeSinceUploadNanos >= uploadIntervalSeconds * 1_000_000_000L){
                    rollActiveLocked();
                    activeSinceUploadNanos = 0L;
                    persist = true;
                    schedule = true;
                }
                if(!schedule && shouldRetryFailedUploadLocked(lastUploadFailed,
                    hasUploadablePendingLocked(), millis)){
                    schedule = true;
                }
            }else if(shouldEnterInactiveTransition(lastTickNanos, activeNanos)){
                lastTickNanos = 0L;
                rollActiveForExitLocked();
                activeSinceUploadNanos = 0L;
                persist = true;
                if(hasUploadablePendingLocked()) schedule = true;
            }

            if(persist) persistStateLocked();
        }

        if(schedule) scheduleAsyncUpload();
    }

    /** Whether active timing state still needs the one-shot leave-play roll/persist pass. */
    static boolean shouldEnterInactiveTransition(long lastTickNanos, long activeNanos){
        return lastTickNanos != 0L || activeNanos > 0L;
    }

    /** Caller must hold {@link #stateLock}. */
    private void rollActiveLocked(){
        if(activeNanos <= 0L || activeDate.isEmpty()) return;
        long seconds = activeNanos / 1_000_000_000L;
        if(seconds <= 0L) return;
        activeNanos -= seconds * 1_000_000_000L;
        UsageEntry entry = pendingUsage.get(activeDate);
        if(entry == null){
            entry = new UsageEntry(activeTimestamp, 0L);
            pendingUsage.put(activeDate, entry);
        }
        entry.seconds = Math.min(maxPendingSeconds, saturatedAdd(entry.seconds, seconds));
    }

    /**
     * Caller must hold {@link #stateLock}. Rolls whole seconds and discards the sub-second
     * remainder: keeping it would leave {@code activeNanos > 0} while inactive and re-enter the
     * leave-play branch every frame (persisting and scheduling uploads on every tick).
     */
    private void rollActiveForExitLocked(){
        rollActiveLocked();
        activeNanos = 0L;
    }

    /** Caller must hold {@link #stateLock}. Returns true when a new day was recorded. */
    private boolean recordPresenceLocked(String date, String timestamp){
        if(!validDate(date) || reportedDates.contains(date)) return false;
        reportedDates.add(date);
        while(reportedDates.size() > maxReportedDates){
            String oldest = reportedDates.iterator().next();
            reportedDates.remove(oldest);
        }
        pendingActive.put(date, timestamp);
        return true;
    }

    /**
     * Whether a previously failed upload is due for another attempt. Newly accumulated usage
     * alone must never trigger an upload while play continues; only failures schedule retries.
     */
    static boolean shouldRetryFailedUpload(boolean lastUploadFailed, boolean hasUploadablePending,
                                           long nowMillis, long lastUploadAttemptMillis){
        return lastUploadFailed && hasUploadablePending
            && nowMillis - lastUploadAttemptMillis >= retryPendingMillis;
    }

    /** Caller must hold {@link #stateLock}. */
    private boolean shouldRetryFailedUploadLocked(boolean lastUploadFailed, boolean hasUploadablePending,
                                                  long nowMillis){
        return shouldRetryFailedUpload(lastUploadFailed, hasUploadablePending, nowMillis,
            lastUploadAttemptMillis);
    }

    /** Caller must hold {@link #stateLock}. */
    private boolean hasUploadablePendingLocked(){
        for(String date : pendingActive.keySet()){
            if(!inFlightActive.contains(date)) return true;
        }
        for(UsageEntry entry : pendingUsage.values()){
            if(entry.seconds - entry.inFlightSeconds >= 60L) return true;
        }
        return false;
    }

    /** Caller must hold {@link #stateLock}. */
    private void loadStateLocked(){
        pendingActive.clear();
        pendingActive.putAll(decodePendingActive(Core.settings.getString(keyPendingActive, "")));
        pendingUsage.clear();
        pendingUsage.putAll(decodePendingUsage(Core.settings.getString(keyPendingUsage, "")));
        reportedDates.clear();
        reportedDates.addAll(decodeReportedDates(Core.settings.getString(keyReportedDates, "")));
        while(reportedDates.size() > maxReportedDates){
            String oldest = reportedDates.iterator().next();
            reportedDates.remove(oldest);
        }
    }

    /** Caller must hold {@link #stateLock}. */
    private void persistStateLocked(){
        if(Core.settings == null) return;
        Core.settings.put(keyPendingActive, encodePendingActive(pendingActive));
        Core.settings.put(keyPendingUsage, encodePendingUsage(pendingUsage));
        Core.settings.put(keyReportedDates, encodeReportedDates(reportedDates));
        try{
            Core.settings.forceSave();
        }catch(Throwable t){
            Log.warn(logTag + " forceSave failed", t);
        }
    }

    private void onAppPause(){
        if(!installed || !isTelemetryEnabled()) return;
        try{
            if(Vars.mobile){
                flushSync("app-pause", mobilePauseFlushBudgetMs);
                return;
            }
            boolean schedule;
            synchronized(stateLock){
                lastTickNanos = 0L;
                rollActiveForExitLocked();
                activeSinceUploadNanos = 0L;
                persistStateLocked();
                schedule = hasUploadablePendingLocked();
            }
            if(schedule) scheduleAsyncUpload();
        }catch(Throwable t){
            Log.warn(logTag + " pause flush exception", t);
        }
    }

    private void onAppResume(){
        if(!installed || !isTelemetryEnabled()) return;
        boolean schedule;
        synchronized(stateLock){
            lastTickNanos = 0L;
            schedule = shouldRetryFailedUploadLocked(lastUploadFailed,
                hasUploadablePendingLocked(), System.currentTimeMillis());
        }
        if(schedule) scheduleAsyncUpload();
    }

    /** Roll, persist and wait up to {@code budgetMs} for pending events to be accepted. */
    private void flushSync(String source, long budgetMs){
        if(!installed || Vars.headless || !isTelemetryEnabled()) return;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, budgetMs));
        int activeCount;
        int usageCount;
        synchronized(stateLock){
            lastTickNanos = 0L;
            rollActiveForExitLocked();
            activeSinceUploadNanos = 0L;
            persistStateLocked();
            activeCount = pendingActive.size();
            usageCount = pendingUsage.size();
        }
        Log.info(logTag + " flush start. source=" + source + ", pendingActiveDays=" + activeCount
            + ", pendingUsageDays=" + usageCount + ", budgetMs=" + budgetMs);
        drainWithin(deadline);
    }

    /** Caller is on a non-render thread (or gave up rendering for shutdown); waits within deadline. */
    private void drainWithin(long deadlineNanos){
        for(int round = 0; round < 3; round++){
            UploadTask task;
            boolean submittedNew = false;
            synchronized(stateLock){
                List<Upload> batch = buildUploadsLocked();
                if(!batch.isEmpty()){
                    task = new UploadTask(batch);
                    lastTask = task;
                    lastUploadAttemptMillis = System.currentTimeMillis();
                    submittedNew = true;
                }else{
                    task = lastTask;
                    if(task == null) return;
                    if(task.done.getCount() == 0L && task.allOk) return;
                }
            }

            if(submittedNew){
                ExecutorService executor = uploadExecutor;
                if(executor == null || executor.isShutdown()){
                    task.releaseAll();
                    lastUploadFailed = true;
                    return;
                }
                try{
                    executor.execute(task);
                }catch(Throwable t){
                    task.releaseAll();
                    lastUploadFailed = true;
                    Log.warn(logTag + " failed to schedule flush upload", t);
                    return;
                }
            }

            long remaining = deadlineNanos - System.nanoTime();
            if(remaining <= 0L) return;
            try{
                if(!task.done.await(remaining, TimeUnit.NANOSECONDS)) return;
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();
                return;
            }
            if(!task.allOk) return;
        }
    }

    private void scheduleAsyncUpload(){
        if(!installed || Vars.headless || !isTelemetryEnabled()) return;
        ExecutorService executor = uploadExecutor;
        if(executor == null || executor.isShutdown()) return;

        UploadTask task = null;
        synchronized(stateLock){
            List<Upload> batch = buildUploadsLocked();
            if(!batch.isEmpty()){
                task = new UploadTask(batch);
                lastTask = task;
                lastUploadAttemptMillis = System.currentTimeMillis();
            }
        }
        if(task == null) return;
        try{
            executor.execute(task);
        }catch(Throwable t){
            task.releaseAll();
            lastUploadFailed = true;
            Log.warn(logTag + " failed to schedule upload", t);
        }
    }

    /** Caller must hold {@link #stateLock}. Builds payloads on the calling thread so the worker never touches game state. */
    private List<Upload> buildUploadsLocked(){
        List<Upload> uploads = new ArrayList<>();
        if(pendingActive.isEmpty() && pendingUsage.isEmpty()) return uploads;

        PlayerId id = cachedPlayerId == null ? resolvePlayerId() : cachedPlayerId;
        String distinctId = id == null ? "" : id.value;
        String gameVersion = gameVersion();
        ModMeta meta = resolveModMeta();
        boolean bundled = LogicSugarMod.bekBundled;
        String locale = localeName();
        String platform = platformName();
        // Usage chunks are stamped with the actual checkpoint/upload moment, not the day's first
        // active timestamp; active_date still identifies the local-day bucket.
        String uploadTimestamp = utcTimestamp(System.currentTimeMillis());

        for(Map.Entry<String, String> entry : pendingActive.entrySet()){
            String date = entry.getKey();
            String timestamp = entry.getValue();
            if(inFlightActive.contains(date)) continue;
            inFlightActive.add(date);
            uploads.add(Upload.active(date, timestamp, dailyActivePayload(distinctId, gameVersion,
                meta.version, timestamp, bundled, locale, platform, date)));
        }

        for(Map.Entry<String, UsageEntry> entry : pendingUsage.entrySet()){
            String date = entry.getKey();
            UsageEntry usage = entry.getValue();
            long available = usage.seconds - usage.inFlightSeconds;
            long minutes = available / 60L;
            if(minutes <= 0L) continue;
            long sentSeconds = minutes * 60L;
            usage.inFlightSeconds += sentSeconds;
            uploads.add(Upload.usage(date, sentSeconds, sessionPayload(distinctId, gameVersion,
                meta.version, minutes, uploadTimestamp, bundled, locale, platform, date)));
        }
        return uploads;
    }

    private void markUploadSuccess(Upload upload){
        boolean changed = false;
        synchronized(stateLock){
            if(upload.kind == Upload.KIND_ACTIVE){
                inFlightActive.remove(upload.key);
                if(upload.timestamp.equals(pendingActive.get(upload.key))){
                    pendingActive.remove(upload.key);
                    changed = true;
                }
            }else{
                UsageEntry entry = pendingUsage.get(upload.key);
                if(entry != null){
                    entry.seconds = Math.max(0L, entry.seconds - upload.sentSeconds);
                    entry.inFlightSeconds = Math.max(0L, entry.inFlightSeconds - upload.sentSeconds);
                    if(entry.seconds <= 0L) pendingUsage.remove(upload.key);
                    changed = true;
                }
            }
            if(changed) persistStateLocked();
        }
        if(upload.kind == Upload.KIND_ACTIVE){
            Log.info(logTag + " uploaded daily_active date=" + upload.key);
        }else{
            Log.info(logTag + " uploaded usage date=" + upload.key + ", minutes=" + (upload.sentSeconds / 60L));
        }
    }

    private void releaseInFlight(List<Upload> uploads, int fromIndex){
        if(uploads == null || fromIndex >= uploads.size()) return;
        synchronized(stateLock){
            for(int i = fromIndex; i < uploads.size(); i++){
                Upload upload = uploads.get(i);
                if(upload.kind == Upload.KIND_ACTIVE){
                    inFlightActive.remove(upload.key);
                }else{
                    UsageEntry entry = pendingUsage.get(upload.key);
                    if(entry != null){
                        entry.inFlightSeconds = Math.max(0L, entry.inFlightSeconds - upload.sentSeconds);
                    }
                }
            }
        }
    }

    /**
     * Sends the feedback text as a dedicated PostHog event. HTTP runs on a daemon thread so the
     * settings dialog never blocks the render thread; {@code callback} is delivered on the app
     * thread with the request result.
     */
    public static void sendFeedback(String message, Cons<Boolean> callback){
        String text = message == null ? "" : message.trim();
        if(text.isEmpty()){
            postResult(callback, false);
            return;
        }

        // Read every game-side value on the caller (UI/app) thread; the worker only does HTTP.
        PlayerId id = instance.cachedPlayerId == null ? instance.resolvePlayerId() : instance.cachedPlayerId;
        ModMeta meta = resolveModMeta();
        String payload = feedbackPayload(id.value, playerName(), gameVersion(), meta.version,
            text, utcTimestamp(System.currentTimeMillis()), LogicSugarMod.bekBundled, localeName(), platformName());
        Log.info(logTag + " feedback prepared. length=" + text.length() + ", distinct_id=" + id.value);

        Thread thread = new Thread(() -> {
            boolean ok = false;
            try{
                ok = sendJson(payload, feedbackHttpTimeoutMs);
            }catch(Throwable t){
                Log.warn(logTag + " feedback request exception: " + t);
            }
            postResult(callback, ok);
        }, "logicsugar-posthog-feedback");
        thread.setDaemon(true);
        thread.start();
    }

    /** Usage checkpoint chunk payload; {@code timestamp} is the actual checkpoint/upload moment. */
    static String sessionPayload(String distinctId, String gameVersion, String modVersion,
                                 long usageMinutes, String timestamp, boolean bundled, String locale, String platform,
                                 String activeDate){
        return "{"
            + "\"api_key\":\"" + escapeJson(apiKey) + "\","
            + "\"event\":\"" + eventSessionEnd + "\","
            + "\"distinct_id\":\"" + escapeJson(distinctId) + "\","
            + "\"timestamp\":\"" + escapeJson(timestamp) + "\","
            + "\"properties\":{"
            + "\"player_id\":\"" + escapeJson(distinctId) + "\","
            + "\"game_version\":\"" + escapeJson(gameVersion) + "\","
            + "\"mod_version\":\"" + escapeJson(modVersion) + "\","
            + "\"usage_minutes\":" + Math.max(0L, usageMinutes) + ","
            + "\"active_date\":\"" + escapeJson(activeDate) + "\","
            + "\"telemetry_version\":" + telemetryVersion + ","
            + "\"bundled\":" + bundled + ","
            + "\"locale\":\"" + escapeJson(locale) + "\","
            + "\"platform\":\"" + escapeJson(platform) + "\""
            + "}}";
    }

    /** Presence payload; {@code timestamp} stays the local day's first active moment. */
    static String dailyActivePayload(String distinctId, String gameVersion, String modVersion,
                                     String timestamp, boolean bundled, String locale, String platform,
                                     String activeDate){
        return "{"
            + "\"api_key\":\"" + escapeJson(apiKey) + "\","
            + "\"event\":\"" + eventDailyActive + "\","
            + "\"distinct_id\":\"" + escapeJson(distinctId) + "\","
            + "\"timestamp\":\"" + escapeJson(timestamp) + "\","
            + "\"properties\":{"
            + "\"player_id\":\"" + escapeJson(distinctId) + "\","
            + "\"game_version\":\"" + escapeJson(gameVersion) + "\","
            + "\"mod_version\":\"" + escapeJson(modVersion) + "\","
            + "\"active_date\":\"" + escapeJson(activeDate) + "\","
            + "\"telemetry_version\":" + telemetryVersion + ","
            + "\"bundled\":" + bundled + ","
            + "\"locale\":\"" + escapeJson(locale) + "\","
            + "\"platform\":\"" + escapeJson(platform) + "\""
            + "}}";
    }

    static String feedbackPayload(String distinctId, String playerName, String gameVersion, String modVersion,
                                   String message, String timestamp, boolean bundled, String locale, String platform){
        return "{"
            + "\"api_key\":\"" + escapeJson(apiKey) + "\","
            + "\"event\":\"" + eventFeedback + "\","
            + "\"distinct_id\":\"" + escapeJson(distinctId) + "\","
            + "\"timestamp\":\"" + escapeJson(timestamp) + "\","
            + "\"properties\":{"
            + "\"message\":\"" + escapeJson(message) + "\","
            + "\"player_id\":\"" + escapeJson(distinctId) + "\","
            + "\"player_name\":\"" + escapeJson(playerName) + "\","
            + "\"game_version\":\"" + escapeJson(gameVersion) + "\","
            + "\"mod_version\":\"" + escapeJson(modVersion) + "\","
            + "\"bundled\":" + bundled + ","
            + "\"locale\":\"" + escapeJson(locale) + "\","
            + "\"platform\":\"" + escapeJson(platform) + "\""
            + "}}";
    }

    private static boolean sendJson(String json, int timeoutMs){
        HttpURLConnection conn = null;
        try{
            conn = (HttpURLConnection)new URL(endpoint).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("User-Agent", "LogicSugar-PostHog");
            conn.setDoOutput(true);

            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try(OutputStream out = conn.getOutputStream()){
                out.write(bytes);
            }

            int code = conn.getResponseCode();
            String body = readBody(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream());
            boolean ok = code >= 200 && code < 300;
            if(ok){
                Log.info(logTag + " HTTP " + code + " response=" + snippet(body));
            }else{
                Log.warn(logTag + " HTTP " + code + " response=" + snippet(body));
            }
            return ok;
        }catch(Throwable t){
            Log.warn(logTag + " request exception: " + t);
            return false;
        }finally{
            if(conn != null) conn.disconnect();
        }
    }

    private PlayerId resolvePlayerId(){
        String cached = normalizeRaw(Core.settings.getString(keyStablePlayerId, ""));
        if(isUsableId(cached)){
            // Older builds cached the raw UUID; rewrite it as the local hash on first use.
            String hashed = hashId(cached);
            persistStablePlayerId(hashed);
            return new PlayerId(hashed, "stable-cache");
        }

        if(Vars.player != null){
            String rawPlayerUuid = normalizeRaw(Vars.player.uuid());
            if(isUsableId(rawPlayerUuid)){
                persistStablePlayerId(rawPlayerUuid);
                return new PlayerId(hashId(rawPlayerUuid), "player.uuid");
            }
        }

        if(Vars.platform != null){
            String platformUuid = normalizeRaw(Vars.platform.getUUID());
            if(isUsableId(platformUuid)){
                persistStablePlayerId(platformUuid);
                return new PlayerId(hashId(platformUuid), "platform.uuid");
            }
        }

        // Offline singleplayer can expose "[LOCAL]" from both sources. A per-install UUID keeps
        // DAU usable without merging every offline player into one "unknown" person.
        String generated = "ls-" + UUID.randomUUID();
        persistStablePlayerId(generated);
        return new PlayerId(hashId(generated), "generated");
    }

    /**
     * Hashes a raw player identifier locally so PostHog only ever receives a pseudonymous id.
     * Idempotent: a value already carrying {@link #hashedIdPrefix} passes through unchanged.
     */
    static String hashId(String value){
        String normalized = normalizeRaw(value);
        if(normalized.isEmpty() || normalized.startsWith(hashedIdPrefix)) return normalized;
        byte[] digest;
        try{
            digest = MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
        }catch(NoSuchAlgorithmException e){
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
        StringBuilder out = new StringBuilder(hashedIdPrefix.length() + digest.length * 2);
        out.append(hashedIdPrefix);
        for(byte b : digest){
            int v = b & 0xFF;
            out.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 0x0F, 16));
        }
        return out.toString();
    }

    private static ModMeta resolveModMeta(){
        String modVersion = "unknown";
        if(Vars.mods != null){
            // Standalone: the loaded mod's main class is LogicSugarMod itself.
            Mods.LoadedMod mod = Vars.mods.getMod(LogicSugarMod.class);
            // Bundled: LogicSugarMod is not the host's main class. The dashboard's N/B version
            // breakdown expects the host release code (e.g., 180003 -> B18.3) in that case.
            if(mod == null && LogicSugarMod.bekBundled){
                ClassLoader loader = LogicSugarMod.class.getClassLoader();
                for(Mods.LoadedMod candidate : Vars.mods.list()){
                    if(candidate != null && candidate.meta != null && candidate.main != null
                        && candidate.main.getClass().getClassLoader() == loader){
                        mod = candidate;
                        break;
                    }
                }
            }
            if(mod == null){
                mod = Vars.mods.getMod("LogicSugar");
            }
            if(mod != null && mod.meta != null){
                modVersion = normalize(mod.meta.version, "unknown");
            }
        }
        return new ModMeta(modVersion);
    }

    private static String playerName(){
        if(Vars.player == null || Vars.player.name == null) return "";
        return normalize(Vars.player.name, "");
    }

    private static String gameVersion(){
        return normalize(Version.buildString(), "unknown");
    }

    private static String localeName(){
        try{
            if(Core.bundle != null) return Core.bundle.getLocale().toString();
        }catch(Throwable ignored){
        }
        return Locale.getDefault().toString();
    }

    private static String platformName(){
        return Vars.mobile ? "android" : "desktop";
    }

    private static boolean isUsableId(String value){
        if(value == null) return false;
        String normalized = value.trim();
        if(normalized.isEmpty()) return false;
        return !"[LOCAL]".equalsIgnoreCase(normalized) && !"LOCAL".equalsIgnoreCase(normalized);
    }

    private static String normalizeRaw(String value){
        return value == null ? "" : value.trim();
    }

    private static String normalize(String value, String fallback){
        if(value == null) return fallback;
        String stripped = Strings.stripColors(value).trim();
        return stripped.isEmpty() ? fallback : stripped;
    }

    /** Wall-clock nanoseconds that may count as active play; long frame stalls/suspends are ignored. */
    static long countableDeltaNanos(long deltaNanos, long maxGapNanos){
        return deltaNanos > 0L && deltaNanos <= maxGapNanos ? deltaNanos : 0L;
    }

    static String localDate(long epochMillis, TimeZone zone){
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        format.setTimeZone(zone == null ? TimeZone.getDefault() : zone);
        return format.format(new Date(epochMillis));
    }

    static String utcTimestamp(long epochMillis){
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(epochMillis));
    }

    static String encodePendingActive(Map<String, String> pending){
        if(pending == null || pending.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for(Map.Entry<String, String> entry : pending.entrySet()){
            String date = entry.getKey();
            String timestamp = entry.getValue();
            if(!validDate(date) || !validTimestamp(timestamp)) continue;
            if(out.length() > 0) out.append(';');
            out.append(date).append(',').append(timestamp);
        }
        return out.toString();
    }

    static LinkedHashMap<String, String> decodePendingActive(String encoded){
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if(encoded == null || encoded.trim().isEmpty()) return out;
        for(String item : encoded.split(";")){
            String[] parts = item.trim().split(",", -1);
            if(parts.length != 2) continue;
            String date = parts[0].trim();
            String timestamp = parts[1].trim();
            if(!validDate(date) || !validTimestamp(timestamp)) continue;
            out.put(date, timestamp);
        }
        return out;
    }

    static String encodePendingUsage(Map<String, UsageEntry> pending){
        if(pending == null || pending.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for(Map.Entry<String, UsageEntry> mapEntry : pending.entrySet()){
            String date = mapEntry.getKey();
            UsageEntry entry = mapEntry.getValue();
            if(entry == null || !validDate(date) || !validTimestamp(entry.timestamp) || entry.seconds <= 0L) continue;
            if(out.length() > 0) out.append(';');
            out.append(date).append(',').append(entry.timestamp).append(',').append(entry.seconds);
        }
        return out.toString();
    }

    static LinkedHashMap<String, UsageEntry> decodePendingUsage(String encoded){
        LinkedHashMap<String, UsageEntry> out = new LinkedHashMap<>();
        if(encoded == null || encoded.trim().isEmpty()) return out;
        for(String item : encoded.split(";")){
            String[] parts = item.trim().split(",", -1);
            if(parts.length != 3) continue;
            String date = parts[0].trim();
            String timestamp = parts[1].trim();
            if(!validDate(date) || !validTimestamp(timestamp)) continue;
            long seconds;
            try{
                seconds = Long.parseLong(parts[2].trim());
            }catch(NumberFormatException ignored){
                continue;
            }
            if(seconds <= 0L) continue;
            out.put(date, new UsageEntry(timestamp, Math.min(maxPendingSeconds, seconds)));
        }
        return out;
    }

    static String encodeReportedDates(Iterable<String> dates){
        if(dates == null) return "";
        StringBuilder out = new StringBuilder();
        for(String date : dates){
            if(!validDate(date)) continue;
            if(out.length() > 0) out.append(';');
            out.append(date);
        }
        return out.toString();
    }

    static LinkedHashSet<String> decodeReportedDates(String encoded){
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if(encoded == null || encoded.trim().isEmpty()) return out;
        for(String item : encoded.split(";")){
            String date = item.trim();
            if(validDate(date)) out.add(date);
        }
        return out;
    }

    private static boolean validDate(String value){
        if(value == null || value.length() != 10) return false;
        return value.charAt(4) == '-' && value.charAt(7) == '-';
    }

    private static boolean validTimestamp(String value){
        if(value == null || value.length() < 20 || value.length() > 24) return false;
        return value.charAt(10) == 'T' && value.endsWith("Z");
    }

    private static long saturatedAdd(long a, long b){
        long result = a + b;
        return result < 0L ? Long.MAX_VALUE : result;
    }

    static String escapeJson(String value){
        if(value == null) return "";
        StringBuilder out = new StringBuilder(value.length() + 16);
        for(int i = 0; i < value.length(); i++){
            char c = value.charAt(i);
            switch(c){
                case '\"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if(c < 0x20){
                        out.append(String.format("\\u%04x", (int)c));
                    }else{
                        out.append(c);
                    }
            }
        }
        return out.toString();
    }

    private static String readBody(InputStream stream){
        if(stream == null) return "";
        try(InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream(256)){
            byte[] buffer = new byte[1024];
            int len;
            while((len = in.read(buffer)) >= 0){
                out.write(buffer, 0, len);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }catch(Throwable ignored){
            return "";
        }
    }

    private static String snippet(String text){
        if(text == null) return "";
        String oneLine = text.replace('\n', ' ').replace('\r', ' ').trim();
        if(oneLine.length() <= 220) return oneLine;
        return oneLine.substring(0, 220) + "...";
    }

    private static void postResult(Cons<Boolean> callback, boolean ok){
        if(callback == null) return;
        if(Core.app != null){
            Core.app.post(() -> callback.get(ok));
        }else{
            callback.get(ok);
        }
    }

    private void installShutdownHook(){
        Thread shutdownHook = new Thread(() -> {
            try{
                flushSync("shutdown-hook", exitFlushBudgetMs);
            }catch(Throwable t){
                Log.warn(logTag + " shutdown hook flush exception", t);
            }
        }, "logicsugar-posthog-shutdown");
        shutdownHook.setDaemon(true);
        try{
            Runtime.getRuntime().addShutdownHook(shutdownHook);
        }catch(Throwable t){
            Log.warn(logTag + " failed to install shutdown hook", t);
        }
    }

    private void persistStablePlayerId(String value){
        if(!isUsableId(value)) return;
        String normalized = hashId(value);
        if(normalized.equals(normalizeRaw(Core.settings.getString(keyStablePlayerId, "")))) return;
        Core.settings.put(keyStablePlayerId, normalized);
        try{
            Core.settings.forceSave();
        }catch(Throwable t){
            Log.warn(logTag + " stable player id forceSave failed", t);
        }
    }

    /** One local-day usage bucket; {@code inFlightSeconds} is transient and never persisted. */
    static final class UsageEntry{
        final String timestamp;
        long seconds;
        long inFlightSeconds;

        UsageEntry(String timestamp, long seconds){
            this.timestamp = timestamp == null ? "" : timestamp;
            this.seconds = Math.max(0L, seconds);
        }
    }

    private static final class Upload{
        static final int KIND_ACTIVE = 0;
        static final int KIND_USAGE = 1;

        final int kind;
        final String key;
        final String timestamp;
        final long sentSeconds;
        final String json;

        private Upload(int kind, String key, String timestamp, long sentSeconds, String json){
            this.kind = kind;
            this.key = key;
            this.timestamp = timestamp;
            this.sentSeconds = sentSeconds;
            this.json = json;
        }

        static Upload active(String date, String timestamp, String json){
            return new Upload(KIND_ACTIVE, date, timestamp, 0L, json);
        }

        static Upload usage(String date, long sentSeconds, String json){
            return new Upload(KIND_USAGE, date, "", sentSeconds, json);
        }
    }

    private final class UploadTask implements Runnable{
        final List<Upload> uploads;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean allOk;

        UploadTask(List<Upload> uploads){
            this.uploads = uploads;
        }

        void releaseAll(){
            releaseInFlight(uploads, 0);
        }

        @Override
        public void run(){
            boolean ok = true;
            int index = 0;
            try{
                for(; index < uploads.size(); index++){
                    // A runtime opt-out must stop the rest of an already-submitted batch too.
                    if(!isTelemetryEnabled()){
                        ok = false;
                        break;
                    }
                    Upload upload = uploads.get(index);
                    if(!sendJson(upload.json, uploadRequestTimeoutMs)){
                        ok = false;
                        break;
                    }
                    markUploadSuccess(upload);
                }
            }catch(Throwable t){
                ok = false;
                Log.warn(logTag + " upload task exception", t);
            }finally{
                releaseInFlight(uploads, index);
                allOk = uploadSucceeded(ok, index, uploads.size());
                lastUploadFailed = !allOk;
                done.countDown();
            }
        }
    }

    /** Whole-batch success check: false clears {@link #lastUploadFailed}, true keeps retries gated. */
    static boolean uploadSucceeded(boolean ok, int sentCount, int batchSize){
        return ok && sentCount == batchSize;
    }

    private static final class PlayerId{
        final String value;
        final String source;

        PlayerId(String value, String source){
            this.value = value;
            this.source = source;
        }
    }

    private static final class ModMeta{
        final String version;

        ModMeta(String version){
            this.version = version;
        }
    }
}
