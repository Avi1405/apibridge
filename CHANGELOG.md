# Release notes

## Unreleased

- Preview a candidate OpenAPI import and its approval impact without modifying the active catalog or MCP registry. The developer console applies a reviewed import conditionally and rejects stale catalog revisions.
- Bind a reviewed import to the exact uploaded bytes with a server-issued preview token. Require both preview headers for conditional imports and reject document substitution without changing existing approvals.
- Validate the fixed route-specific OpenAPI response schemas and successful upstream payloads, and advertise the same closed output schemas to MCP clients.

## v0.1.0 · First MVP release

- Import the bundled Orders contract or a bounded OpenAPI 3.0 JSON upload. Reject invalid uploads without changing the existing catalog or approvals.
- Discover and invoke independently approved order-details and order-status tools through MCP Streamable HTTP.
- Use distinct operator and MCP credentials, per-client request quotas, request correlation, a bounded invocation audit, and cumulative process metrics.
- Run the demo with Maven or Docker Compose. Both use the synthetic Orders API and generated local credentials.
- Verify credential separation, catalog replacement, invocation failures, request limits, and correlation through 18 automated tests and a Docker Compose end-to-end smoke test.

The MVP runs as one local instance. Catalog approval, quota, audit, and metrics state live in memory. The MVP is available under the MIT license. The [portfolio issue](https://github.com/Avi1405/Avi1405.github.io/issues/1) records the verified acceptance criteria.
