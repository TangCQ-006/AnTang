package com.antang.api.business;

import com.antang.api.security.InternalToken;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/business/psychosocial-assessment")
@ConditionalOnProperty(name = "antang.business.enabled", havingValue = "true")
public class PsychosocialAssessmentController {
    private final InternalToken internalToken;
    private final JdbcTemplate jdbc;

    public PsychosocialAssessmentController(InternalToken internalToken, JdbcTemplate jdbc) {
        this.internalToken = internalToken;
        this.jdbc = jdbc;
    }

    @GetMapping
    public Latest latest(@RequestHeader("X-Internal-Token") String token,
                         @RequestHeader("X-Actor-Id") UUID patient) {
        internalToken.require(token);
        return new Latest(findLatest(jdbc, patient));
    }

    static Assessment findLatest(JdbcTemplate jdbc, UUID patient) {
        List<Assessment> rows = jdbc.query("""
                SELECT fear_behavior_percent, fear_worry_percent, gold_score, instrument, assessed_at
                FROM psychosocial_assessments
                WHERE user_id = ?
                ORDER BY assessed_at DESC, created_at DESC
                LIMIT 1
                """, (row, index) -> assessment(row), patient);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Assessment create(@RequestHeader("X-Internal-Token") String token,
                             @RequestHeader("X-Actor-Id") UUID patient,
                             @Valid @RequestBody Submission input) {
        internalToken.require(token);
        Scores scores = score(input);
        return jdbc.queryForObject("""
                INSERT INTO psychosocial_assessments
                    (user_id, fear_behavior_percent, fear_worry_percent, gold_score, instrument, assessed_at)
                VALUES (?, ?, ?, ?, ?, ?)
                RETURNING fear_behavior_percent, fear_worry_percent, gold_score, instrument, assessed_at
                """, (row, index) -> assessment(row), patient, scores.behavior(), scores.worry(),
                input.goldScore(), input.instrument(), input.assessedAt());
    }

    private static Assessment assessment(ResultSet row) throws SQLException {
        return new Assessment(row.getInt("fear_behavior_percent"), row.getInt("fear_worry_percent"),
                row.getObject("gold_score", Integer.class), row.getString("instrument"),
                row.getObject("assessed_at", OffsetDateTime.class));
    }

    static Scores score(Submission input) {
        if (input.answers() == null) {
            if (input.fearBehaviorPercent() == null || input.fearWorryPercent() == null) {
                throw invalid("要么带逐题答案，要么带两个百分比");
            }
            return new Scores(input.fearBehaviorPercent(), input.fearWorryPercent());
        }
        Map<String, Integer> answers = new LinkedHashMap<>();
        for (Answer answer : input.answers()) {
            if (answers.putIfAbsent(answer.id(), answer.value()) != null) {
                throw invalid("同一道题提交了两次");
            }
        }
        Map<String, Question> questions = new LinkedHashMap<>();
        for (Question question : input.questions()) {
            questions.put(question.id(), question);
        }
        for (String id : answers.keySet()) {
            if (!questions.containsKey(id)) {
                throw invalid("没有这道题：" + id);
            }
        }
        for (String id : questions.keySet()) {
            if (!answers.containsKey(id)) {
                throw invalid("还有题没答：" + id);
            }
        }
        for (var answer : answers.entrySet()) {
            if (!input.allowedValues().contains(answer.getValue())) {
                throw invalid("「" + questions.get(answer.getKey()).text() + "」的选择不在选项里");
            }
        }
        int maximum = input.allowedValues().stream().mapToInt(Integer::intValue).max().orElse(0);
        return new Scores(percent(input.questions(), answers, "behavior", maximum),
                percent(input.questions(), answers, "worry", maximum));
    }

    private static int percent(List<Question> questions, Map<String, Integer> answers, String kind, int maximum) {
        int count = 0;
        int total = 0;
        for (Question question : questions) {
            if (kind.equals(question.kind())) {
                count++;
                total += answers.get(question.id());
            }
        }
        int denominator = count * maximum;
        return denominator == 0 ? 0 : (total * 200 + denominator) / (2 * denominator);
    }

    private static BusinessError invalid(String detail) {
        return new BusinessError(HttpStatus.UNPROCESSABLE_ENTITY, detail);
    }

    public record Assessment(int fearBehaviorPercent, int fearWorryPercent, Integer goldScore,
                             String instrument, OffsetDateTime assessedAt) {}
    public record Latest(Assessment assessment) {}
    record Scores(int behavior, int worry) {}
    public record Answer(@NotNull String id, @NotNull Integer value) {}
    public record Question(String id, String kind, String text) {}
    public record Submission(@Min(0) @Max(100) Integer fearBehaviorPercent,
                             @Min(0) @Max(100) Integer fearWorryPercent,
                             @Min(1) @Max(7) Integer goldScore,
                             @NotNull @Size(max = 64) String instrument,
                             @NotNull OffsetDateTime assessedAt,
                             List<@NotNull @Valid Answer> answers,
                             @NotNull List<Question> questions, @NotNull List<Integer> allowedValues) {}
}
