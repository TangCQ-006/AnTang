package com.antang.account;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {
    private final Accounts accounts;

    public AccountController(Accounts accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    public ResponseEntity<Accounts.Session> register(@Valid @RequestBody Login input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(accounts.register(input.username(), input.password()));
    }

    @PostMapping("/sessions")
    public ResponseEntity<Accounts.Session> login(@Valid @RequestBody Login input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(accounts.login(input.username(), input.password()));
    }

    @DeleteMapping("/sessions/current")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@RequestHeader(name = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization) {
        accounts.logout(authorization);
    }

    public record Login(@NotNull @Pattern(regexp = "[A-Za-z0-9_]{3,32}") String username,
                        @NotNull @Size(min = 10, max = 128) String password) {}
}
