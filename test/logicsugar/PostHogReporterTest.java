package logicsugar;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;

/**
 * PostHog reporting contract: the event/property names the dashboards query, JSON escaping for
 * free-form feedback, the wall-clock minute math, per-day pending-state persistence, and the
 * bundled/unbundled reporting policy.
 *
 * <p>No HTTP request is made here. The wire shape is pinned as text so a rename cannot silently
 * break the automation queries; country is enriched by PostHog from the request IP and therefore
 * must never appear in our payload.</p>
 */
public final class PostHogReporterTest{
    private PostHogReporterTest(){}

    public static void main(String[] args) throws IOException{
        escaping();
        idHashing();
        sessionPayloadContract();
        dailyActivePayloadContract();
        feedbackPayloadContract();
        uploadSchedulingContract();
        timeAndPendingState();
        sourceContract();
        optOutAndPrivacyContract();
        telemetryToggleContract();
        bundledSkipContract();
        bundleContract();
        dualFormEntry();
        System.out.println("PostHogReporterTest: all checks passed");
    }

    private static void escaping(){
        check("plain".equals(PostHogReporter.escapeJson("plain")), "plain text must pass through");
        check("a\\\"b".equals(PostHogReporter.escapeJson("a\"b")), "quotes must be escaped");
        check("a\\\\b".equals(PostHogReporter.escapeJson("a\\b")), "backslashes must be escaped");
        check("a\\nb\\tc\\rd".equals(PostHogReporter.escapeJson("a\nb\tc\rd")),
            "control characters must use JSON escapes");
        check("\\u0001".equals(PostHogReporter.escapeJson("\u0001")),
            "other control characters must use \\u escapes");
        check("中文反馈".equals(PostHogReporter.escapeJson("中文反馈")),
            "non-ASCII text must stay readable UTF-8, not be escaped");
        check("".equals(PostHogReporter.escapeJson(null)), "null must become an empty string");
    }

    /** Telemetry only receives the local SHA-256 digest; hashing must be stable and idempotent. */
    private static void idHashing(){
        String expected = "sha256:b28f21b0bdbd3fab882a57f606ca6cc3a3d066f66cecc31af2c65c96748e7bad";
        check(expected.equals(PostHogReporter.hashId("fz1DETuNXJI=")),
            "known Mindustry UUID must map to its lowercase SHA-256 digest");
        check(expected.equals(PostHogReporter.hashId("  fz1DETuNXJI=  ")),
            "surrounding whitespace must not change the digest");
        check(expected.equals(PostHogReporter.hashId(expected)),
            "an already hashed id must pass through unchanged");
        check("".equals(PostHogReporter.hashId("")), "empty ids stay empty");
        check("".equals(PostHogReporter.hashId(null)), "null ids stay empty");
        check(PostHogReporter.hashId("A").startsWith(PostHogReporter.hashedIdPrefix),
            "hashed ids must carry the sha256: prefix so they are never hashed twice");
        check(!PostHogReporter.hashId("A").contains("A"),
            "the raw identifier must not survive inside the digest");
    }

    private static void sessionPayloadContract(){
        String dayFirst = PostHogReporter.utcTimestamp(Instant.parse("2026-11-02T00:05:00Z").toEpochMilli());
        String checkpoint = PostHogReporter.utcTimestamp(Instant.parse("2026-11-02T00:20:00Z").toEpochMilli());
        check(!checkpoint.equals(dayFirst), "checkpoint timestamp must differ from the day's first active moment");
        String json = PostHogReporter.sessionPayload("player-1", "160.1", "5.9.2",
            17L, checkpoint, true, "zh_CN", "desktop", "2026-11-02");
        require(json, "\"event\":\"logicsugar_session_end\"", "session event name");
        require(json, "\"distinct_id\":\"player-1\"", "distinct id");
        require(json, "\"timestamp\":\"" + checkpoint + "\"", "usage timestamp must be the checkpoint/upload moment");
        check(!json.contains(dayFirst), "usage timestamp must not reuse the day's first active moment");
        require(json, "\"player_id\":\"player-1\"", "player id property");
        check(!json.contains("\"player_name\""), "usage events must not include player_name");
        require(json, "\"game_version\":\"160.1\"", "game version property");
        require(json, "\"mod_version\":\"5.9.2\"", "mod version property");
        require(json, "\"usage_minutes\":17", "usage minutes must be a JSON number");
        require(json, "\"active_date\":\"2026-11-02\"", "active day bucket");
        require(json, "\"telemetry_version\":2", "telemetry version marker");
        require(json, "\"bundled\":true", "bundled flag");
        require(json, "\"locale\":\"zh_CN\"", "locale property");
        require(json, "\"platform\":\"desktop\"", "platform property");
        check(!json.contains("$geoip"), "country must be left to PostHog ingestion, not sent by the mod");
        check(!json.contains("usage_minutes\":\"17\""), "usage_minutes must not be quoted");
    }

