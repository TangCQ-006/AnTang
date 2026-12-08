package com.antang.api.business;

import com.antang.api.business.PsychosocialAssessmentController.Assessment;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BehaviorRecords {
    private final JdbcTemplate jdbc;

    public BehaviorRecords(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public FearSummary summary(UUID patient, int days) {
        OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime start = end.minusDays(days);
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query("""
                SELECT kind, SUM(count) AS total
                FROM fear_behavior_logs
                WHERE user_id = ? AND occurred_at BETWEEN ? AND ?
                GROUP BY kind
                ORDER BY kind
                """, row -> {
                    counts.put(row.getString("kind"), row.getLong("total"));
                }, patient, start, end);

        List<BeliefSummary> beliefs = jdbc.query("""
                SELECT belief_code, mentions, reframes, denials, quote, detected_at
                FROM (
                    SELECT belief_code, quote, detected_at, id,
                           COUNT(*) FILTER (WHERE occurrence = 'mentioned') OVER by_code AS mentions,
                           COUNT(*) FILTER (WHERE occurrence = 'reframed') OVER by_code AS reframes,
                           COUNT(*) FILTER (WHERE occurrence = 'denied') OVER by_code AS denials,
                           ROW_NUMBER() OVER (PARTITION BY belief_code ORDER BY detected_at DESC, id DESC) AS rank
                    FROM hypoglycemia_belief_events
                    WHERE user_id = ? AND detected_at BETWEEN ? AND ?
                    WINDOW by_code AS (PARTITION BY belief_code)
                ) ranked
                WHERE rank = 1
                ORDER BY detected_at DESC, id DESC
                """, (row, index) -> new BeliefSummary(row.getString("belief_code"), row.getLong("mentions"),
                row.getLong("reframes"), row.getLong("denials"), row.getString("quote"),
                row.getObject("detected_at", OffsetDateTime.class)), patient, start, end);

        Assessment assessment = PsychosocialAssessmentController.findLatest(jdbc, patient);
        double weeks = days / 7.0;
        double monitoring = (counts.getOrDefault("extra_check", 0L)
                + counts.getOrDefault("night_check", 0L)) / weeks;
        double avoidance = (counts.getOrDefault("exercise_avoidance", 0L)
                + counts.getOrDefault("insulin_hold", 0L)) / weeks;
        var comparison = compare(assessment, avoidance, monitoring);
        return new FearSummary(start, end, counts, counts.values().stream().mapToLong(Long::longValue).sum(),
                monitoring, avoidance, beliefs, assessment, comparison.kind(), comparison.note());
    }

    private static Comparison compare(Assessment assessment, double avoidance, double monitoring) {
        if (assessment == null) {
            return new Comparison("unknown", avoidance != 0 || monitoring != 0
                    ? "还没有心理社会评估，行为记录已经存在；建议先补一次评估再比对。"
                    : "窗口内既没有评估也没有行为记录。");
        }
        int score = assessment.fearBehaviorPercent();
        boolean explicitHigh = score >= 50;
        boolean implicitHigh = avoidance >= 2;
        if (explicitHigh && !implicitHigh) {
            return new Comparison("explicit_higher", "问卷的回避分量表为 " + score + " 分（偏高），"
                    + "但窗口内几乎没有回避行为记录；可能是实际回避没有被说出来，也可能分数受近期事件影响。");
        }
        if (!explicitHigh && implicitHigh) {
            return new Comparison("implicit_higher", "问卷的回避分量表只有 " + score + " 分，"
                    + "但实际回避行为约 " + weekly(avoidance) + " 次/周；"
                    + "这属于「嘴上说不怕、行为上怕」，不宜只按问卷分数判断。");
        }
        if (explicitHigh) {
            return new Comparison("aligned", "问卷与行为都指向回避偏高，方向一致。");
        }
        if (monitoring != 0) {
            return new Comparison("aligned", "问卷与行为都不指向明显回避，但过度监测约 "
                    + weekly(monitoring) + " 次/周，关注点可能在「随时确认」而不是「回避」。");
        }
        return new Comparison("aligned", "问卷与行为都未见明显回避。");
    }

    private static String weekly(double count) {
        return new BigDecimal(count).setScale(1, RoundingMode.HALF_EVEN).toPlainString();
    }

    public List<Behavior> behaviors(UUID patient, int days) {
        OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC);
        return jdbc.query("""
                SELECT id, kind, count, note, occurred_at
                FROM fear_behavior_logs
                WHERE user_id = ? AND occurred_at BETWEEN ? AND ?
                ORDER BY occurred_at DESC, id DESC
                LIMIT 200
                """, (row, index) -> new Behavior(row.getObject("id", UUID.class), row.getString("kind"),
                row.getInt("count"), row.getString("note"), row.getObject("occurred_at", OffsetDateTime.class)),
                patient, end.minusDays(days), end);
    }

    public List<Belief> beliefs(UUID patient, int days) {
        OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC);
        return jdbc.query("""
                SELECT id, belief_code, quote, occurrence, detected_at
                FROM hypoglycemia_belief_events
                WHERE user_id = ? AND detected_at BETWEEN ? AND ?
                ORDER BY detected_at DESC, id DESC
                LIMIT 200
                """, (row, index) -> new Belief(row.getObject("id", UUID.class), row.getString("belief_code"),
                row.getString("quote"), row.getString("occurrence"), row.getObject("detected_at", OffsetDateTime.class)),
                patient, end.minusDays(days), end);
    }

    public void deleteBehavior(UUID patient, UUID id) {
        requireDeleted(jdbc.update("DELETE FROM fear_behavior_logs WHERE user_id = ? AND id = ?", patient, id));
    }

    public void deleteBelief(UUID patient, UUID id) {
        requireDeleted(jdbc.update("DELETE FROM hypoglycemia_belief_events WHERE user_id = ? AND id = ?", patient, id));
    }

    private static void requireDeleted(int affectedRows) {
        if (affectedRows == 0) {
            throw new BusinessError(HttpStatus.NOT_FOUND, "没有这条记录");
        }
    }

    public record Behavior(UUID id, String kind, int count, String note, OffsetDateTime occurredAt) {}
    public record Belief(UUID id, String beliefCode, String quote, String occurrence, OffsetDateTime detectedAt) {}
    public record Behaviors(List<Behavior> records) {}
    public record Beliefs(List<Belief> records) {}
    private record Comparison(String kind, String note) {}
    public record BeliefSummary(String beliefCode, long mentions, long reframes, long denials,
                                String latestQuote, OffsetDateTime latestDetectedAt) {}
    public record FearSummary(OffsetDateTime windowStart, OffsetDateTime windowEnd, Map<String, Long> behaviorCounts,
                              long behaviorTotal, double monitoringWeekly, double avoidanceWeekly,
                              List<BeliefSummary> beliefs, Assessment assessment,
                              String discrepancy, String discrepancyNote) {}
}
