# Release notes

## Unreleased MVP

- Import the bundled Orders contract or a bounded OpenAPI 3.0 JSON upload. Reject invalid uploads without changing the existing catalog or approvals.
- Discover and invoke independently approved order-details and order-status tools through MCP Streamable HTTP.
- Use distinct operator and MCP credentials, per-client request quotas, request correlation, a bounded invocation audit, and cumulative process metrics.
- Run the demo with Maven or Docker Compose. Both use the synthetic Orders API and generated local credentials.
- Verify credential separation, catalog replacement, invocation failures, request limits, and correlation through automated tests.

The MVP runs as one local instance. Catalog approval, quota, audit, and metrics state live in memory. The MVP is featured in the portfolio through its public project tracker. The source repository is private. A public source release requires the repository owner's license and visibility decision.
