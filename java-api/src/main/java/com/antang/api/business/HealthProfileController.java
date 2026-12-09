package com.antang.api.business;

import com.antang.api.business.WearableDashboardService.HeartRatePoint;
import com.antang.api.business.WearableDashboardService.LatestObservation;
import com.antang.api.security.InternalToken;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "antang.business.enabled", havingValue = "true")
public class HealthProfileController {
    private final InternalToken internalToken;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final WearableDashboardService wearable;
    private final ProfileCardDecisions decisions;

    public HealthProfileController(InternalToken internalToken, JdbcTemplate jdbc, ObjectMapper json,
                                   WearableDashboardService wearable, ProfileCardDecisions decisions) {
        this.internalToken = internalToken;
        this.jdbc = jdbc;
        this.json = json;
        this.wearable = wearable;
        this.decisions = decisions;
    }

    @GetMapping("/internal/business/health-profile")
    @Transactional(readOnly = true)
    public Profile read(@RequestHeader("X-Internal-Token") String token,
                        @RequestHeader("X-Actor-Id") UUID patient,
                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime end) {
        internalToken.require(token);
        PersonalProfile personal = jdbc.queryForObject("""
                SELECT sex, age_years, age_as_of_date, height_cm, weight_kg, resident_area, schedule_type,
                       occupation, revision, field_revisions, updated_at
                FROM personal_profiles WHERE user_id = ?
                """, (row, index) -> new PersonalProfile(row.getString("sex"), row.getObject("age_years", Integer.class),
                row.getObject("age_as_of_date", LocalDate.class), row.getBigDecimal("height_cm"),
                row.getBigDecimal("weight_kg"), row.getString("resident_area"), row.getString("schedule_type"),
                row.getString("occupation"), row.getInt("revision"), readJson(row.getString("field_revisions")),
                row.getObject("updated_at", OffsetDateTime.class)), patient);
        List<HealthFact> facts = jdbc.query("""
                SELECT id, fact_type, statement, assertion, temporal_status, effective_start, effective_end,
                       revision, created_at, updated_at
                FROM health_facts WHERE user_id = ? AND status = 'active'
                ORDER BY created_at, id
                """, (row, index) -> new HealthFact(row.getObject("id", UUID.class), row.getString("fact_type"),
                row.getString("statement"), row.getString("assertion"), row.getString("temporal_status"),
                row.getObject("effective_start", LocalDate.class), row.getObject("effective_end", LocalDate.class),
                row.getInt("revision"), row.getObject("created_at", OffsetDateTime.class),
                row.getObject("updated_at", OffsetDateTime.class)), patient);
        var devices = wearable.profileObservations(patient, end);
        return new Profile(personal, facts, devices.wearableLatest(), devices.heartRateTrend());
    }

    @GetMapping("/internal/business/health-profile/cards")
    public Cards cards(@RequestHeader("X-Internal-Token") String token, @RequestHeader("X-Actor-Id") UUID patient,
                       @RequestParam(defaultValue = "50") @Min(1) @Max(50) int limit) {
        internalToken.require(token);
        List<Card> pending = jdbc.query("""
                SELECT id, mode, target_type, field_name, operation, question,
                       proposed_value, clarification_reason, created_at
                FROM health_profile_changes
                WHERE user_id = ? AND status = 'pending'
                ORDER BY created_at, id
                LIMIT ?
                """, this::card, patient, limit);
        return new Cards(pending);
    }

    @PostMapping("/internal/business/health-profile/cards/{cardId}/reject")
    public ProfileCardDecisions.Decision rejectCard(
            @RequestHeader("X-Internal-Token") String token, @RequestHeader("X-Actor-Id") UUID patient,
            @PathVariable UUID cardId, @Valid @RequestBody CardAction request) {
        internalToken.require(token);
        return decisions.reject(patient, cardId, request.clientActionId());
    }

    @PostMapping("/internal/business/health-profile/cards/{cardId}/accept")
    public ProfileCardDecisions.Decision confirmCard(
            @RequestHeader("X-Internal-Token") String token, @RequestHeader("X-Actor-Id") UUID patient,
            @PathVariable UUID cardId, @Valid @RequestBody CardAction request) {
        internalToken.require(token);
        return decisions.confirm(patient, cardId, request.clientActionId());
    }

