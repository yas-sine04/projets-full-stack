#!/bin/sh
# Lance l'API et l'interface compilée sur une base neuve.
set -e
cd "$(dirname "$0")/../api"
PYTHON=${PYTHON:-.venv/bin/python}
ADMIN_URL=${TEST_DATABASE_URL:-postgresql://postgres:postgres@localhost:5432/postgres}
psql "$ADMIN_URL" -q -c 'DROP DATABASE IF EXISTS atelier_e2e WITH (FORCE)' -c 'CREATE DATABASE atelier_e2e'
export DATABASE_URL="${ADMIN_URL%/*}/atelier_e2e" APP_ORIGIN=http://localhost:4103 WEB_DIR=../web/dist AUTH_ATTEMPTS_PER_MINUTE=1000
"$PYTHON" -m alembic upgrade head
exec "$PYTHON" -m uvicorn --factory app.main:create_app --port 4103 --log-level warning
