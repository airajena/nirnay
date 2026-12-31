#!/bin/sh
# Runs once, when the database directory is still empty. Each service gets a database and a user with few rights.
set -eu
psql --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" \
    --set payouts_password="$NIRNAY_PAYOUTS_DB_PASSWORD" --set gateway_password="$NIRNAY_GATEWAY_DB_PASSWORD" <<'SQL'
CREATE ROLE nirnay_payouts LOGIN PASSWORD :'payouts_password';
CREATE ROLE nirnay_gateway LOGIN PASSWORD :'gateway_password';
CREATE DATABASE nirnay_payouts;
CREATE DATABASE nirnay_gateway;
SQL
