package com.antang.glucose;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class GlucoseReadings {
    private final JdbcClient jdbc;

    public GlucoseReadings(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Reading create(UUID account, int valueMgDl, OffsetDateTime measuredAt, String note) {
        if (measuredAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Measurement time cannot be in the future");
        }
        UUID id = UUID.randomUUID();
        OffsetDateTime time = measuredAt.withOffsetSameInstant(ZoneOffset.UTC)
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        jdbc.sql("""
                INSERT INTO glucose_readings(id, account_id, value_mg_dl, measured_at, note)
                VALUES (:id, :account, :value, :time, :note)
                """).param("id", id).param("account", account).param("value", valueMgDl)
                .param("time", time).param("note", note, Types.VARCHAR).update();
        return new Reading(id, valueMgDl, time, note);
    }

    public List<Reading> list(UUID account, int days) {
        return jdbc.sql("""
                SELECT id, value_mg_dl, measured_at, note
                FROM glucose_readings WHERE account_id = ? AND measured_at >= ?
                ORDER BY measured_at DESC, id DESC LIMIT 200
                """).params(account, since(days))
                .query((row, index) -> new Reading(row.getObject("id", UUID.class), row.getInt("value_mg_dl"),
                        row.getObject("measured_at", OffsetDateTime.class), row.getString("note")))
                .list();
    }

    public Summary summary(UUID account, int days) {
        return jdbc.sql("""
                SELECT COUNT(*) AS sample_count, ROUND(AVG(CAST(value_mg_dl AS DECIMAL(10, 2))), 1) AS average_mg_dl,
                       MIN(value_mg_dl) AS minimum_mg_dl, MAX(value_mg_dl) AS maximum_mg_dl
                FROM glucose_readings WHERE account_id = ? AND measured_at >= ?
                """).params(account, since(days))
                .query((row, index) -> new Summary(days, row.getLong("sample_count"),
                        row.getBigDecimal("average_mg_dl"), row.getObject("minimum_mg_dl", Integer.class),
                        row.getObject("maximum_mg_dl", Integer.class)))
                .single();
    }

    public void delete(UUID account, UUID id) {
        int deleted = jdbc.sql("DELETE FROM glucose_readings WHERE account_id = ? AND id = ?")
                .params(account, id).update();
        if (deleted == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Reading not found");
        }
    }

    private static OffsetDateTime since(int days) {
        return OffsetDateTime.now(ZoneOffset.UTC).minusDays(days);
    }

    public record Reading(UUID id, int valueMgDl, OffsetDateTime measuredAt, String note) {}
    public record Summary(int days, long count, BigDecimal averageMgDl, Integer minimumMgDl, Integer maximumMgDl) {}
}
