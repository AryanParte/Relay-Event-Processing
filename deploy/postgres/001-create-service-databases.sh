#!/bin/sh
set -eu

# The official image runs this only when initializing an empty data volume.
# Quoted psql variables preserve passwords as SQL data, never executable SQL.
psql --set=ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  --set=database="$POSTGRES_DB" \
  --set=relay_password="${RELAY_DB_PASSWORD:?RELAY_DB_PASSWORD is required}" \
  --set=inventory_password="${INVENTORY_DB_PASSWORD:?INVENTORY_DB_PASSWORD is required}" \
  --set=notifications_password="${NOTIFICATIONS_DB_PASSWORD:?NOTIFICATIONS_DB_PASSWORD is required}" <<'SQL'
REVOKE ALL ON DATABASE :"database" FROM PUBLIC;
REVOKE ALL ON SCHEMA public FROM PUBLIC;

CREATE ROLE relay LOGIN PASSWORD :'relay_password';
CREATE ROLE inventory LOGIN PASSWORD :'inventory_password';
CREATE ROLE notifications LOGIN PASSWORD :'notifications_password';

GRANT CONNECT ON DATABASE :"database" TO relay, inventory, notifications;
CREATE SCHEMA relay AUTHORIZATION relay;
CREATE SCHEMA inventory AUTHORIZATION inventory;
CREATE SCHEMA notifications AUTHORIZATION notifications;

ALTER ROLE relay IN DATABASE :"database" SET search_path TO relay;
ALTER ROLE inventory IN DATABASE :"database" SET search_path TO inventory;
ALTER ROLE notifications IN DATABASE :"database" SET search_path TO notifications;
SQL
