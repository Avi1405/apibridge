# APIBridge

[![CI](https://github.com/Avi1405/apibridge/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Avi1405/apibridge/actions/workflows/ci.yml) [v0.1.0 release](https://github.com/Avi1405/apibridge/releases/tag/v0.1.0) · [MIT license](LICENSE) · [![APIBridge MCP server on Glama](https://glama.ai/mcp/servers/Avi1405/apibridge/badges/score.svg)](https://glama.ai/mcp/servers/Avi1405/apibridge) · [MCPServers.org listing](https://mcpservers.org/servers/avi1405/apibridge) · [mcpHQ listing](https://mcphq.org/servers/apibridge/)

**An OpenAPI-to-MCP bridge for explicitly approved REST operations.** APIBridge turns compatible OpenAPI contracts into discoverable MCP tools and enforces approval and execution policy at runtime.

Built with Java 21, Spring Boot, the official MCP Java SDK, Swagger Parser, and Docker Compose. The demo includes a developer console, a versioned management API, a real MCP server, and synthetic Orders and Inventory APIs.

The latest published release is v0.1.0. This README describes `main`, which includes import preview, source-scoped approvals, and Inventory from the [v0.2.0 roadmap](docs/roadmap.md).

## Engineering highlights

- **API-first design.** Serve a versioned OpenAPI management contract, import bounded OpenAPI 3.0 documents, and map compatible GET operations to stable MCP names and JSON input and output schemas.
- **Explicit execution controls.** Separate operator and MCP bearer credentials, approve or revoke each tool independently, and constrain outbound traffic to fixed fixture paths.
- **Reliability and observability.** Enforce request quotas, connection and response limits, timeouts, structured errors, cross-boundary request correlation, and a bounded invocation audit.
- **Reproducible validation.** Run the automated test suite and a Docker Compose smoke test in CI. Two local benchmark runs recorded zero errors across 150 measured calls.

## Architecture

```mermaid
flowchart LR
    Operator["Operator"] --> Console["Developer console"]
    Client["MCP client"] --> Gateway["Bearer authentication and MCP quotas"]
    subgraph Bridge["APIBridge · Spring Boot"]
        Gateway --> Admin["Management REST API"]
        Gateway --> MCP["MCP Streamable HTTP"]
        Admin --> Catalog["Contract and approval catalog"]
        MCP --> Policy["Argument validation and approval"]
        Catalog --> MCP
        Catalog --> Policy
        Policy --> HTTP["Bounded outbound HTTP client"]
        Policy --> Audit["Audit and metrics"]
        Gateway --> Audit
        Admin --> Audit
    end
    Console --> Gateway
    HTTP --> Orders["Synthetic Orders REST API"]
    HTTP --> Inventory["Synthetic Inventory REST API"]
```

The bridge runs as one process. Each synthetic API runs on its own loopback HTTP listener. Tool calls exercise real HTTP serialization, encoding, status handling, and timeouts. The console selects a source and manages its approvals through the REST API. The source catalog controls MCP discovery and invocation.

[Detailed architecture, request sequence, security boundaries, and design decisions](docs/architecture.md)

## Run the demo

The demo uses synthetic data and generates local credentials automatically. From the repository root, use Java 21, Maven 3.9+, and OpenSSL. The first Maven build downloads dependencies.

```sh
./scripts/demo.sh
```

Or use Docker Engine 28 or later, Docker Compose, and OpenSSL.

```sh
./scripts/demo.sh --compose
```

Compose publishes the app on the host's IPv4 loopback interface. Both synthetic upstreams stay inside the container on their own loopback listeners. Use `SERVER_PORT=8081` before either command to change the listener. [Docker port publishing](https://docs.docker.com/engine/network/port-publishing/)

### Walk through a real tool call

1. Open the [developer console](http://127.0.0.1:8080/) and connect with the generated admin bearer.
2. Import the sample Orders contract or preview a compatible JSON document and apply the replacement after reviewing its approval impact. Approve the order details and status GET operations.
3. From a separate terminal, run the included Python 3 MCP client and enter the tool bearer printed by the launcher.

   ```sh
   ./scripts/mcp-smoke.py
   ./scripts/mcp-smoke.py --tool getOrderStatus
   ```

4. Refresh Invocation audit. Revoke a tool and rediscover the list to verify access removal.

The client discovers `orders_getOrder` and returns a structured order from the fixture.

```json
{
  "id": "A-100",
  "status": "SHIPPED",
  "totalCents": 4999,
  "tag": "QA + café & priority=1"
}
```

The `tag` is encoded across the REST boundary and echoed exactly. For a fully scripted smoke test, set the generated `APIBRIDGE_ADMIN_TOKEN` and `APIBRIDGE_TOOL_TOKEN` in a separate shell and run `./scripts/verify-demo.sh`. The script imports the sample, approves both routes, and invokes them. Stop the demo with Ctrl+C.

To try the second source, select **Inventory** in the console, import its demo contract, approve `getStock`, and run:

```sh
./scripts/mcp-smoke.py --tool getStock --sku SKU-100
```

The client discovers `inventory_getStock` and returns a synthetic stock record. Switch back to **Orders** to see its separate approvals. The standard Compose smoke script still exercises both legacy Orders tools.

To run the packaged JAR, build with `mvn verify`, supply distinct `APIBRIDGE_ADMIN_TOKEN` and `APIBRIDGE_TOOL_TOKEN` environment variables, and run `java -jar target/apibridge-0.1.0.jar`. Use cryptographically generated tokens of 32–128 letters, digits, underscores, or hyphens.

## API and MCP contracts

The management API uses the operator bearer. MCP Streamable HTTP uses the tool bearer.

| Endpoint | Purpose |
| --- | --- |
| `GET /api/v1/sources` | List configured source IDs |
| `POST /api/v1/imports/demo` | Load the bundled contract for the selected source |
| `POST /api/v1/imports/openapi/preview` | Validate a candidate and inspect projected approvals and revocations |
| `POST /api/v1/imports/openapi` | Validate and replace the catalog with an uploaded JSON contract |
| `GET /api/v1/operations` | List declared operations and approvals |
| `PUT /api/v1/operations/{operationId}/approval` | Approve or revoke an eligible operation |
| `GET /api/v1/audit` | Inspect the latest 100 invocation outcomes |
| `GET /api/v1/metrics` | Inspect cumulative outcomes, duration, and rate-limit rejections |
| `POST /mcp` | Initialize, discover, and invoke tools through MCP |

The import, preview, operation list, and approval routes accept an optional `sourceId` query parameter. It defaults to `orders`. Preview a compatible contract using the operator token. The response includes candidate operations, projected approvals, approval IDs that would be revoked, the catalog revision, and a server-issued preview token.

```sh
CONTRACT_PATH=src/main/resources/demo/orders.openapi.json
PREVIEW_RESPONSE=$(curl --fail-with-body --silent --show-error \
  http://127.0.0.1:8080/api/v1/imports/openapi/preview \
  -H "Authorization: Bearer ${APIBRIDGE_ADMIN_TOKEN}" \
  -H 'Content-Type: application/json' \
  --data-binary "@${CONTRACT_PATH}") &&
  printf '%s\n' "$PREVIEW_RESPONSE" | python3 -m json.tool
```

After reviewing the approval impact, apply the exact document bytes with both values from the preview.

```sh
CATALOG_REVISION=$(printf '%s' "$PREVIEW_RESPONSE" | \
  python3 -c 'import json,sys,uuid; print(uuid.UUID(json.load(sys.stdin)["catalogRevision"]))') &&
PREVIEW_TOKEN=$(printf '%s' "$PREVIEW_RESPONSE" | \
  python3 -c 'import json,re,sys; token=json.load(sys.stdin)["previewToken"]; print(token) if re.fullmatch("[a-f0-9]{64}", token) else sys.exit("Invalid preview token")') &&
curl --fail-with-body http://127.0.0.1:8080/api/v1/imports/openapi \
  -H "Authorization: Bearer ${APIBRIDGE_ADMIN_TOKEN}" \
  -H "X-APIBridge-Catalog-Revision: ${CATALOG_REVISION}" \
  -H "X-APIBridge-Preview-Token: ${PREVIEW_TOKEN}" \
  -H 'Content-Type: application/json' \
  --data-binary "@${CONTRACT_PATH}"
```

The 64 KiB upload limit and 64-level nesting limit bound parsing work. References and incompatible input or response schemas are rejected. A valid replacement retains equivalent approvals and revokes omitted operations. Preview uses the same validation without changing the catalog or MCP tools.

The dashboard sends the returned `catalogRevision` and `previewToken` with the reviewed file. The token is an HMAC over the revision and SHA-256 digest of the raw document, using a process-local key. A concurrent approval or catalog change returns `409 CATALOG_CHANGED`. Different document bytes or an invalid token return `409 PREVIEW_MISMATCH`. Missing either preview header returns `400 PREVIEW_REQUIRED`. All rejected imports preserve the catalog and approvals. Direct imports remain available by omitting both headers.

The supported fixture response schemas require route-specific fields and types. MCP discovery advertises the fixed JSON output schemas. The bridge validates successful upstream objects against those schemas and returns `INVALID_UPSTREAM_RESPONSE` for incompatible payloads.

- [Management OpenAPI](src/main/resources/static/openapi.yaml), also served at `/openapi.yaml`
- [Synthetic Orders OpenAPI](src/main/resources/demo/orders.openapi.json)
- [Synthetic Inventory OpenAPI](src/main/resources/demo/inventory.openapi.json)
- [MCP tool schemas, discovery, and error behavior](docs/mcp-contract.md)

## Verification and measured behavior

```sh
mvn --batch-mode verify
```

The tests cover contract parsing, exact-document preview tokens, atomic imports, stale revision conflicts, credential separation, tool input and output schemas, discovery and revocation, parameter encoding, upstream response validation and failures, concurrent client quotas, and request correlation. GitHub Actions also builds the container, starts the Compose demo, and invokes both Orders tools.

The import-preview increment passed browser verification for valid imports, malformed JSON, and concurrent approval changes. An MCP client then discovered and called the retained tool. [Feature PR and verification](https://github.com/Avi1405/apibridge/pull/4) · [Post-merge CI](https://github.com/Avi1405/apibridge/actions/runs/50890899243)

The following results are from a sequential clean-checkout run on macOS arm64 with Java 21, using the local synthetic upstream.

| Tool | Measured calls | Errors | Median | p95 |
| --- | ---: | ---: | ---: | ---: |
| Order details | 50 | 0 | 2.14 ms | 2.74 ms |
| Order status | 25 | 0 | 1.61 ms | 2.02 ms |

[Full benchmark environment, both runs, and reproduction commands](docs/benchmark.md) · [GitHub Actions](https://github.com/Avi1405/apibridge/actions/workflows/ci.yml)

## Security, design choices, and scope

- Uploaded contracts are untrusted data. The supported execution subset is two configured Orders GET operations and one Inventory GET operation with exact parameter constraints and route-specific output schemas. Tool arguments cannot select an upstream host, request method, or credentials.
- Operator and client bearer tokens have separate scopes. Each configured MCP client receives a configurable 60-second request quota, defaulting to 120 authenticated POSTs.
- The local service uses a single process with in-memory approvals, quotas, metrics, and audit history. State resets on restart.
- The design guide describes the additional controls needed for production TLS, identities, durable state, replica-wide quotas, and egress policy.

[Design decisions and interview discussion](docs/architecture.md#technical-discussion)

## Project resources

[Architecture and threat model](docs/architecture.md) · [Development roadmap](docs/roadmap.md) · [Benchmarks](docs/benchmark.md) · [Contribution guide](CONTRIBUTING.md) · [Release notes](CHANGELOG.md) · [Portfolio tracker](https://github.com/Avi1405/Avi1405.github.io/issues/1) · [MIT license](LICENSE)
