#!/usr/bin/env sh
set -eu

cd "$(dirname "$0")/.."
APIBRIDGE_ADMIN_TOKEN="$(openssl rand -hex 32)"
APIBRIDGE_TOOL_TOKEN="$(openssl rand -hex 32)"
export APIBRIDGE_ADMIN_TOKEN APIBRIDGE_TOOL_TOKEN

printf '\nAPIBridge dashboard  http://127.0.0.1:%s/\n' "${SERVER_PORT:-8080}"
printf 'Admin bearer token  %s\n' "$APIBRIDGE_ADMIN_TOKEN"
printf 'Tool bearer token   %s\n\n' "$APIBRIDGE_TOOL_TOKEN"

if [ "${1:-}" = "--compose" ]; then
    shift
    exec docker compose up --build "$@"
fi

exec mvn --no-transfer-progress spring-boot:run "$@"
