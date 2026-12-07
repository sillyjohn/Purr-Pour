#!/bin/sh
set -eu

if [ "${REPLIT_DEPLOYMENT:-}" = "1" ]; then
  echo "Refusing to run external DB initializer inside Replit deployment." >&2
  exit 1
fi

if [ -z "${DATABASE_URL:-}" ]; then
  echo "DATABASE_URL is required." >&2
  exit 1
fi

for file in \
  backend/coffee-api/src/main/resources/schema.sql \
  backend/coffee-api/src/main/resources/migrations/002_admin_operations.sql \
  backend/coffee-api/src/main/resources/migrations/003_preparation_timestamps.sql \
  backend/coffee-api/src/main/resources/migrations/004_shop_subtitle.sql \
  backend/coffee-api/src/main/resources/migrations/005_diagram_runs.sql
do
  echo "Applying ${file}..."
  psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f "$file"
done

echo "Railway PostgreSQL initialization complete."
