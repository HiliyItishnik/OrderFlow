#!/bin/sh
# The image may source init scripts. Keep variables and shell options local.
(
    set -eu
    for service in auth product order inventory payment delivery notification; do
        key="$(printf '%s' "$service" | tr '[:lower:]' '[:upper:]')_DB_PASSWORD"
        SERVICE_PASSWORD=$(printenv "$key")
        export SERVICE_PASSWORD
        : "${SERVICE_PASSWORD:?Missing service password}"

        psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres \
            -v role="${service}_user" -v db="${service}_db" <<'SQL'
\getenv password SERVICE_PASSWORD
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'role', :'password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'role')
\gexec

SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'role')
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = :'db')
\gexec

REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
SQL
    done
)
