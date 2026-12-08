package com.antang.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class Accounts {
    private static final int SESSION_DAYS = 7;
    private static final String BEARER = "Bearer ";
    private final JdbcClient jdbc;
    private final Pbkdf2PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final String dummyPasswordHash = passwords.encode("dummy-password-for-unknown-accounts");
    private final SecureRandom random = new SecureRandom();

    public Accounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Session register(String username, String password) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO accounts(id, username, password_hash) VALUES (?, ?, ?)")
                    .params(id, normalize(username), passwords.encode(password)).update();
        } catch (DuplicateKeyException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username already in use");
        }
        return createSession(id);
    }

    @Transactional
    public Session login(String username, String password) {
        Credential credential = jdbc.sql("SELECT id, password_hash FROM accounts WHERE username = ?")
                .param(normalize(username))
                .query((row, index) -> new Credential(row.getObject("id", UUID.class), row.getString("password_hash")))
                .optional().orElse(null);
        String hash = credential == null ? dummyPasswordHash : credential.passwordHash();
        if (!passwords.matches(password, hash) || credential == null) {
            throw unauthorized();
        }
        return createSession(credential.id());
    }

    public UUID require(String authorization) {
        return jdbc.sql("""
                SELECT account_id FROM account_sessions
                WHERE token_hash = ? AND expires_at > ?
                """)
                .params(tokenHash(authorization), OffsetDateTime.now(ZoneOffset.UTC)).query(UUID.class)
                .optional().orElseThrow(Accounts::unauthorized);
    }

    public void logout(String authorization) {
        jdbc.sql("DELETE FROM account_sessions WHERE token_hash = ?")
                .param(tokenHash(authorization)).update();
    }

    private Session createSession(UUID accountId) {
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusDays(SESSION_DAYS);
        jdbc.sql("INSERT INTO account_sessions(token_hash, account_id, expires_at) VALUES (?, ?, ?)")
                .params(sha256(token), accountId, expiresAt).update();
        return new Session(token, expiresAt);
    }

    private static String tokenHash(String authorization) {
        if (authorization.length() != BEARER.length() + 43
                || !authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            throw unauthorized();
        }
        return sha256(authorization.substring(BEARER.length()));
    }

    private static String normalize(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    private static String sha256(String token) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    private record Credential(UUID id, String passwordHash) {}
    public record Session(String accessToken, OffsetDateTime expiresAt) {}
}
