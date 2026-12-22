# MCP contract

Connect a Streamable HTTP client to `http://127.0.0.1:8080/mcp` with `Authorization: Bearer <tool-token>`. Use the SDK handshake and HTTP Accept headers for protocol revision `2025-11-25`. The server is sessionless and uses HTTP POST with JSON responses. Run `tools/list` after an approval change.

The bundled OpenAPI document is the source for the operation ID, path, and supported parameters. Discovery advertises each operation following its own explicit approval.

Import preview leaves discovery and approvals untouched. A successful replacement retains equivalent approved routes and removes approved tools whose routes are omitted. An invalid import or stale conditional application leaves discoverable tools unchanged. Refresh `tools/list` after applying an import that removes an approved route.

| Operation | Tool | Fixture request |
| --- | --- | --- |
| `getOrder` | `orders_getOrder` | `GET /orders/{orderId}` |
| `getOrderStatus` | `orders_getOrderStatus` | `GET /orders/{orderId}/status` |

Both tools use the same input schema.

```json
{
  "type": "object",
  "properties": {
    "orderId": {"type": "string", "pattern": "^[A-Za-z0-9_-]{1,32}$", "minLength": 1, "maxLength": 32},
    "tag": {"type": "string", "minLength": 1, "maxLength": 64}
  },
  "required": ["orderId"],
  "additionalProperties": false
}
```

`tag` allows printable Unicode text and is passed as one encoded query value. A successful call returns the upstream JSON object as MCP `structuredContent`. Both tools return the order ID, status, and supplied tag when present. Order details also includes the total in cents. A sample order is `A-100`.

| Condition | Client sees |
| --- | --- |
| Missing or incorrect MCP bearer | HTTP 401 with a bearer challenge |
| Disallowed host or Origin | HTTP 403 |
| Client request quota exceeded | HTTP 429 with `CLIENT_RATE_LIMITED` and a `Retry-After` delay in seconds |
| Tool absent or revoked | MCP unknown-tool JSON-RPC error from the SDK. An invocation that reaches a handler after revocation receives `TOOL_UNAVAILABLE`. |
| Invalid arguments | Tool error `INVALID_ARGUMENTS` |
| Upstream deadline exceeded | Tool error `UPSTREAM_TIMEOUT` |
| Upstream 404 | Tool error `ORDER_NOT_FOUND` |
| Upstream 429 | Tool error `UPSTREAM_RATE_LIMITED` |
| Other upstream non-2xx or redirect | Tool error `UPSTREAM_REJECTED` |
| Transport failure | Tool error `UPSTREAM_UNAVAILABLE` |
| Oversized successful response | Tool error `RESPONSE_TOO_LARGE` |
| Successful response with invalid JSON, media type, or shape | Tool error `INVALID_UPSTREAM_RESPONSE` |
| Unexpected execution failure | Tool error `INTERNAL_ERROR` |

Tool errors set `isError: true` and contain a fixed text message with the error code. Calls that reach a tool handler produce an audit event, including validation errors. Authentication failures, quota rejections, discovery, and SDK-level unknown-tool requests do not reach the tool handler. The per-client quota counts all authenticated MCP POSTs. APIBridge sends one GET per admitted call and does not retry upstream statuses. Each accepted tool result carries the server-generated HTTP `X-Request-Id` in `_meta["dev.apibridge/requestId"]`. Use that value as the invocation ID in the operator audit.