    @PostMapping("/internal/business/health-profile/cards/{cardId}/{unit:kg|jin}")
    public ProfileCardDecisions.Decision chooseWeightUnit(
            @RequestHeader("X-Internal-Token") String token, @RequestHeader("X-Actor-Id") UUID patient,
            @PathVariable UUID cardId, @PathVariable String unit, @Valid @RequestBody CardAction request) {
        internalToken.require(token);
        return decisions.chooseWeightUnit(patient, cardId, request.clientActionId(), unit);
    }

    @PostMapping("/internal/business/health-profile/cards/{cardId}/custom-fact")
    public ProfileCardDecisions.Decision answerHealthFact(
            @RequestHeader("X-Internal-Token") String token, @RequestHeader("X-Actor-Id") UUID patient,
            @PathVariable UUID cardId, @Valid @RequestBody FactCardAction request) {
        internalToken.require(token);
        return decisions.answerHealthFact(patient, cardId, request.clientActionId(), request.customAnswer());
    }

    private Card card(ResultSet row, int index) throws SQLException {
        String question = row.getString("question");
        if (question == null) {
            throw new DataRetrievalFailureException("Pending profile change has no question");
        }
        String mode = row.getString("mode");
        String target = row.getString("target_type");
        String field = row.getString("field_name");
        String operation = row.getString("operation");
        JsonNode proposed = readJson(row.getString("proposed_value"));
        JsonNode sourceValue = proposed == null ? null : proposed.get("source_value");
        List<Option> options = new ArrayList<>();
        if ("confirmation".equals(mode)) {
            options.add(new Option("accept", "是，确认写入", null));
        } else if ("personal_profile".equals(target) && "weight_kg".equals(field)
                && "missing_unit".equals(row.getString("clarification_reason"))
                && sourceValue != null && !sourceValue.isNull()) {
            options.add(new Option("kg", sourceValue.asText() + " 公斤",
                    Map.of("value", sourceValue, "unit", "kg")));
            options.add(new Option("jin", sourceValue.asText() + " 斤",
                    Map.of("value", sourceValue, "unit", "jin")));
        }
        options.add(new Option("reject", "暂不写入", null));
        boolean custom = !"clear".equals(operation) && !"retract".equals(operation);
        return new Card(row.getObject("id", UUID.class), mode, target, field, operation, question,
                proposed, options, custom, custom ? placeholder(target, field) : null,
                row.getObject("created_at", OffsetDateTime.class));
    }

    private static String placeholder(String target, String field) {
        if (!"personal_profile".equals(target)) {
            return "请补充这条健康情况";
        }
        return switch (field) {
            case "age_years" -> "例如：25 岁";
            case "height_cm" -> "例如：1.68 米";
            case "weight_kg" -> "例如：65 公斤";
            default -> "请输入正确内容";
        };
    }

    private JsonNode readJson(String value) {
        if (value == null) {
            return null;
        }
        try {
            return json.readTree(value);
        } catch (JsonProcessingException error) {
            throw new DataRetrievalFailureException("Invalid health profile JSON");
        }
    }

    public record Profile(PersonalProfile personalProfile, List<HealthFact> healthFacts,
                          List<LatestObservation> wearableLatest, List<HeartRatePoint> heartRateTrend) {}
    public record PersonalProfile(String sex, Integer ageYears, LocalDate ageAsOfDate, BigDecimal heightCm,
                                  BigDecimal weightKg, String residentArea, String scheduleType, String occupation,
                                  int revision, JsonNode fieldRevisions, OffsetDateTime updatedAt) {}
    public record HealthFact(UUID id, String factType, String statement, String assertion, String temporalStatus,
                             LocalDate effectiveStart, LocalDate effectiveEnd, int revision,
                             OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
    public record Cards(List<Card> cards) {}
    public record Card(UUID id, String kind, String targetType, String fieldName, String operation, String question,
                       JsonNode proposedValue, List<Option> options, boolean allowCustomInput,
                       String customInputPlaceholder, OffsetDateTime createdAt) {}
    public record Option(String id, String label, Map<String, Object> value) {}
    public record CardAction(@NotNull UUID clientActionId) {}
    public record FactCardAction(@NotNull UUID clientActionId,
                                 @NotNull @Valid ProfileCardDecisions.FactAnswer customAnswer) {}
}
