package com.antang.api.business;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProfileCardDecisions {
    private static final String REJECT = "reject";
    private static final String CONFLICTED = "conflicted";
    private final JdbcTemplate jdbc;

    public ProfileCardDecisions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Decision reject(UUID patient, UUID cardId, UUID actionId) {
        // Use the same lock order for card decisions and manual profile changes.
        if (jdbc.queryForList("SELECT user_id FROM personal_profiles WHERE user_id = ? FOR UPDATE",
                UUID.class, patient).isEmpty()) {
            throw new DataRetrievalFailureException("Personal profile row is missing");
        }
        String hash = rejectionHash(cardId);
        var previousAction = saved("""
                SELECT id, status, mode, decision, client_action_hash
                FROM health_profile_changes WHERE user_id = ? AND decision_client_action_id = ?
                """, patient, actionId);
        if (previousAction != null) {
            return new Decision(cardId, previousAction.id().equals(cardId) && previousAction.matches(hash)
                    ? previousAction.status() : CONFLICTED);
        }
        var card = saved("""
                SELECT id, status, mode, decision, client_action_hash
                FROM health_profile_changes WHERE user_id = ? AND id = ? FOR UPDATE
                """, patient, cardId);
        if (card == null) {
            throw new BusinessError(HttpStatus.NOT_FOUND, "档案卡片不存在");
        }
        if (!"pending".equals(card.status())) {
            return new Decision(cardId, REJECT.equals(card.decision()) && card.matches(hash)
                    ? card.status() : CONFLICTED);
        }
        if ("direct".equals(card.mode())) {
            throw new DataRetrievalFailureException("Direct profile change cannot be pending");
        }
        jdbc.update("""
                UPDATE health_profile_changes
                SET status = 'rejected', decision = 'reject', decision_client_action_id = ?, client_action_hash = ?,
                    answer_value = 'null'::jsonb, resolved_by_user_id = ?, resolved_at = ?
                WHERE user_id = ? AND id = ?
                """, actionId, hash, patient, OffsetDateTime.now(ZoneOffset.UTC), patient, cardId);
        return new Decision(cardId, "rejected");
    }

    private SavedDecision saved(String query, UUID patient, UUID id) {
        List<SavedDecision> rows = jdbc.query(query, (row, index) -> new SavedDecision(
                row.getObject("id", UUID.class), row.getString("status"), row.getString("mode"),
                row.getString("decision"), row.getString("client_action_hash")), patient, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String rejectionHash(UUID cardId) {
        // The payload is sorted and compact so existing client action records remain replayable.
        String payload = "{\"card_id\":\"" + cardId + "\",\"custom\":null,\"kind\":\"card\",\"option\":\"reject\"}";
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private record SavedDecision(UUID id, String status, String mode, String decision, String actionHash) {
        boolean matches(String hash) {
            return actionHash == null ? REJECT.equals(decision) : actionHash.equals(hash);
        }
    }

    public record Decision(UUID cardId, String status) {}
}
