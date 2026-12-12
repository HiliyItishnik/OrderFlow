--liquibase formatted sql

--changeset orderflow:004-create-user-roles
CREATE TABLE auth.user_roles (
    user_id UUID NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id),
    CONSTRAINT fk_user_roles_user FOREIGN KEY (user_id) REFERENCES auth.users (id) ON DELETE CASCADE,
    CONSTRAINT fk_user_roles_role FOREIGN KEY (role_id) REFERENCES auth.roles (id) ON DELETE RESTRICT
);
CREATE INDEX ix_user_roles_role_id ON auth.user_roles (role_id);
--rollback DROP TABLE auth.user_roles;
