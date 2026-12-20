# APIBridge architecture

Status: Verified private MVP. The [main CI run](https://github.com/Avi1405/apibridge/actions/runs/50573169609) passed all automated tests and the Docker Compose smoke test. The portfolio links to the [public project tracker](https://github.com/Avi1405/Avi1405.github.io/issues/1).

[Portfolio issue and MVP acceptance criteria](https://github.com/Avi1405/Avi1405.github.io/issues/1)

## Product and delivery

An operator imports the bundled Orders contract or uploads compatible OpenAPI 3.0 JSON, approves either or both read routes, and connects an MCP client. The client discovers approved tools, calls them with an order ID and an optional tag, and receives structured synthetic order data. The dashboard shows the outcome in the invocation audit. Approval starts empty on every restart.

| Phase | Scope | Exit criterion |
| --- | --- | --- |
| 1 · Working slice | Dedicated Maven project, management OpenAPI, bundled Orders OpenAPI import, explicit approval and revocation, official MCP Java SDK over HTTP, fixed local Orders API, authenticated dashboard, bounded audit, GitHub Actions | A clean build runs an SDK client through discovery and invocation. Tests cover authorization, policy denial, argument encoding, and common upstream failures. |
| 2 · Generalize contracts | Bounded OpenAPI 3.x uploads, offline reference policy, multiple locally configured read-only routes, supported parameter constraints and collision checks | Operators can onboard another trusted read-only contract. Invalid, oversized, ambiguous, and unsupported imports fail atomically. |
| 3 · Operational readiness | Per-client rate limits, correlation across boundaries, metrics, Docker Compose, measured behavior and release notes | A concurrent test exercises configured limits. The demo runs from Compose. Operating assumptions and measurement conditions are documented. Confirm the license before publishing a release. |

Phase 1 covers the suggested first PR and proves the core behavior across the dashboard, management API, MCP transport, and REST upstream. Individual identities, persistent approvals, deployment across replicas, and production networking belong to follow-up design.

## Runtime and repository

```mermaid
flowchart LR
  Operator --> Dashboard[Static dashboard]
  Client[MCP client] --> Auth[Bearer and rate limit]
  Dashboard --> Admin[Management REST API]
  Auth --> MCP[SDK Streamable HTTP]
  Admin --> Catalog[Import and approval catalog]
  MCP --> Catalog
  MCP --> Orders[Separate loopback Orders HTTP listener]
  MCP --> Audit[Invocation audit and metrics]
  Admin --> Audit
```

The Spring Boot application is one process with a management controller and an MCP SDK servlet. Upload validation builds a candidate catalog before acquiring the catalog lock. A valid candidate replaces the current catalog in one synchronized step. An equivalent executable route retains its approval and registered tool. An omitted route loses both, so a later import requires a fresh approval. Tool invocations check approval immediately before starting the upstream call. Revocation prevents new calls. A call admitted before revocation may finish. The fixture listens on a different ephemeral loopback port and runs in the same JVM for a one-command demo.

```text
apibridge/
  .github/workflows/ci.yml          Java 21 verification
  docs/architecture.md             Proposal, threat model and decisions
  docs/mcp-contract.md             MCP behavior and tool mapping
  compose.yaml                     Loopback-published container demo
  scripts/                         Local launch, smoke tests and latency measurements
  src/main/java/dev/apibridge/
    admin/                         Management endpoints and problem responses
    catalog/                       Import, policy and approval state
    execution/                     Argument checks, HTTP execution and audit
    mcp/                           SDK transport and tool registration
    security/                      Loopback and separate bearer authorization
    demo/                          Synthetic Orders HTTP fixture
  src/main/resources/
    demo/orders.openapi.json       Bundled upstream OpenAPI contract
    static/openapi.yaml            Canonical management OpenAPI contract
    static/                        Same-origin dashboard
  src/test/                        Unit and HTTP integration tests
```

## Decision record

| Decision | Rationale and consequence |
| --- | --- |
| Java 21, Spring Boot 3.5, SDK 1.1 Streamable HTTP | Use the SDK servlet and real SDK client on the 2025-11-25 protocol family. Keep Spring MVC for management and static assets. There is no LLM dependency. [Spring Boot system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html) · [MCP transport specification](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) · [MCP Java SDK releases](https://github.com/modelcontextprotocol/java-sdk/releases) |
| OpenAPI-first management and upstream contracts | Serve the checked-in management specification directly. Parse bundled and uploaded JSON with the same size, nesting, and reference checks before handing the JSON tree to Swagger Parser. Contract and integration tests cover the runnable behavior. [Swagger Parser](https://github.com/swagger-api/swagger-parser) |
| Fixed fixture operation policy | Import lists the operations declared in the contract. Only the two application-owned Orders GET paths with their expected operation IDs and parameter shapes can be approved. Tool names derive from the fixed source and operation ID. Curated MCP descriptions keep upstream text out of model-facing instructions. |
| In-memory state and static browser assets | Catalog, counters, per-client quotas, and the latest 100 tool executions live in one process. Replicas would have independent state and quotas. A page with HTML, CSS, and JavaScript calls the same management API available to other clients. |
| Separate bearer credentials | One operator bearer protects management routes. Distinct caller bearers protect MCP. Each client ID has its own fixed 60-second window and a configured request quota. The bootstrap script generates both. The dashboard retains its entered operator credential in memory for the open page. The fixture uses a third random credential, generated and retained server-side. |

## Threat model

| Boundary | Control |
| --- | --- |
| Browser or other local client → APIBridge | The native demo binds to and accepts peers only on IPv4 loopback. Compose binds inside its private network and publishes to IPv4 loopback on the host. Both check the numeric loopback Host header and any Origin header. The dashboard uses same-origin requests and a restrictive CSP. Bearers are scope-specific. No CORS or browser-persisted credentials. |
| OpenAPI document → catalog | The upload endpoint accepts uncompressed OpenAPI 3.0 JSON up to 64 KiB and 64 nesting levels. Duplicate keys, trailing bytes other than JSON whitespace, and all `$ref` and `$dynamicRef` keys are rejected. Swagger parses the JSON tree directly without running its resolver. A rejected upload leaves the current catalog and approval untouched. |
| Catalog → discovery and execution | Approval and the exact GET allowlist are both required. The POST fixture operation is visible as ineligible. MCP names and input schemas come from the mapped operation, and descriptions come from application-owned text. |
| Tool arguments → upstream | Only known string parameters are accepted. IDs use a restricted single-segment alphabet and query values are percent-encoded. Scheme, IP, port, method, and headers are constructed internally. A 16 KiB MCP request cap bounds protocol payloads. |
| Bridge → Orders | HTTP is restricted to the in-process fixture on numeric IPv4 loopback. The client disables redirects and proxies, sets a one-second connection timeout and a two-second total deadline, and caps response bodies at 16 KiB. The fixture's bearer is attached internally. |
| Orders → MCP and audit | Only a successful JSON object can become structured content. Treat all values as untrusted data. Map upstream failures to fixed messages. Audit only the server-generated request ID, completion time, client ID, tool, outcome, and elapsed milliseconds. The request ID also appears in the HTTP response, MCP result metadata, and outbound fixture request. The SDK enforces protocol-level failures before a tool handler is entered. |

Production deployment needs TLS, identity and credential rotation, shared state and quotas across replicas, and explicit egress enforcement. Any future configurable target must pass scheme/authority validation, DNS/IP checks at connection time against rebinding, and egress controls covering private, link-local, loopback, and metadata addresses. Redirects should stay disabled. The Compose profile permits bridge-network peers and depends on the loopback port publication and a trusted Docker host. Keep the container mode off in native runs. Both launch modes are scoped to a single trusted development machine.