    private static void dailyActivePayloadContract(){
        String json = PostHogReporter.dailyActivePayload("player-1", "160.1", "5.9.2",
            "2026-11-02T12:00:00Z", false, "en_US", "android", "2026-11-02");
        require(json, "\"event\":\"logicsugar_daily_active\"", "daily active event name");
        require(json, "\"distinct_id\":\"player-1\"", "distinct id");
        require(json, "\"timestamp\":\"2026-11-02T12:00:00Z\"", "daily active keeps the day's first active timestamp");
        require(json, "\"player_id\":\"player-1\"", "player id property");
        check(!json.contains("\"player_name\""), "daily active must not include player_name");
        require(json, "\"game_version\":\"160.1\"", "game version property");
        require(json, "\"mod_version\":\"5.9.2\"", "mod version property");
        require(json, "\"active_date\":\"2026-11-02\"", "active day bucket");
        require(json, "\"telemetry_version\":2", "telemetry version marker");
        require(json, "\"bundled\":false", "bundled flag");
        require(json, "\"locale\":\"en_US\"", "locale property");
        require(json, "\"platform\":\"android\"", "platform property");
        check(!json.contains("\"usage_minutes\""), "daily active is a presence event, not a duration event");
        check(!json.contains("$geoip"), "country must be left to PostHog ingestion, not sent by the mod");
    }

    private static void feedbackPayloadContract(){
        String message = "第一行\n第二行 \"quoted\" \\ tail";
        String json = PostHogReporter.feedbackPayload("player-2", "name", "160.1", "180003",
            message, "2026-11-02T12:00:00Z", true, "en_US", "android");
        require(json, "\"event\":\"logicsugar_feedback\"", "feedback event name");
        require(json, "\"mod_version\":\"180003\"", "bundled host version must stay a string");
        require(json, "\"platform\":\"android\"", "platform property");
        require(json, "\"player_name\":\"name\"", "user-initiated feedback still carries player_name");
        require(json, "\"message\":\"第一行\\n第二行 \\\"quoted\\\" \\\\ tail\"",
            "feedback text must be JSON escaped");
        require(json, "\"distinct_id\":\"player-2\"", "feedback distinct id");
        check(!json.contains("\"usage_minutes\""), "feedback is not a usage event");
    }

