--liquibase formatted sql

--changeset orderflow:006-create-refresh-sessions
CREATE TABLE auth.refresh_sessions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES auth.users (id) ON DELETE CASCADE,
    token_id UUID NOT NULL UNIQUE,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_refresh_sessions_user_expiry ON auth.refresh_sessions (user_id, expires_at);
--rollback DROP TABLE auth.refresh_sessions;
