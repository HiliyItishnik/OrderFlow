--liquibase formatted sql

--changeset orderflow:002-create-users
CREATE TABLE auth.users (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT ck_users_email CHECK (email <> '' AND email = LOWER(TRIM(email))),
    CONSTRAINT ck_users_password_hash CHECK (TRIM(password_hash) <> '')
);
--rollback DROP TABLE auth.users;