    /**
     * A continuously active player must not upload usage every minute: the 15-minute checkpoint,
     * leaving play/pause/dispose/shutdown, and retries after an actual failure are the only
     * triggers. Retries wait at least {@code retryPendingMillis}.
     */
    private static void uploadSchedulingContract(){
        check(PostHogReporter.uploadIntervalSeconds == 15 * 60,
            "usage checkpoint interval must stay 15 minutes");
        check(PostHogReporter.retryPendingMillis == 60 * 1000,
            "failed-upload retry delay must stay 60 seconds");
        for(long minute = 1; minute <= 14; minute++){
            check(!PostHogReporter.shouldRetryFailedUpload(false, true, minute * 60_000L, 0L),
                "newly accumulated usage alone must not schedule an upload at minute " + minute);
        }
        check(!PostHogReporter.shouldRetryFailedUpload(true, true, 59_999L, 0L),
            "retry must not fire before retryPendingMillis");
        check(PostHogReporter.shouldRetryFailedUpload(true, true, 60_000L, 0L),
            "a failed upload with pending data must retry after retryPendingMillis");
        check(!PostHogReporter.shouldRetryFailedUpload(true, false, 600_000L, 0L),
            "a failed upload with nothing uploadable must not schedule");
        check(PostHogReporter.shouldRetryFailedUpload(true, true, 125_000L, 65_000L),
            "retry timing is measured from the last upload attempt");

        check(!PostHogReporter.shouldEnterInactiveTransition(0L, 0L),
            "inactive state with no leftover timing must not re-enter the leave-play branch every frame");
        check(PostHogReporter.shouldEnterInactiveTransition(123L, 0L),
            "leaving active play with a live tick must enter the transition once");
        check(PostHogReporter.shouldEnterInactiveTransition(0L, 999L),
            "a leftover sub-second remainder triggers at most the one-shot exit pass");
        check(!PostHogReporter.shouldEnterInactiveTransition(0L, 0L),
            "after rollActiveForExitLocked clears activeNanos, further frames are no-ops");

        check(PostHogReporter.uploadSucceeded(true, 3, 3),
            "a fully sent batch must clear lastUploadFailed");
        check(!PostHogReporter.uploadSucceeded(false, 3, 3),
            "a failed request must keep lastUploadFailed set");
        check(!PostHogReporter.uploadSucceeded(true, 2, 3),
            "a partially sent batch must count as failed");
    }

    private static void timeAndPendingState(){
        check(PostHogReporter.countableDeltaNanos(0L, PostHogReporter.maxTickGapNanos) == 0L,
            "zero wall-clock delta counts nothing");
        check(PostHogReporter.countableDeltaNanos(1_000_000_000L, PostHogReporter.maxTickGapNanos) == 1_000_000_000L,
            "one second of wall-clock time counts");
        check(PostHogReporter.countableDeltaNanos(PostHogReporter.maxTickGapNanos + 1L,
            PostHogReporter.maxTickGapNanos) == 0L, "long stall/suspend gaps must not count as play time");
        check(PostHogReporter.countableDeltaNanos(-5L, PostHogReporter.maxTickGapNanos) == 0L,
            "negative deltas must not count");

        long epochMillis = Instant.parse("2026-12-27T16:30:00Z").toEpochMilli();
        TimeZone utc = TimeZone.getTimeZone("UTC");
        TimeZone cst = TimeZone.getTimeZone("GMT+8");
        check("2026-12-27T16:30:00Z".equals(PostHogReporter.utcTimestamp(epochMillis)),
            "UTC timestamps must stay canonical");
        check("2026-12-27".equals(PostHogReporter.localDate(epochMillis, utc)),
            "UTC local date");
        check("2026-12-28".equals(PostHogReporter.localDate(epochMillis, cst)),
            "local date must follow the device timezone across midnight");

        Map<String, String> active = new LinkedHashMap<>();
        active.put("2026-12-27", "2026-12-27T01:02:03Z");
        active.put("2026-12-28", "2026-12-28T04:05:06Z");
        String encodedActive = PostHogReporter.encodePendingActive(active);
        check("2026-12-27,2026-12-27T01:02:03Z;2026-12-28,2026-12-28T04:05:06Z".equals(encodedActive),
            "pending daily-active entries must round-trip compactly");
        LinkedHashMap<String, String> decodedActive =
            PostHogReporter.decodePendingActive(encodedActive + ";garbage;2026-12-29");
        check(decodedActive.size() == 2
                && "2026-12-28T04:05:06Z".equals(decodedActive.get("2026-12-28")),
            "malformed pending daily-active entries must be ignored");

        Map<String, PostHogReporter.UsageEntry> usage = new LinkedHashMap<>();
        usage.put("2026-12-27", new PostHogReporter.UsageEntry("2026-12-27T01:02:03Z", 3661L));
        usage.put("2026-12-28", new PostHogReporter.UsageEntry("2026-12-28T04:05:06Z", 0L));
        String encodedUsage = PostHogReporter.encodePendingUsage(usage);
        check("2026-12-27,2026-12-27T01:02:03Z,3661".equals(encodedUsage),
            "pending usage buckets must round-trip compactly");
        LinkedHashMap<String, PostHogReporter.UsageEntry> decodedUsage = PostHogReporter.decodePendingUsage(
            encodedUsage + ";bad,entry;2026-12-29,2026-12-29T00:00:00Z,-5;2026-12-30,2026-12-30T00:00:00Z,nan");
        check(decodedUsage.size() == 1
                && decodedUsage.get("2026-12-27").seconds == 3661L
                && decodedUsage.get("2026-12-27").inFlightSeconds == 0L,
            "malformed/negative pending usage entries must be ignored");

        LinkedHashSet<String> dates = PostHogReporter.decodeReportedDates("2026-12-27;2026-12-28;bad;2026-12-27");
        check(dates.size() == 2 && dates.contains("2026-12-27") && dates.contains("2026-12-28"),
            "reported daily-active dates must be deduplicated and validated");
        check("2026-12-27;2026-12-28".equals(PostHogReporter.encodeReportedDates(dates)),
            "reported daily-active dates must round-trip");
    }

