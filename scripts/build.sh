#!/bin/sh
set -eu
project_dir=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$project_dir/dashboard"
npm ci
npm run build
cd "$project_dir"
exec ./mvnw --batch-mode --no-transfer-progress "$@" clean verify
