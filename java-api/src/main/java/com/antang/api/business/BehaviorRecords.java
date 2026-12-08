package com.antang.api.business;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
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
}