    private static void sourceContract() throws IOException{
        String reporter = SourceNails.readSource("src/logicsugar/PostHogReporter.java");
        check(!reporter.contains("Time.delta"),
            "usage must not depend on frame-tick delta; wall-clock timing is required");
        check(reporter.contains("System.nanoTime()"),
            "usage accumulation must use wall-clock nanoTime");
        check(reporter.contains("isPlaying() && !Vars.state.isEditor()"),
            "only unpaused gameplay must count as usage/presence");
        check(reporter.contains("logicsugar_daily_active") && reporter.contains("usage_minutes"),
            "presence and usage streams must stay separate");
        check(reporter.contains("Core.app.addListener"),
            "app pause/resume must be handled for mobile background kills");
        check(reporter.contains("telemetry_version"),
            "wire payloads must carry the telemetry version marker");

        String onUpdate = SourceNails.methodBody(reporter, "private void onUpdate(");
        check(onUpdate.contains("activeSinceUploadNanos >= uploadIntervalSeconds * 1_000_000_000L"),
            "usage uploads need the periodic checkpoint trigger");
        check(onUpdate.contains("shouldRetryFailedUploadLocked(lastUploadFailed,"),
            "in-play retries must be gated on an actual previous upload failure");
        check(!onUpdate.contains("lastUploadAttemptMillis"),
            "onUpdate retry timing must go through the failure-gated helper, never raw elapsed checks");
        check(onUpdate.contains("shouldEnterInactiveTransition(lastTickNanos, activeNanos)"),
            "the leave-play branch must use the one-shot transition helper");
        check(onUpdate.contains("rollActiveForExitLocked();"),
            "leaving active play must clear the sub-second remainder");
        String exitRoll = SourceNails.methodBody(reporter, "private void rollActiveForExitLocked(");
        check(exitRoll.contains("rollActiveLocked();") && exitRoll.contains("activeNanos = 0L;"),
            "exit roll must deposit whole seconds and discard the sub-second remainder");
        check(SourceNails.methodBody(reporter, "private void onAppPause(").contains("rollActiveForExitLocked();"),
            "app pause must also discard the sub-second remainder");
        check(SourceNails.methodBody(reporter, "private void flushSync(").contains("rollActiveForExitLocked();"),
            "dispose/shutdown flush must also discard the sub-second remainder");

        String onAppResume = SourceNails.methodBody(reporter, "private void onAppResume(");
        check(onAppResume.contains("shouldRetryFailedUploadLocked(lastUploadFailed,"),
            "app resume must use the same 60s failed-upload retry gate as active play");
        check(!onAppResume.contains("schedule = hasUploadablePendingLocked();"),
            "app resume must not schedule pending uploads unconditionally");

        String uploadTask = SourceNails.blockFrom(reporter, "private final class UploadTask");
        int disableCheck = uploadTask.indexOf("if(!isTelemetryEnabled())");
        int sendCall = uploadTask.indexOf("sendJson(upload.json");
        check(disableCheck >= 0 && sendCall > disableCheck,
            "each upload in a submitted batch must re-check the opt-out before sending");
        check(uploadTask.contains("releaseInFlight(uploads, index)"),
            "bailing out of a disabled batch must release remaining in-flight markers");
        check(reporter.contains("lastUploadFailed = !allOk;"),
            "upload tasks must record failure/success for retry gating");

        String buildUploads = SourceNails.methodBody(reporter, "private List<Upload> buildUploadsLocked(");
        check(buildUploads.contains("utcTimestamp(System.currentTimeMillis())"),
            "usage checkpoint timestamp must come from the actual upload moment");
        check(buildUploads.contains("minutes, uploadTimestamp, bundled"),
            "sessionPayload must receive the checkpoint upload timestamp");
        check(!buildUploads.contains("usage.timestamp"),
            "usage uploads must not reuse the day-first active timestamp");
        check(buildUploads.contains("timestamp, bundled, locale, platform, date"),
            "daily_active must keep the day's first active timestamp");
    }

