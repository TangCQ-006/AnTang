package com.antang.glucose;

import com.antang.account.Accounts;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/glucose-readings")
public class GlucoseController {
    private final Accounts accounts;
    private final GlucoseReadings readings;

    public GlucoseController(Accounts accounts, GlucoseReadings readings) {
        this.accounts = accounts;
        this.readings = readings;
    }

    @PostMapping
    public ResponseEntity<GlucoseReadings.Reading> create(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            @Valid @RequestBody NewReading input) {
        UUID account = accounts.require(authorization);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(readings.create(account, input.valueMgDl(), input.measuredAt(), input.note()));
    }

    @GetMapping
    public ResponseEntity<List<GlucoseReadings.Reading>> list(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            @RequestParam(defaultValue = "14") @Min(1) @Max(90) int days) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(readings.list(accounts.require(authorization), days));
    }

    @GetMapping("/summary")
    public ResponseEntity<GlucoseReadings.Summary> summary(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            @RequestParam(defaultValue = "7") @Min(1) @Max(90) int days) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(readings.summary(accounts.require(authorization), days));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            @PathVariable UUID id) {
        readings.delete(accounts.require(authorization), id);
    }

    public record NewReading(@NotNull @Min(1) @Max(1000) Integer valueMgDl,
                             @NotNull OffsetDateTime measuredAt, @Size(max = 200) String note) {}
}
