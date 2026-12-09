package com.antang.api.business;

import com.antang.api.business.WearableDashboardService.HeartRatePoint;
import com.antang.api.business.WearableDashboardService.LatestObservation;
import com.antang.api.security.InternalToken;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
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

    public HealthProfileController(InternalToken internalToken, JdbcTemplate jdbc, ObjectMapper json,
                                   WearableDashboardService wearable) {
        this.internalToken = internalToken;
        this.jdbc = jdbc;
        this.json = json;
        this.wearable = wearable;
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
                row.getString("occupation"), row.getInt("revision"), revisions(row.getString("field_revisions")),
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

    private JsonNode revisions(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException error) {
            throw new DataRetrievalFailureException("Invalid health profile revisions");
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
}
