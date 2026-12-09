package com.antang.api.business;

import com.antang.api.security.InternalToken;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/business/wearable-observations")
@ConditionalOnProperty(name = "antang.business.enabled", havingValue = "true")
public class WearableObservationsController {
    private static final String TYPES = "steps|exercise|distance|elevation_gained|weight|respiratory_rate|"
            + "resting_heart_rate|heart_rate|sleep|oxygen_saturation";
    private static final String COLUMNS = """
            id, record_type, start_time, end_time, start_zone_offset_seconds, end_zone_offset_seconds,
            data, source_package, source_last_modified_at
            """;
    private static final String ACTIVE_OBSERVATIONS = """
            FROM wearable_observations
            WHERE user_id = ? AND provider = 'health_connect' AND deleted_at IS NULL
            """;
    private final InternalToken internalToken;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public WearableObservationsController(InternalToken internalToken, JdbcTemplate jdbc, ObjectMapper json) {
        this.internalToken = internalToken;
        this.jdbc = jdbc;
        this.json = json;
    }

    @PostMapping("/latest")
    public Observations latest(@RequestHeader("X-Internal-Token") String token,
                               @RequestHeader("X-Actor-Id") UUID patient,
                               @Valid @RequestBody LatestQuery query) {
        internalToken.require(token);
        String types = query.recordTypes() == null ? null : String.join(",", query.recordTypes());
        return new Observations(jdbc.query("SELECT DISTINCT ON (record_type) " + COLUMNS + ACTIVE_OBSERVATIONS + """
                AND (CAST(? AS text) IS NULL
                     OR record_type = ANY(CAST(string_to_array(?, ',') AS wearable_record_type[])))
                ORDER BY record_type, end_time DESC, id DESC
                """, this::observation, patient, types, types));
    }

    @PostMapping("/range")
    public Observations range(@RequestHeader("X-Internal-Token") String token,
                              @RequestHeader("X-Actor-Id") UUID patient,
                              @Valid @RequestBody RangeQuery query) {
        internalToken.require(token);
        Duration duration = Duration.between(query.start(), query.end());
        if (duration.isNegative() || duration.isZero() || duration.compareTo(Duration.ofDays(31)) > 0) {
            throw new BusinessError(HttpStatus.UNPROCESSABLE_ENTITY, "wearable query range must be within 31 days");
        }
        return new Observations(jdbc.query("SELECT " + COLUMNS + ACTIVE_OBSERVATIONS + """
                AND record_type = ANY(CAST(string_to_array(?, ',') AS wearable_record_type[]))
                AND end_time >= ? AND start_time <= ?
                AND (CAST(? AS text) IS NULL OR source_package = ?)
                ORDER BY start_time DESC, id DESC
                LIMIT ?
                """, this::observation, patient, String.join(",", query.recordTypes()), query.start(),
                query.end(), query.sourcePackage(), query.sourcePackage(), query.limit()));
    }

    @GetMapping("/{id}")
    public Detail detail(@RequestHeader("X-Internal-Token") String token,
                         @RequestHeader("X-Actor-Id") UUID patient, @PathVariable UUID id) {
        internalToken.require(token);
        List<Observation> rows = jdbc.query("SELECT " + COLUMNS + ACTIVE_OBSERVATIONS + "AND id = ?",
                this::observation, patient, id);
        return new Detail(rows.isEmpty() ? null : rows.get(0));
    }

    private Observation observation(ResultSet row, int index) throws SQLException {
        try {
            return new Observation(row.getObject("id", UUID.class), row.getString("record_type"),
                    row.getObject("start_time", OffsetDateTime.class), row.getObject("end_time", OffsetDateTime.class),
                    row.getObject("start_zone_offset_seconds", Integer.class),
                    row.getObject("end_zone_offset_seconds", Integer.class), json.readTree(row.getString("data")),
                    row.getString("source_package"), row.getObject("source_last_modified_at", OffsetDateTime.class));
        } catch (JsonProcessingException error) {
            throw new DataRetrievalFailureException("Invalid wearable observation JSON");
        }
    }

    public record LatestQuery(@Size(max = 10) List<@NotNull @Pattern(regexp = TYPES) String> recordTypes) {}
    public record RangeQuery(
            @NotEmpty @Size(max = 10) List<@NotNull @Pattern(regexp = TYPES) String> recordTypes,
            @NotNull OffsetDateTime start, @NotNull OffsetDateTime end,
            @Size(max = 255) String sourcePackage, @Min(1) @Max(5000) int limit) {}
    public record Observations(List<Observation> observations) {}
    public record Detail(Observation observation) {}
    public record Observation(UUID id, String recordType, OffsetDateTime startTime, OffsetDateTime endTime,
                              Integer startZoneOffsetSeconds, Integer endZoneOffsetSeconds, JsonNode data,
                              String sourcePackage, OffsetDateTime sourceLastModifiedAt) {}
}
