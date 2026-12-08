package com.antang.api.business;

import com.antang.api.security.InternalToken;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/business")
@ConditionalOnProperty(name = "antang.business.enabled", havingValue = "true")
public class BehaviorRecordsController {
    private final InternalToken internalToken;
    private final BehaviorRecords records;

    public BehaviorRecordsController(InternalToken internalToken, BehaviorRecords records) {
        this.internalToken = internalToken;
        this.records = records;
    }

    @GetMapping("/fear-summary")
    public BehaviorRecords.FearSummary summary(@RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient, @RequestParam @Min(7) @Max(90) int days) {
        internalToken.require(token);
        return records.summary(patient, days);
    }

    @GetMapping("/fear-behavior")
    public BehaviorRecords.Behaviors behaviors(@RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient, @RequestParam @Min(1) @Max(90) int days) {
        internalToken.require(token);
        return new BehaviorRecords.Behaviors(records.behaviors(patient, days));
    }

    @GetMapping("/belief-events")
    public BehaviorRecords.Beliefs beliefs(@RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient, @RequestParam @Min(1) @Max(365) int days) {
        internalToken.require(token);
        return new BehaviorRecords.Beliefs(records.beliefs(patient, days));
    }

    @DeleteMapping("/fear-behavior/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteBehavior(@RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient, @PathVariable UUID id) {
        internalToken.require(token);
        records.deleteBehavior(patient, id);
    }

    @DeleteMapping("/belief-events/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteBelief(@RequestHeader("X-Internal-Token") String token,
            @RequestHeader("X-Actor-Id") UUID patient, @PathVariable UUID id) {
        internalToken.require(token);
        records.deleteBelief(patient, id);
    }
}
