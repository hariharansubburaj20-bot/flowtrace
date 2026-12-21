#!/bin/sh
set -eu

ENV_FILE="${BOOTSTRAP_ENV_FILE:-/bootstrap/demo.env}"
if [ -f "$ENV_FILE" ]; then
  set -a
  # shellcheck disable=SC1090
  . "$ENV_FILE"
  set +a
fi

if [ -z "${FLOWTRACE_API_KEY:-}" ]; then
  echo "[fintech-sandbox] ERROR: FLOWTRACE_API_KEY is not set and ${ENV_FILE} was missing."
  exit 1
fi

exec java ${JAVA_OPTS:--XX:+UseG1GC -XX:MaxRAMPercentage=70.0} -jar /app/app.jar