    /** Opting out must skip listeners/hook/uploads; explicit feedback remains available. */
    private static void optOutAndPrivacyContract() throws IOException{
        String reporter = SourceNails.readSource("src/logicsugar/PostHogReporter.java");
        check(reporter.contains("keyTelemetryEnabled = \"logicsugar-telemetry-enabled\""),
            "telemetry opt-out key must stay logicsugar-telemetry-enabled");
        String onClientLoad = SourceNails.methodBody(reporter, "private void onClientLoad(");
        check(onClientLoad.contains("Core.settings.defaults(keyTelemetryEnabled, true)"),
            "telemetry must default to enabled");
        int optOut = onClientLoad.indexOf("if(!isTelemetryEnabled())");
        check(optOut >= 0, "onClientLoad must honor the telemetry opt-out");
        String[] installedLater = {
            "Events.run(EventType.Trigger.update",
            "Core.app.addListener(",
            "installShutdownHook();",
            "scheduleAsyncUpload();"
        };
        for(String later : installedLater){
            int at = onClientLoad.indexOf(later);
            check(at >= 0, "onClientLoad missing expected install step: " + later);
            check(at > optOut, "opt-out must return before " + later);
        }
        check(SourceNails.methodBody(reporter, "private void onUpdate(")
                .contains("if(!installed || !isTelemetryEnabled()) return;"),
            "onUpdate must re-check the opt-out dynamically");
        check(SourceNails.methodBody(reporter, "private void onAppPause(")
                .contains("if(!installed || !isTelemetryEnabled()) return;"),
            "app pause flush must re-check the opt-out dynamically");
        check(SourceNails.methodBody(reporter, "private void onAppResume(")
                .contains("if(!installed || !isTelemetryEnabled()) return;"),
            "app resume must re-check the opt-out dynamically");
        check(SourceNails.methodBody(reporter, "private void flushSync(")
                .contains("!isTelemetryEnabled()"),
            "dispose/shutdown flush must re-check the opt-out dynamically");
        check(SourceNails.methodBody(reporter, "private void scheduleAsyncUpload(")
                .contains("!isTelemetryEnabled()"),
            "async upload scheduling must re-check the opt-out dynamically");
        check(!SourceNails.methodBody(reporter, "public static void sendFeedback(")
                .contains("isTelemetryEnabled"),
            "explicit feedback must still work when telemetry is opted out");
        String sessionBody = SourceNails.methodBody(reporter, "static String sessionPayload(");
        String dailyBody = SourceNails.methodBody(reporter, "static String dailyActivePayload(");
        String feedbackBody = SourceNails.methodBody(reporter, "static String feedbackPayload(");
        check(!sessionBody.contains("player_name"), "session payload must not include player_name");
        check(!dailyBody.contains("player_name"), "daily active payload must not include player_name");
        check(countOf(sessionBody, "player_name") + countOf(dailyBody, "player_name")
                + countOf(feedbackBody, "player_name") == 1,
            "player_name must appear in exactly one payload (feedbackPayload)");
        check(feedbackBody.contains("player_name"),
            "user-initiated feedback must keep player_name");
    }

