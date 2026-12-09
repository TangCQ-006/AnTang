package com.antang.api.business;

import com.antang.api.security.InternalToken;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "antang.business.enabled", havingValue = "true")
public class WearableRecordIdsController {
    private final InternalToken internalToken;
    private final JdbcTemplate jdbc;

    public WearableRecordIdsController(InternalToken internalToken, JdbcTemplate jdbc) {
        this.internalToken = internalToken;
        this.jdbc = jdbc;
    }

    @GetMapping("/internal/business/wearable-health-connect-ids")
    public Page list(@RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient,
            @RequestParam("record_type") String recordType,
            @RequestParam(required = false) @Size(min = 1, max = 255) String after,
            @RequestParam @Min(1) @Max(1000) int limit) {
        internalToken.require(token);
        List<String> ids = jdbc.queryForList("""
                SELECT external_record_id
                FROM wearable_observations
                WHERE user_id = ? AND provider = 'health_connect'
                  AND source_package = 'com.huami.watch.hmwatchmanager'
                  AND record_type = CAST(? AS wearable_record_type) AND deleted_at IS NULL
                  AND (CAST(? AS varchar) IS NULL OR external_record_id > ?)
                ORDER BY external_record_id
                LIMIT ?
                """, String.class, patient, recordType, after, after, limit + 1);
        if (ids.size() > limit) {
            return new Page(ids.subList(0, limit), ids.get(limit - 1));
        }
        return new Page(ids, null);
    }

    public record Page(List<String> ids, String nextAfter) {}
}
