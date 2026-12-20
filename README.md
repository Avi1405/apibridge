# APIBridge

APIBridge exposes explicitly approved REST operations as Model Context Protocol tools. The local demo runs an operator console, a versioned management API, an MCP endpoint, and a synthetic Orders API. [Portfolio issue](https://github.com/Avi1405/Avi1405.github.io/issues/1)

## Run the demo

From the repository root, use Java 21, Maven 3.9+, and OpenSSL. The first Maven build downloads dependencies.

```sh
./scripts/demo.sh
```

1. Open [the developer console](http://127.0.0.1:8080/) and connect with the generated **admin bearer token** from the terminal.
2. Choose **Import Orders**, or use **Upload contract** with the [sample Orders JSON file](src/main/resources/demo/orders.openapi.json). Approve the order details and status GET operations. The catalog also lists the ineligible write operation.
3. Connect a Streamable HTTP MCP client to `http://127.0.0.1:8080/mcp` with the generated **tool bearer token** as the HTTP Authorization bearer. Discover `orders_getOrder` and call it with `{"orderId":"A-100"}`. The included Python 3 smoke client prompts for the tool token and tests the handshake, discovery, and a tagged invocation.

   ```sh
   ./scripts/mcp-smoke.py
   ./scripts/mcp-smoke.py --tool getOrderStatus
   ```

4. Refresh **Invocation audit** in the console. Revoke the approval and rediscover tools to verify the tool disappears.

A successful smoke call returns `A-100`, status `SHIPPED`, a total of `4999` cents, and the exact tag supplied. Use `SERVER_PORT=8081 ./scripts/demo.sh` to change the listener and `./scripts/mcp-smoke.py --port 8081` for the matching client. Stop the demo with Ctrl+C.

To run the packaged JAR, build with `mvn verify`, supply distinct `APIBRIDGE_ADMIN_TOKEN` and `APIBRIDGE_TOOL_TOKEN` environment variables, and run `java -jar target/apibridge-0.1.0-SNAPSHOT.jar`. Each token must be 32–128 characters from the letters, digits, underscore, and hyphen alphabet. Use cryptographically generated values. Keep the dashboard at the documented numeric loopback host.

## Run with Docker Compose

With Docker Engine 28 or later, Docker Compose v2 or later, and OpenSSL installed, run:

```sh
./scripts/demo.sh --compose
```

The launcher generates the same operator and tool tokens as the Maven demo. Compose publishes the app only on the host's IPv4 loopback interface. The synthetic upstream stays inside the container and listens on its own loopback port. Set `SERVER_PORT` before launching to use a different port. [Docker port publishing](https://docs.docker.com/engine/network/port-publishing/)

Run `./scripts/verify-demo.sh` from another shell with the two tokens from the launcher set as environment variables. The script imports the sample, approves both routes, and invokes both tools. Use it with a disposable local demo instance.

## Upload a contract

The console and `POST /api/v1/imports/openapi` accept an uncompressed OpenAPI 3.0 JSON document up to 64 KiB and 64 nesting levels. The document must contain at least one supported fixture GET operation with its expected ID, path, and parameter schema. APIBridge rejects OpenAPI references and uses the configured Orders fixture for MCP calls.

Set `APIBRIDGE_ADMIN_TOKEN` in the shell running the request to the operator token from the launcher.

```sh
curl --fail-with-body http://127.0.0.1:8080/api/v1/imports/openapi \
  -H "Authorization: Bearer ${APIBRIDGE_ADMIN_TOKEN}" \
  -H 'Content-Type: application/json' \
  --data-binary @src/main/resources/demo/orders.openapi.json
```

A successful upload replaces the displayed catalog, preserves approvals for equivalent routes, and revokes approvals for omitted routes. A rejected upload leaves the catalog and approvals intact. **Import Orders** loads the sample into an empty catalog.

## Limits and audit

Each configured MCP client gets `APIBRIDGE_REQUESTS_PER_MINUTE` authenticated POSTs per 60-second window. The default is 120 and includes the MCP handshake, discovery, and invocation. Set `APIBRIDGE_TOOL_CLIENTS` to a comma-separated list of `clientId=token` pairs to configure additional clients. The primary token has client ID `default`. Tokens require distinct random values and stay in the server environment and the intended caller.

The operator can view the latest 100 tool outcomes in the dashboard or at `GET /api/v1/audit`. The invocation ID is the same server-generated ID in the HTTP response, MCP result metadata, and outbound fixture request. `GET /api/v1/metrics` returns cumulative outcomes, total handler duration, and MCP HTTP rate-limit rejections. Approvals, audit, metrics, and quotas reset on restart and are scoped to one process.

## Contracts and verification

- [Management OpenAPI](src/main/resources/static/openapi.yaml), also served by the demo at `/openapi.yaml`.
- [Synthetic Orders OpenAPI](src/main/resources/demo/orders.openapi.json).
- [MCP discovery, tool schema, and error behavior](docs/mcp-contract.md).
- [Architecture, threat model, and decisions](docs/architecture.md).
- [Measured demo behavior and reproduction commands](docs/benchmark.md).
- [Contribution guide](CONTRIBUTING.md) and [release notes](CHANGELOG.md).

```sh
mvn --batch-mode verify
```

The suite runs on Java 21 and exercises the real SDK over HTTP, atomic upload rejection, catalog approval and revocation, fixture request encoding, credential boundaries, and a local HTTP stub for timeouts, redirects, status codes, and response limits. GitHub Actions uses the same Maven verification command.

The demo supports the two allowlisted Orders GET routes. The [architecture](docs/architecture.md) documents the constraints for any production deployment.
