package com.antang.api.business;

import com.antang.api.security.InternalToken;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "antang.business.enabled", havingValue = "true")
public class WearableDashboardController {
    private final InternalToken internalToken;
    private final WearableDashboardService dashboard;

    public WearableDashboardController(InternalToken internalToken, WearableDashboardService dashboard) {
        this.internalToken = internalToken;
        this.dashboard = dashboard;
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
}
