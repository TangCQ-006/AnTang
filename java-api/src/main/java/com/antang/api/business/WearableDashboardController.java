package com.antang.api.business;

import com.antang.api.security.InternalToken;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "antang.business.enabled", havingValue = "true")
public class WearableDashboardController {
    private final InternalToken internalToken;
    private final WearableDashboardService dashboard;
    private final WearableDailySummaryService dailySummary;

    public WearableDashboardController(InternalToken internalToken, WearableDashboardService dashboard,
                                       WearableDailySummaryService dailySummary) {
        this.internalToken = internalToken;
        this.dashboard = dashboard;
        this.dailySummary = dailySummary;
    }

    @GetMapping("/internal/business/wearable-dashboard")
    public WearableDashboardService.Dashboard read(
            @RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime start,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime end) {
        internalToken.require(token);
        return dashboard.read(patient, start, end);
    }

    @GetMapping("/internal/business/wearable-profile")
    public WearableDashboardService.ProfileObservations profile(
            @RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime end) {
        internalToken.require(token);
        return dashboard.profileObservations(patient, end);
    }

    @PostMapping("/internal/business/wearable-daily-summary")
    public WearableDailySummaryService.DailySummaries daily(
            @RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient,
            @Valid @RequestBody DailyQuery query) {
        internalToken.require(token);
        Duration range = Duration.between(query.start(), query.end());
        if (range.isZero() || range.isNegative() || range.compareTo(Duration.ofDays(31)) > 0) {
            throw new BusinessError(HttpStatus.UNPROCESSABLE_ENTITY, "wearable query range must be within 31 days");
        }
        return dailySummary.read(patient, query.recordTypes(), query.start(), query.end());
    }

    public record DailyQuery(
            @NotEmpty @Size(max = 10) List<@NotNull @Pattern(regexp = "steps|exercise|distance|elevation_gained|"
                    + "weight|respiratory_rate|resting_heart_rate|heart_rate|sleep|oxygen_saturation") String> recordTypes,
            @NotNull OffsetDateTime start,
            @NotNull OffsetDateTime end) {}
}