    private static void telemetryToggleContract() throws IOException{
        String settings = SourceNails.readSource("src/logicsugar/LogicSugarSettings.java");
        String build = SourceNails.methodBody(settings, "private static void build(");
        check(build.contains("if(!LogicSugarMod.bekBundled)") && build.contains("addTelemetryPref(table)"),
            "standalone settings page must expose the telemetry toggle only when not bundled");
        String pref = SourceNails.methodBody(settings, "static void addTelemetryPref(");
        check(pref.contains("PostHogReporter.keyTelemetryEnabled") && pref.contains("checkPref"),
            "telemetry toggle must bind to PostHogReporter.keyTelemetryEnabled");
        String mod = SourceNails.readSource("src/logicsugar/LogicSugarMod.java");
        check(!SourceNails.methodBody(mod, "public void bekBuildSettings(").contains("keyTelemetryEnabled"),
            "bundled Neon settings must not duplicate LogicSugar's telemetry toggle");
    }

    private static void bundledSkipContract() throws IOException{
        String mod = SourceNails.readSource("src/logicsugar/LogicSugarMod.java");
        String init = SourceNails.methodBody(mod, "public void init(");
        int guard = init.indexOf("if(bekBundled) return;");
        int install = init.indexOf("PostHogReporter.install()");
        check(guard >= 0 && install >= 0 && guard < install,
            "bundled Neon builds must skip installing LogicSugar's usage reporter (host owns telemetry)");
        String reporter = SourceNails.readSource("src/logicsugar/PostHogReporter.java");
        check(SourceNails.methodBody(reporter, "private void onClientLoad(").contains("LogicSugarMod.bekBundled"),
            "reporter install must also guard bundled mode defensively");
    }

    private static void bundleContract() throws IOException{
        File root = SourceNails.root();
        String[] keys = {
            "logicsugar.feedback",
            "logicsugar.feedback.title",
            "logicsugar.feedback.hint",
            "logicsugar.feedback.placeholder",
            "logicsugar.feedback.privacy",
            "logicsugar.feedback.send",
            "logicsugar.feedback.sending",
            "logicsugar.feedback.sent",
            "logicsugar.feedback.failed",
            "logicsugar.feedback.empty",
            "setting.logicsugar-telemetry-enabled.name",
            "setting.logicsugar-telemetry-enabled.description"
        };
        for(String name : new String[]{"bundle.properties", "bundle_zh_CN.properties", "bundle_zh_TW.properties"}){
            Properties bundle = load(root, name);
            for(String key : keys){
                require(bundle, name, key);
            }
        }
    }

    /** The settings page and the Neon aggregate form must both expose the feedback row. */
    private static void dualFormEntry() throws IOException{
        String settings = SourceNails.readSource("src/logicsugar/LogicSugarSettings.java");
        String mod = SourceNails.readSource("src/logicsugar/LogicSugarMod.java");
        check(SourceNails.methodBody(settings, "private static void build(").contains("new FeedbackButtonSetting()"),
            "standalone settings page must register the feedback row");
        check(SourceNails.methodBody(mod, "public void bekBuildSettings(")
                .contains("new LogicSugarSettings.FeedbackButtonSetting()"),
            "Neon aggregate settings page must register the feedback row");
        check(SourceNails.methodBody(mod, "public void init(").contains("PostHogReporter.install()"),
            "the reporter must be installed on client load");
    }

    private static Properties load(File root, String name) throws IOException{
        Properties properties = new Properties();
        try(Reader reader = new InputStreamReader(
            Files.newInputStream(root.toPath().resolve("assets/bundles").resolve(name)), StandardCharsets.UTF_8)){
            properties.load(reader);
        }
        return properties;
    }

    private static void require(Properties bundle, String name, String key){
        check(bundle.getProperty(key) != null, name + " is missing " + key);
    }

    private static void require(String json, String needle, String what){
        check(json.contains(needle), what + " missing from " + json);
    }

    private static int countOf(String source, String needle){
        int count = 0;
        for(int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + needle.length())){
            count++;
        }
        return count;
    }

    private static void check(boolean condition, String message){
        if(!condition) throw new AssertionError(message);
    }
}
