#!/usr/bin/env sh
set -eu

cd "$(dirname "$0")/.."
: "${APIBRIDGE_ADMIN_TOKEN:?Set the admin bearer token shown by the launcher}"
: "${APIBRIDGE_TOOL_TOKEN:?Set the tool bearer token shown by the launcher}"
base="http://127.0.0.1:${SERVER_PORT:-8080}"

# The published Docker port may reset connections until Spring Boot is ready.
curl --fail --silent --show-error --retry 20 --retry-delay 1 --retry-all-errors \
    --retry-max-time 30 --connect-timeout 2 --max-time 3 "$base/" >/dev/null
curl --fail --silent --show-error -X POST "$base/api/v1/imports/demo" \
    -H "Authorization: Bearer $APIBRIDGE_ADMIN_TOKEN" >/dev/null
for operation in getOrder getOrderStatus; do
    curl --fail --silent --show-error -X PUT "$base/api/v1/operations/$operation/approval" \
        -H "Authorization: Bearer $APIBRIDGE_ADMIN_TOKEN" \
        -H 'Content-Type: application/json' --data-binary '{"approved":true}' >/dev/null
    ./scripts/mcp-smoke.py --port "${SERVER_PORT:-8080}" --tool "$operation"
done
