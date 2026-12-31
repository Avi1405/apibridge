# MCP contract

Connect a Streamable HTTP client to `http://127.0.0.1:8080/mcp` with `Authorization: Bearer <tool-token>`. Use the SDK handshake and HTTP Accept headers for protocol revision `2025-11-25`. The server is sessionless and uses HTTP POST with JSON responses. Run `tools/list` after an approval change.

The bundled OpenAPI document is the source for the operation ID, path, and supported parameters. Discovery advertises each operation following its own explicit approval.

Import preview leaves discovery and approvals untouched. A conditional replacement requires the preview’s catalog revision and server-issued token for the exact document bytes. A successful replacement retains equivalent approved routes and removes approved tools whose routes are omitted. Invalid imports, stale revisions, and substituted documents leave discoverable tools unchanged. Refresh `tools/list` after applying an import that removes an approved route.

| Operation | Tool | Fixture request |
| --- | --- | --- |
| `getOrder` | `orders_getOrder` | `GET /orders/{orderId}` |
| `getOrderStatus` | `orders_getOrderStatus` | `GET /orders/{orderId}/status` |
| `getStock` | `inventory_getStock` | `GET /inventory/{sku}` |

The Orders tools use this input schema. Inventory uses the same constraints with a required `sku` field in place of `orderId`.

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

`tag` allows printable Unicode text and is passed as one encoded query value. A successful call returns the upstream JSON object as MCP `structuredContent`. Tools advertise an `outputSchema` with the following required fields. `tag` is optional for all tools.

| Tool | Required output fields |
| --- | --- |
| `orders_getOrder` | `id` (string), `status` (string), `totalCents` (nonnegative integer) |
| `orders_getOrderStatus` | `id` (string), `status` (string) |
| `inventory_getStock` | `sku` (string), `available` (nonnegative integer) |

The bridge validates required fields, types, and unexpected properties before returning a result. The fixed output schemas set `additionalProperties: false`. Sample IDs are order `A-100` and inventory SKU `SKU-100`.

| Condition | Client sees |
| --- | --- |
| Missing or incorrect MCP bearer | HTTP 401 with a bearer challenge |
| Disallowed host or Origin | HTTP 403 |
| Client request quota exceeded | HTTP 429 with `CLIENT_RATE_LIMITED` and a `Retry-After` delay in seconds |
| Tool absent or revoked | MCP unknown-tool JSON-RPC error from the SDK. An invocation that reaches a handler after revocation receives `TOOL_UNAVAILABLE`. |
| Invalid arguments | Tool error `INVALID_ARGUMENTS` |
| Upstream deadline exceeded | Tool error `UPSTREAM_TIMEOUT` |
| Upstream 404 | Tool error `ORDER_NOT_FOUND` or `ITEM_NOT_FOUND` according to the source |
| Upstream 429 | Tool error `UPSTREAM_RATE_LIMITED` |
| Other upstream non-2xx or redirect | Tool error `UPSTREAM_REJECTED` |
| Transport failure | Tool error `UPSTREAM_UNAVAILABLE` |
| Oversized successful response | Tool error `RESPONSE_TOO_LARGE` |
| Successful response with invalid JSON, media type, or a schema violation | Tool error `INVALID_UPSTREAM_RESPONSE` |
| Unexpected execution failure | Tool error `INTERNAL_ERROR` |

Tool errors set `isError: true` and contain a fixed text message with the error code. Calls that reach a tool handler produce an audit event, including validation errors. Authentication failures, quota rejections, discovery, and SDK-level unknown-tool requests do not reach the tool handler. The per-client quota counts all authenticated MCP POSTs. APIBridge sends one GET per admitted call and does not retry upstream statuses. Each accepted tool result carries the server-generated HTTP `X-Request-Id` in `_meta["dev.apibridge/requestId"]`. Use that value as the invocation ID in the operator audit.
