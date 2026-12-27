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
        timeAndPendingState();
        sourceContract();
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
        String json = PostHogReporter.sessionPayload("player-1", "name", "160.1", "5.9.2",
            17L, "2026-11-02T12:00:00Z", true, "zh_CN", "desktop", "2026-11-02");
        require(json, "\"event\":\"logicsugar_session_end\"", "session event name");
        require(json, "\"distinct_id\":\"player-1\"", "distinct id");
        require(json, "\"timestamp\":\"2026-11-02T12:00:00Z\"", "timestamp");
        require(json, "\"player_id\":\"player-1\"", "player id property");
        require(json, "\"player_name\":\"name\"", "player name property");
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
        String json = PostHogReporter.dailyActivePayload("player-1", "name", "160.1", "5.9.2",
            "2026-11-02T12:00:00Z", false, "en_US", "android", "2026-11-02");
        require(json, "\"event\":\"logicsugar_daily_active\"", "daily active event name");
        require(json, "\"distinct_id\":\"player-1\"", "distinct id");
        require(json, "\"timestamp\":\"2026-11-02T12:00:00Z\"", "timestamp");
        require(json, "\"player_id\":\"player-1\"", "player id property");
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
        require(json, "\"message\":\"第一行\\n第二行 \\\"quoted\\\" \\\\ tail\"",
            "feedback text must be JSON escaped");
        require(json, "\"distinct_id\":\"player-2\"", "feedback distinct id");
        check(!json.contains("\"usage_minutes\""), "feedback is not a usage event");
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
        check(!reporter.contains("skipping standalone session telemetry")
                && !reporter.contains("if(flushed || LogicSugarMod.bekBundled"),
            "bundled mode must keep reporting into the same LogicSugar dashboard");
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
            "logicsugar.feedback.empty"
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

    private static void check(boolean condition, String message){
        if(!condition) throw new AssertionError(message);
    }
}
