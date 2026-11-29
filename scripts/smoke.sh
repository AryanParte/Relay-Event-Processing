#!/bin/sh
set -eu

# Readiness endpoints do not disclose credentials or detailed database state.
# Override URL variables when changing the default loopback ports.
relay_url=${RELAY_URL:-http://127.0.0.1:8080}
inventory_url=${INVENTORY_URL:-http://127.0.0.1:8081}
notifications_url=${NOTIFICATIONS_URL:-http://127.0.0.1:8082}
for url in "$relay_url" "$inventory_url" "$notifications_url"; do
  curl --fail --silent --show-error --max-time 5 "$url/actuator/health/readiness"
  printf '\n'
done
curl --fail --silent --show-error --max-time 8 "$relay_url/api/v1/system"
printf '\n'
curl --fail --silent --show-error --max-time 5 "$inventory_url/api/v1/info"
printf '\n'
curl --fail --silent --show-error --max-time 5 "$notifications_url/api/v1/info"
printf '\n'
curl --fail --silent --show-error --max-time 5 "$relay_url/" > /dev/null
printf '%s\n' 'Packaged runtime HTTP smoke checks passed.'
