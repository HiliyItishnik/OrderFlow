--liquibase formatted sql

--changeset orderflow:007-refresh-token-hash
-- Legacy rows have no recoverable token. A NULL hash never authorizes an exchange.
ALTER TABLE auth.refresh_sessions ADD COLUMN token_hash VARCHAR(64);
ALTER TABLE auth.refresh_sessions ADD CONSTRAINT ck_refresh_token_hash_length
    CHECK (token_hash IS NULL OR LENGTH(token_hash) = 64);
--rollback ALTER TABLE auth.refresh_sessions DROP CONSTRAINT ck_refresh_token_hash_length;
--rollback ALTER TABLE auth.refresh_sessions DROP COLUMN token_hash;
