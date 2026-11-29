#!/bin/sh
set -eu

project_dir=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
env_file="$project_dir/deploy/.env"
if [ -e "$env_file" ]; then
  printf '%s\n' 'Existing deploy/.env preserved.'
  exit 0
fi
command -v openssl >/dev/null 2>&1 || {
  printf '%s\n' 'OpenSSL is required to generate local development passwords.' >&2
  exit 1
}
umask 077
set -C
{
  printf '# Local development credentials. Do not publish this file.\n'
  for key in POSTGRES_PASSWORD RELAY_DB_PASSWORD INVENTORY_DB_PASSWORD NOTIFICATIONS_DB_PASSWORD; do
    value=$(openssl rand -hex 24)
    printf '%s=%s\n' "$key" "$value"
  done
  printf 'RELAY_PORT=8080\nINVENTORY_PORT=8081\nNOTIFICATIONS_PORT=8082\nPOSTGRES_PORT=15432\n'
} > "$env_file"
printf '%s\n' 'Created deploy/.env with unique local passwords and owner-only permissions.'
