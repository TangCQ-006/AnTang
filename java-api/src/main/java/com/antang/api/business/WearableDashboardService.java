package com.antang.api.business;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class WearableDashboardService {
    private static final Set<String> ASLEEP = Set.of("light", "deep", "rem", "sleeping");
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public WearableDashboardService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Dashboard read(UUID patient, OffsetDateTime start, OffsetDateTime end) {
        Map<String, SourceSummary> sources = new LinkedHashMap<>();
        jdbc.query("""
                SELECT source_package, record_type, start_time, end_time,
                       start_zone_offset_seconds, data, device
                FROM wearable_observations
                WHERE user_id = ? AND provider = 'health_connect' AND deleted_at IS NULL
                  AND source_package IN ('com.huami.watch.hmwatchmanager', 'nodomain.freeyourgadget.gadgetbridge')
                  AND record_type IN ('steps', 'distance', 'heart_rate', 'oxygen_saturation', 'resting_heart_rate', 'sleep')
                  AND end_time BETWEEN ? AND ?
                ORDER BY start_time, id
                """, row -> {
                    String source = row.getString("source_package");
                    var summary = sources.computeIfAbsent(source, key -> new SourceSummary());
                    summary.add(row.getString("record_type"), row.getObject("start_time", OffsetDateTime.class),
                            row.getObject("end_time", OffsetDateTime.class), row.getInt("start_zone_offset_seconds"),
                            parse(row.getString("data")), parse(row.getString("device")), start, end);
                }, patient, start, end);
        List<Source> result = sources.entrySet().stream()
                .map(entry -> entry.getValue().build(entry.getKey()))
                .sorted(Comparator.comparing(source -> source.latestObservedAt().toInstant(),
                        Comparator.reverseOrder()))
                .toList();
        return new Dashboard(start, end, result);
    }

    public ProfileObservations profileObservations(UUID patient, OffsetDateTime end) {
        List<LatestObservation> latest = jdbc.query("""
                SELECT DISTINCT ON (record_type) record_type, end_time, data, source_package
                FROM wearable_observations
                WHERE user_id = ? AND provider = 'health_connect' AND deleted_at IS NULL
                ORDER BY record_type, end_time DESC, id DESC
                """, (row, index) -> new LatestObservation(row.getString("record_type"),
                row.getObject("end_time", OffsetDateTime.class), parse(row.getString("data")),
                row.getString("source_package")), patient);
        var heartRate = latest.stream().filter(row -> row.recordType().equals("heart_rate")).findFirst();
        List<HeartRatePoint> trend = heartRate.isPresent()
                ? profileHeartRate(patient, heartRate.get().sourcePackage(), end.minusHours(6), end)
                : List.of();
        return new ProfileObservations(latest, trend);
    }

    private List<HeartRatePoint> profileHeartRate(UUID patient, String source, OffsetDateTime start,
                                                  OffsetDateTime end) {
        Map<Instant, HeartRatePoint> points = new TreeMap<>();
        jdbc.query("""
                SELECT data FROM wearable_observations
                WHERE user_id = ? AND source_package = ? AND provider = 'health_connect'
                  AND record_type = 'heart_rate' AND deleted_at IS NULL
                  AND end_time >= ? AND start_time <= ?
                ORDER BY start_time DESC, id DESC
                LIMIT 5000
                """, row -> {
                    for (JsonNode sample : parse(row.getString("data")).required("samples")) {
                        var time = OffsetDateTime.parse(sample.required("time").asText());
                        if (!time.isBefore(start) && !time.isAfter(end)) {
                            points.put(time.toInstant(),
                                    new HeartRatePoint(time, sample.required("beats_per_minute").intValue()));
                        }
                    }
                }, patient, source, start, end);
        return List.copyOf(points.values());
    }

    private JsonNode parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return json.readTree(value);
        } catch (JsonProcessingException error) {
            throw new DataRetrievalFailureException("Invalid wearable observation JSON");
        }
    }

    private static <T> void append(Deque<T> values, int limit, T value) {
        if (values.size() == limit) {
            values.removeFirst();
        }
        values.addLast(value);
    }

    private static double roundToTenth(double value) {
        return new BigDecimal(value).setScale(1, RoundingMode.HALF_EVEN).doubleValue();
    }

    private static final class Daily {
        private long steps;
        private BigDecimal distance = BigDecimal.ZERO;
    }

    private static final class SourceSummary {
        private final Map<LocalDate, Daily> daily = new TreeMap<>();
        private final Deque<HeartRatePoint> trend = new ArrayDeque<>();
        private final Deque<SleepSession> sleep = new ArrayDeque<>();
        private OffsetDateTime latest;
        private JsonNode device;
        private int heartRateSamples;
        private long heartRateSum;
        private Integer heartRateMinimum;
        private Integer heartRateMaximum;
        private int oxygenSamples;
        private BigDecimal oxygenSum = BigDecimal.ZERO;
        private BigDecimal oxygenMinimum;
        private int restingSamples;
        private Integer restingMinimum;
        private int sleepCount;
        private Duration asleep = Duration.ZERO;

        void add(String type, OffsetDateTime start, OffsetDateTime end, int offset, JsonNode data,
                 JsonNode observedDevice, OffsetDateTime windowStart, OffsetDateTime windowEnd) {
            if (latest == null || !end.isBefore(latest)) {
                latest = end;
                if (observedDevice != null && !observedDevice.isNull()) {
                    device = observedDevice;
                }
            }
            switch (type) {
                case "steps" -> day(start, offset).steps += data.required("count").longValue();
                case "distance" -> {
                    Daily day = day(start, offset);
                    day.distance = day.distance.add(new BigDecimal(data.required("meters").asText()));
                }
                case "heart_rate" -> {
                    for (JsonNode sample : data.required("samples")) {
                        OffsetDateTime time = OffsetDateTime.parse(sample.required("time").asText());
                        if (!time.isBefore(windowStart) && !time.isAfter(windowEnd)) {
                            addHeartRate(time, sample.required("beats_per_minute").intValue());
                        }
                    }
                }
                case "oxygen_saturation" -> {
                    BigDecimal value = new BigDecimal(data.required("percentage").asText());
                    oxygenSamples++;
                    oxygenSum = oxygenSum.add(value);
                    oxygenMinimum = oxygenMinimum == null ? value : oxygenMinimum.min(value);
                }
                case "resting_heart_rate" -> {
                    int value = data.required("beats_per_minute").intValue();
                    restingSamples++;
                    restingMinimum = restingMinimum == null ? value : Math.min(restingMinimum, value);
                }
                case "sleep" -> addSleep(start, end, data.required("stages"));
                default -> throw new IllegalStateException("Unexpected wearable dashboard record type");
            }
        }

        private Daily day(OffsetDateTime start, int offset) {
            LocalDate date = start.withOffsetSameInstant(ZoneOffset.UTC).plusSeconds(offset).toLocalDate();
            return daily.computeIfAbsent(date, key -> new Daily());
        }

        private void addHeartRate(OffsetDateTime time, int value) {
            heartRateSamples++;
            heartRateSum += value;
            heartRateMinimum = heartRateMinimum == null ? value : Math.min(heartRateMinimum, value);
            heartRateMaximum = heartRateMaximum == null ? value : Math.max(heartRateMaximum, value);
            append(trend, 240, new HeartRatePoint(time, value));
        }

        private void addSleep(OffsetDateTime start, OffsetDateTime end, JsonNode stages) {
            sleepCount++;
            for (JsonNode stage : stages) {
                if (ASLEEP.contains(stage.required("stage").asText())) {
                    var begin = OffsetDateTime.parse(stage.required("start_time").asText());
                    var finish = OffsetDateTime.parse(stage.required("end_time").asText());
                    asleep = asleep.plus(Duration.between(begin, finish));
                }
            }
            append(sleep, 7, new SleepSession(start, end, stages));
        }

        Source build(String source) {
            List<Day> days = daily.entrySet().stream()
                    .map(entry -> new Day(entry.getKey(), entry.getValue().steps,
                            entry.getValue().distance.doubleValue()))
                    .toList();
            double distanceMeters = 0;
            for (Day day : days) {
                distanceMeters += day.distanceMeters();
            }
            var totals = new Totals(heartRateSamples, heartRateMinimum, heartRateMaximum,
                    heartRateSamples == 0 ? null : roundToTenth((double) heartRateSum / heartRateSamples),
                    days.stream().mapToLong(Day::steps).sum(), distanceMeters,
                    oxygenSamples, oxygenMinimum == null ? null : oxygenMinimum.doubleValue(),
                    oxygenSamples == 0 ? null : roundToTenth(oxygenSum.divide(BigDecimal.valueOf(oxygenSamples),
                            java.math.MathContext.DECIMAL128).doubleValue()),
                    restingSamples, restingMinimum, sleepCount,
                    (long) Math.rint((asleep.getSeconds() + asleep.getNano() / 1_000_000_000.0) / 60));
            return new Source(source, device, latest, days, List.copyOf(trend), List.copyOf(sleep), totals);
        }
    }

    public record Dashboard(OffsetDateTime periodStart, OffsetDateTime periodEnd, List<Source> sources) {}
    public record Source(String sourcePackage, JsonNode device, OffsetDateTime latestObservedAt,
                         List<Day> daily, List<HeartRatePoint> heartRateTrend, List<SleepSession> sleepSessions,
                         Totals totals) {}
    public record Day(LocalDate day, long steps, double distanceMeters) {}
    public record HeartRatePoint(OffsetDateTime observedAt, int beatsPerMinute) {}
    public record LatestObservation(String recordType, OffsetDateTime observedAt, JsonNode data,
                                    String sourcePackage) {}
    public record ProfileObservations(List<LatestObservation> wearableLatest, List<HeartRatePoint> heartRateTrend) {}
    public record SleepSession(OffsetDateTime startTime, OffsetDateTime endTime, JsonNode stages) {}
    public record Totals(int heartRateSamples, Integer heartRateMinimum, Integer heartRateMaximum,
                         Double heartRateAverage, long steps, double distanceMeters, int oxygenSaturationSamples,
                         Double oxygenSaturationMinimum, Double oxygenSaturationAverage, int restingHeartRateSamples,
                         Integer restingHeartRateMinimum, int sleepSessions, long sleepMinutes) {}
}
