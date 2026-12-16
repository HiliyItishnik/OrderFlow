--liquibase formatted sql

--changeset orderflow:005-seed-base-roles
INSERT INTO auth.roles (name) VALUES ('ROLE_USER'), ('ROLE_ADMIN');
--rollback DELETE FROM auth.roles WHERE name IN ('ROLE_USER', 'ROLE_ADMIN');
