#!/bin/sh
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
 --set=kc_password="$KC_DB_PASSWORD" --set=app_password="$DATABASE_PASSWORD" <<'SQL'
CREATE ROLE keycloak LOGIN PASSWORD :'kc_password';
CREATE DATABASE keycloak OWNER keycloak;
CREATE ROLE agentiam LOGIN PASSWORD :'app_password';
CREATE DATABASE agentiam OWNER agentiam;
SQL
