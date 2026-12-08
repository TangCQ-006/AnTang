CREATE TABLE IF NOT EXISTS accounts (
    id UUID PRIMARY KEY,
    username VARCHAR(32) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL
);

CREATE TABLE IF NOT EXISTS account_sessions (
    token_hash CHAR(64) PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS glucose_readings (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    value_mg_dl INTEGER NOT NULL CHECK (value_mg_dl BETWEEN 1 AND 1000),
    measured_at TIMESTAMP WITH TIME ZONE NOT NULL,
    note VARCHAR(200)
);

CREATE INDEX IF NOT EXISTS glucose_account_measured_idx
    ON glucose_readings(account_id, measured_at DESC, id DESC);
