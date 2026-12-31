# APIBridge v0.2.0 roadmap

The v0.1.0 MVP proves a complete OpenAPI-to-MCP workflow using the synthetic Orders API. The next release develops trusted multi-API onboarding and reliable approval management through a sequence of small feature pull requests. Each increment must build, pass integration tests, and be reviewable independently.

| Increment | Deliverable | Acceptance criteria | Status |
| --- | --- | --- | --- |
| 1 | Import preview and conditional apply | Operators see approval impact before applying a replacement. Invalid previews and stale revisions preserve the catalog, approvals, and discoverable MCP tools. | [Merged](https://github.com/Avi1405/apibridge/pull/4) · [CI passed](https://github.com/Avi1405/apibridge/actions/runs/50890899243) |
| 2 | Source and operation identity | Model named, application-configured sources and source-scoped operations. Existing Orders management and MCP behavior remains compatible. Tests exercise identity collisions and source isolation. | Implemented |
| 3 | Second trusted API vertical slice | Add a synthetic Inventory read-only fixture, source-scoped imports and approvals, MCP discovery and invocation, and a dashboard source selector. An uploaded document cannot select an unconfigured upstream. | Implemented |
| 4 | Durable catalog and approvals | Persist local catalog and approval state using a minimal embedded database. Restore only currently eligible operations after restart. Test replacement transactions, restart recovery, and revoked approvals. | Planned |
| 5 | Operator audit and operational visibility | Record catalog imports and approval changes with safe metadata. Add readiness and useful aggregate metrics, with bounded audit retrieval and no token or payload logging. | Planned |
| 6 | Release validation | Run concurrent-client and failure-mode checks, reproduce the benchmark, expand Compose end-to-end coverage for both sources, update architecture and threat model, and prepare v0.2.0 release notes. | Planned |

## Review criteria

- Update the OpenAPI contract before implementing changed management endpoints.
- Keep upstream origins application-configured, enforce read-only route policy, and retain approval checks at invocation time.
- Include regression tests for invalid inputs, authorization, atomicity, and relevant failure modes.
- Run `mvn --batch-mode verify` and confirm the GitHub Actions Compose smoke test.
- Document decisions and changed operational constraints in the pull request. Resolve findings before merging.

The roadmap is intentionally incremental. Flexible internet-facing upstreams, delegated identity, write operations, and multi-replica coordination require separate design decisions after these foundations are established.
