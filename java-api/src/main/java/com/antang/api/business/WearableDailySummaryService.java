package com.antang.api.business;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class WearableDailySummaryService {
    private static final DateTimeFormatter WHOLE_SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx");
    private static final DateTimeFormatter MICROSECONDS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSxxx");
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public WearableDailySummaryService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public DailySummaries read(UUID patient, List<String> types, OffsetDateTime start, OffsetDateTime end) {
        Map<DayAndType, Metrics> groups = new TreeMap<>(Comparator.comparing(DayAndType::day)
                .thenComparing(DayAndType::recordType));
        jdbc.query("""
                SELECT record_type, start_time, end_time, start_zone_offset_seconds, data
                FROM wearable_observations
                WHERE user_id = ? AND provider = 'health_connect' AND deleted_at IS NULL
                  AND record_type = ANY(CAST(string_to_array(?, ',') AS wearable_record_type[]))
                  AND end_time >= ? AND start_time <= ?
                ORDER BY start_time, id
                """, row -> {
                    var started = row.getObject("start_time", OffsetDateTime.class);
                    var finished = row.getObject("end_time", OffsetDateTime.class);
                    var type = row.getString("record_type");
                    var day = started.withOffsetSameInstant(ZoneOffset.UTC)
                            .plusSeconds(row.getInt("start_zone_offset_seconds")).toLocalDate();
                    var metrics = groups.computeIfAbsent(new DayAndType(day, type), key -> new Metrics());
                    metrics.add(type, parse(row.getString("data")), started, finished);
                }, patient, String.join(",", types), start, end);
        return new DailySummaries(groups.entrySet().stream().map(entry -> {
            var key = entry.getKey();
            return new DailySummary(key.day(), key.recordType(), entry.getValue().result(key.recordType()));
        }).toList());
    }

    private JsonNode parse(String payload) {
        try {
            return json.readTree(payload);
        } catch (JsonProcessingException error) {
            throw new DataRetrievalFailureException("Invalid wearable observation JSON");
        }
    }

    private static BigDecimal seconds(OffsetDateTime start, OffsetDateTime end) {
        Duration duration = Duration.between(start, end);
        return BigDecimal.valueOf(duration.getSeconds()).add(BigDecimal.valueOf(duration.getNano(), 9));
    }

    private static BigDecimal decimal(JsonNode node) {
        return new BigDecimal(node.asText());
    }

    private static String formatted(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private record DayAndType(LocalDate day, String recordType) {}
    public record DailySummary(LocalDate day, String recordType, Map<String, Object> data) {}
    public record DailySummaries(List<DailySummary> summaries) {}

    private static final class Metrics {
        private long count;
        private BigDecimal total = BigDecimal.ZERO;
        private BigDecimal minimum;
        private BigDecimal maximum;
        private OffsetDateTime lastWeightTime;
        private JsonNode lastWeight;
        private final Map<String, BigDecimal> stages = new TreeMap<>();

        void add(String type, JsonNode data, OffsetDateTime start, OffsetDateTime end) {
            switch (type) {
                case "steps" -> count += data.required("count").longValue();
                case "distance", "elevation_gained" -> total = total.add(decimal(data.required("meters")));
                case "exercise" -> {
                    count++;
                    total = total.add(seconds(start, end));
                }
                case "weight" -> {
                    if (lastWeightTime == null || end.isAfter(lastWeightTime)) {
                        lastWeightTime = end;
                        lastWeight = data.required("kilograms");
                    }
                }
                case "sleep" -> {
                    for (JsonNode stage : data.required("stages")) {
                        var from = OffsetDateTime.parse(stage.required("start_time").asText());
                        var to = OffsetDateTime.parse(stage.required("end_time").asText());
                        stages.merge(stage.required("stage").asText(), seconds(from, to), BigDecimal::add);
                    }
                }
                case "heart_rate" -> data.required("samples")
                        .forEach(sample -> addSample(decimal(sample.required("beats_per_minute"))));
                case "resting_heart_rate" -> addSample(decimal(data.required("beats_per_minute")));
                case "respiratory_rate" -> addSample(decimal(data.required("breaths_per_minute")));
                case "oxygen_saturation" -> addSample(decimal(data.required("percentage")));
                default -> throw new IllegalStateException("Unexpected wearable metric");
            }
        }

        private void addSample(BigDecimal value) {
            count++;
            total = total.add(value);
            minimum = minimum == null ? value : minimum.min(value);
            maximum = maximum == null ? value : maximum.max(value);
        }

        Map<String, Object> result(String type) {
            return switch (type) {
                case "steps" -> Map.of("count", count);
                case "distance", "elevation_gained" -> Map.of("meters", formatted(total));
                case "exercise" -> Map.of("sessions", count, "seconds", formatted(total));
                case "weight" -> Map.of("latest_kilograms", lastWeight, "observed_at",
                        (lastWeightTime.getNano() == 0 ? WHOLE_SECONDS : MICROSECONDS).format(lastWeightTime));
                case "sleep" -> {
                    Map<String, String> durations = new TreeMap<>();
                    stages.forEach((stage, duration) -> durations.put(stage, formatted(duration)));
                    yield Map.of("seconds_by_stage", durations);
                }
                default -> Map.of("samples", count, "average",
                        total.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP).toPlainString(),
                        "minimum", formatted(minimum), "maximum", formatted(maximum));
            };
        }
    }
}
