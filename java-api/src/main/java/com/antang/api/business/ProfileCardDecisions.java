package com.antang.api.business;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProfileCardDecisions {
    private static final String ACCEPT = "accept";
    private static final String REJECT = "reject";
    private static final String CUSTOM = "custom";
    private static final String CONFLICTED = "conflicted";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ProfileCardDecisions(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public Decision reject(UUID patient, UUID cardId, UUID actionId) {
        return decide(patient, cardId, actionId, REJECT, null);
    }

    @Transactional
    public Decision confirm(UUID patient, UUID cardId, UUID actionId) {
        return decide(patient, cardId, actionId, ACCEPT, null);
    }

    @Transactional
    public Decision chooseWeightUnit(UUID patient, UUID cardId, UUID actionId, String unit) {
        return decide(patient, cardId, actionId, unit, null);
    }

    @Transactional
    public Decision answerHealthFact(UUID patient, UUID cardId, UUID actionId, FactAnswer answer) {
        String statement = answer.statement();
        if (statement.codePointCount(0, statement.length()) > 2000) {
            throw invalidAnswer();
        }
        var custom = json.createObjectNode().put("assertion", answer.assertion()).put("statement", statement)
                .put("temporal_status", answer.temporalStatus());
        return decide(patient, cardId, actionId, CUSTOM, custom);
    }

    private Decision decide(UUID patient, UUID cardId, UUID actionId, String decision, ObjectNode custom) {
        // Use the same lock order for card decisions and manual profile changes.
        List<String> profiles = jdbc.queryForList(
                "SELECT field_revisions FROM personal_profiles WHERE user_id = ? FOR UPDATE", String.class, patient);
        if (profiles.isEmpty()) {
            throw new DataRetrievalFailureException("Personal profile row is missing");
        }
        String hash = actionHash(cardId, decision, custom);
        var previousAction = saved("""
                SELECT id, status, mode, decision, client_action_hash, target_type, target_id,
                       field_name, operation, expected_revision, proposed_value, clarification_reason
                FROM health_profile_changes WHERE user_id = ? AND decision_client_action_id = ?
                """, patient, actionId);
        if (previousAction != null) {
            return new Decision(cardId, previousAction.id().equals(cardId) && previousAction.matches(decision, hash)
                    ? previousAction.status() : CONFLICTED);
        }
        var card = saved("""
                SELECT id, status, mode, decision, client_action_hash, target_type, target_id,
                       field_name, operation, expected_revision, proposed_value, clarification_reason
                FROM health_profile_changes WHERE user_id = ? AND id = ? FOR UPDATE
                """, patient, cardId);
        if (card == null) {
            throw new BusinessError(HttpStatus.NOT_FOUND, "档案卡片不存在");
        }
        if (!"pending".equals(card.status())) {
            return new Decision(cardId, decision.equals(card.decision()) && card.matches(decision, hash)
                    ? card.status() : CONFLICTED);
        }
        if ("direct".equals(card.mode())) {
            throw new DataRetrievalFailureException("Direct profile change cannot be pending");
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (REJECT.equals(decision)) {
            save(patient, cardId, actionId, hash, decision, "rejected", "null", now, null);
            return new Decision(cardId, "rejected");
        }
        if (CUSTOM.equals(decision)) {
            return applyFactAnswer(patient, card, actionId, hash, custom, now);
        }
        if (!ACCEPT.equals(decision)) {
            return applyWeightChoice(patient, card, actionId, decision, hash, storedJson(profiles.get(0)), now);
        }
        if (!"confirmation".equals(card.mode()) || card.proposedValue() == null) {
            throw invalidAnswer();
        }
        JsonNode proposed = storedJson(card.proposedValue());
        if (!proposed.isObject()) {
            throw invalidAnswer();
        }
        Applied applied = "personal_profile".equals(card.targetType())
                ? applyPersonal(patient, card, proposed, storedJson(profiles.get(0)), now)
                : applyFact(patient, card, proposed, now);
        String status = applied == null ? CONFLICTED : "applied";
        save(patient, cardId, actionId, hash, decision, status, card.proposedValue(), now, applied);
        if (applied != null) {
            supersede(patient, card, applied.targetId(), now);
        }
        return new Decision(cardId, status);
    }

    private Decision applyFactAnswer(UUID patient, SavedDecision card, UUID actionId, String hash,
                                     ObjectNode custom, OffsetDateTime now) {
        boolean add = "add".equals(card.operation()) && card.targetId() == null;
        boolean update = "update".equals(card.operation()) && card.targetId() != null;
        if (!"health_fact".equals(card.targetType()) || (!add && !update)) {
            throw invalidAnswer();
        }
        var proposal = custom.deepCopy().put("fact_type", card.fieldName())
                .putNull("effective_start").putNull("effective_end");
        Applied applied = applyFact(patient, card, proposal, now);
        String status = applied == null ? CONFLICTED : "applied";
        save(patient, card.id(), actionId, hash, CUSTOM, status,
                (applied == null ? custom : proposal).toString(), now, applied);
        if (applied != null) {
            supersede(patient, card, applied.targetId(), now);
        }
        return new Decision(card.id(), status);
    }

    private Decision applyWeightChoice(UUID patient, SavedDecision card, UUID actionId, String unit, String hash,
                                       JsonNode revisions, OffsetDateTime now) {
        if (!"clarification".equals(card.mode()) || !"personal_profile".equals(card.targetType())
                || !"weight_kg".equals(card.fieldName()) || !"set".equals(card.operation())
                || !"missing_unit".equals(card.clarificationReason()) || card.proposedValue() == null) {
            throw invalidAnswer();
        }
        JsonNode source = storedJson(card.proposedValue()).path("source_value");
        if (source.isNull() || source.isMissingNode()) {
            throw invalidAnswer();
        }
        int revision = revisions.path("weight_kg").asInt(0);
        if (!Objects.equals(revision, card.expectedRevision())) {
            var selection = json.createObjectNode().put("unit", unit);
            selection.set("value", source);
            save(patient, card.id(), actionId, hash, unit, CONFLICTED, selection.toString(), now, null);
            return new Decision(card.id(), CONFLICTED);
        }
        BigDecimal original;
        try {
            original = new BigDecimal(source.asText().strip().replace("_", ""));
        } catch (NumberFormatException error) {
            throw invalidAnswer();
        }
        boolean jin = "jin".equals(unit);
        BigDecimal minimum = new BigDecimal(jin ? "0.01" : "0.005");
        BigDecimal maximum = new BigDecimal(jin ? "19999.98" : "9999.99");
        if (original.compareTo(minimum) < 0 || original.compareTo(maximum) > 0) {
            throw invalidAnswer();
        }
        BigDecimal kilograms = jin ? original.multiply(new BigDecimal("0.5")) : original;
        BigDecimal normalized = kilograms.setScale(2, RoundingMode.HALF_UP);
        int nextRevision = revision + 1;
        writePersonal(patient, "weight_kg", normalized, nextRevision, now);
        var answer = json.createObjectNode().put("value", normalized.toPlainString())
                .put("canonical_unit", "kg").put("source_value", original.toString()).put("source_unit", unit);
        save(patient, card.id(), actionId, hash, unit, "applied", answer.toString(), now,
                new Applied(null, nextRevision));
        supersede(patient, card, null, now);
        return new Decision(card.id(), "applied");
    }

    private static BusinessError invalidAnswer() {
        return new BusinessError(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_profile_card_answer");
    }

    private Applied applyPersonal(UUID patient, SavedDecision card, JsonNode proposed, JsonNode revisions,
                                  OffsetDateTime now) {
        String field = switch (card.fieldName()) {
            case "sex", "age_years", "height_cm", "weight_kg", "resident_area", "schedule_type", "occupation" ->
                    card.fieldName();
            default -> throw new DataRetrievalFailureException("Unknown personal profile field");
        };
        int revision = revisions.path(field).asInt(0);
        if (!Objects.equals(revision, card.expectedRevision())) {
            return null;
        }
        JsonNode raw = proposed.path("value");
        Object value = null;
        if (!raw.isMissingNode() && !raw.isNull()) {
            value = switch (field) {
                case "age_years" -> {
                    if (!raw.isIntegralNumber() || !raw.canConvertToInt()) {
                        throw new DataRetrievalFailureException("Invalid stored age");
                    }
                    yield raw.intValue();
                }
                case "height_cm", "weight_kg" -> {
                    if (!raw.isNumber() && !raw.isTextual()) {
                        throw new DataRetrievalFailureException("Invalid stored measurement");
                    }
                    yield new BigDecimal(raw.asText());
                }
                default -> {
                    if (!raw.isTextual()) {
                        throw new DataRetrievalFailureException("Invalid stored profile text");
                    }
                    yield raw.textValue();
                }
            };
        }
        int nextRevision = revision + 1;
        writePersonal(patient, field, value, nextRevision, now);
        return new Applied(null, nextRevision);
    }

    private void writePersonal(UUID patient, String field, Object value, int nextRevision, OffsetDateTime now) {
        // Callers pass only an allowlisted profile column.
        jdbc.update("UPDATE personal_profiles SET " + field + " = ?, field_revisions = "
                        + "jsonb_set(field_revisions, ARRAY[CAST(? AS text)], to_jsonb(CAST(? AS integer))), "
                        + "revision = revision + 1, updated_at = ? WHERE user_id = ?",
                value, field, nextRevision, now, patient);
        if ("age_years".equals(field)) {
            jdbc.update("UPDATE personal_profiles SET age_as_of_date = ? WHERE user_id = ?",
                    value == null ? null : now.toLocalDate(), patient);
        }
    }

    private Applied applyFact(UUID patient, SavedDecision card, JsonNode proposed, OffsetDateTime now) {
        UUID target = card.targetId();
        int revision = 0;
        if (target != null) {
            List<Integer> active = jdbc.queryForList("""
                    SELECT revision FROM health_facts
                    WHERE user_id = ? AND id = ? AND status = 'active' FOR UPDATE
                    """, Integer.class, patient, target);
            if (active.isEmpty() || !Objects.equals(active.get(0), card.expectedRevision())) {
                return null;
            }
            revision = active.get(0);
        }
        if ("retract".equals(card.operation())) {
            requireFactTarget(target);
            jdbc.update("""
                    UPDATE health_facts SET status = 'retracted', retracted_at = ?, updated_at = ?,
                        revision = revision + 1 WHERE id = ? AND user_id = ?
                    """, now, now, target, patient);
            return new Applied(target, revision + 1);
        }
        String statement = factText(proposed, "statement");
        String assertion = factText(proposed, "assertion");
        String temporalStatus = factText(proposed, "temporal_status");
        LocalDate start = optionalDate(proposed, "effective_start");
        LocalDate end = optionalDate(proposed, "effective_end");
        if ("add".equals(card.operation())) {
            UUID id = jdbc.queryForObject("""
                    INSERT INTO health_facts (user_id, fact_type, statement, assertion, temporal_status,
                                              effective_start, effective_end, status, revision, updated_at)
                    VALUES (?, CAST(? AS health_fact_type), ?, CAST(? AS health_fact_assertion),
                            CAST(? AS health_fact_temporal_status), ?, ?, 'active', 1, ?)
                    RETURNING id
                    """, UUID.class, patient, factText(proposed, "fact_type"), statement, assertion,
                    temporalStatus, start, end, now);
            return new Applied(id, 1);
        }
        requireFactTarget(target);
        jdbc.update("""
                UPDATE health_facts SET statement = ?, assertion = CAST(? AS health_fact_assertion),
                    temporal_status = CAST(? AS health_fact_temporal_status), effective_start = ?, effective_end = ?,
                    revision = revision + 1, updated_at = ? WHERE id = ? AND user_id = ?
                """, statement, assertion, temporalStatus, start, end, now, target, patient);
        return new Applied(target, revision + 1);
    }

    private void save(UUID patient, UUID cardId, UUID actionId, String hash, String decision,
                      String status, String answer, OffsetDateTime now, Applied applied) {
        jdbc.update("""
                UPDATE health_profile_changes
                SET status = CAST(? AS profile_change_status), decision = ?, decision_client_action_id = ?,
                    client_action_hash = ?, answer_value = CAST(? AS jsonb), resolved_by_user_id = ?,
                    resolved_at = ?, applied_at = ?, result_revision = COALESCE(?, result_revision),
                    target_id = COALESCE(?, target_id)
                WHERE user_id = ? AND id = ?
                """, status, decision, actionId, hash, answer, patient, now, applied == null ? null : now,
                applied == null ? null : applied.revision(), applied == null ? null : applied.targetId(), patient, cardId);
    }

    private void supersede(UUID patient, SavedDecision card, UUID target, OffsetDateTime now) {
        jdbc.update("""
                UPDATE health_profile_changes SET status = 'superseded', resolved_at = ?, resolved_by_user_id = ?
                WHERE user_id = ? AND id <> ? AND status = 'pending'
                    AND target_type = CAST(? AS profile_target_type) AND field_name = ?
                    AND (target_type = 'personal_profile' OR target_id = ?)
                """, now, patient, patient, card.id(), card.targetType(), card.fieldName(), target);
    }

    private JsonNode storedJson(String payload) {
        try {
            return json.readTree(payload);
        } catch (JsonProcessingException error) {
            throw new DataRetrievalFailureException("Invalid stored profile card data");
        }
    }

    private static String factText(JsonNode proposed, String key) {
        JsonNode value = proposed.path(key);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new DataRetrievalFailureException("Invalid stored health fact");
        }
        return value.textValue();
    }

    private static LocalDate optionalDate(JsonNode proposed, String key) {
        JsonNode value = proposed.path(key);
        return value.isNull() || value.isMissingNode() ? null : LocalDate.parse(factText(proposed, key));
    }

    private static void requireFactTarget(UUID target) {
        if (target == null) {
            throw new DataRetrievalFailureException("Stored health fact target is missing");
        }
    }

    private SavedDecision saved(String query, UUID patient, UUID id) {
        List<SavedDecision> rows = jdbc.query(query, (row, index) -> new SavedDecision(
                row.getObject("id", UUID.class), row.getString("status"), row.getString("mode"),
                row.getString("decision"), row.getString("client_action_hash"), row.getString("target_type"),
                row.getObject("target_id", UUID.class), row.getString("field_name"), row.getString("operation"),
                row.getObject("expected_revision", Integer.class), row.getString("proposed_value"),
                row.getString("clarification_reason")), patient, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String actionHash(UUID cardId, String decision, ObjectNode custom) {
        // Match the compact, sorted JSON used by previously saved decisions.
        var payload = json.createObjectNode().put("card_id", cardId.toString());
        payload.set("custom", custom);
        payload.put("kind", "card").put("option", custom == null ? decision : null);
        try {
            String encoded = json.writer().without(JsonWriteFeature.WRITE_HEX_UPPER_CASE.mappedFeature())
                    .writeValueAsString(payload);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(encoded.getBytes(StandardCharsets.UTF_8)));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not encode the card decision", error);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private record SavedDecision(UUID id, String status, String mode, String decision, String actionHash,
                                 String targetType, UUID targetId, String fieldName, String operation,
                                 Integer expectedRevision, String proposedValue, String clarificationReason) {
        boolean matches(String expectedDecision, String hash) {
            return actionHash == null ? expectedDecision.equals(decision) : actionHash.equals(hash);
        }
    }

    private record Applied(UUID targetId, int revision) {}
    public record Decision(UUID cardId, String status) {}
    public record FactAnswer(@NotBlank String statement,
                             @NotNull @Pattern(regexp = "present|absent") String assertion,
                             @NotNull @Pattern(regexp = "current|past|unknown") String temporalStatus) {}
}
