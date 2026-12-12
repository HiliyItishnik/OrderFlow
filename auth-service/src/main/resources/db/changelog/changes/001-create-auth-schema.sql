--liquibase formatted sql

--changeset orderflow:001-create-auth-schema
CREATE SCHEMA auth;
--rollback DROP SCHEMA auth;
