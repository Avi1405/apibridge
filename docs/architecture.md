# APIBridge architecture

The MIT-licensed v0.1.0 MVP is released. Development for v0.2.0 adds import preview and conditional apply, source-scoped catalogs, and the trusted Inventory vertical slice. The [project tracker](https://github.com/Avi1405/Avi1405.github.io/issues/1) records the MVP acceptance criteria.

[Portfolio issue and MVP acceptance criteria](https://github.com/Avi1405/Avi1405.github.io/issues/1)

## Product and delivery

An operator selects Orders or Inventory, imports the bundled contract or previews and applies compatible OpenAPI 3.0 JSON, approves an eligible read route, and connects an MCP client. The client discovers approved tools and calls them with an order ID or SKU and an optional tag. The dashboard shows the outcome in the invocation audit. Approval starts empty on every restart.

| Phase | Scope | Exit criterion |
| --- | --- | --- |
| 1 · Working slice | Dedicated Maven project, management OpenAPI, bundled Orders OpenAPI import, explicit approval and revocation, official MCP Java SDK over HTTP, fixed local Orders API, authenticated dashboard, bounded audit, GitHub Actions | A clean build runs an SDK client through discovery and invocation. Tests cover authorization, policy denial, argument encoding, and common upstream failures. |
| 2 · Generalize contracts | Bounded OpenAPI 3.x uploads, offline reference policy, multiple locally configured read-only routes, supported parameter constraints and collision checks | Operators can onboard another trusted read-only contract. Invalid, oversized, ambiguous, and unsupported imports fail atomically. |
| 3 · Operational readiness | Per-client rate limits, correlation across boundaries, metrics, Docker Compose, measured behavior and release notes | A concurrent test exercises configured limits. The demo runs from Compose. Operating assumptions and measurement conditions are documented. Confirm the license before publishing a release. |

The table records the original MVP delivery plan. The released slice proves the core behavior across the dashboard, management API, MCP transport, and REST upstream. Bounded Orders uploads and operational readiness are complete. Additional upstream types, individual identities, persistent approvals, deployment across replicas, and production networking belong to follow-up design.

The [v0.2.0 development roadmap](roadmap.md) breaks the next phase into small, independently reviewable feature PRs.

## Runtime and repository

```mermaid
flowchart LR
    Operator["Operator"] --> Browser["Static dashboard"]
    Browser --> Access
    Client["MCP client"] --> Access

    subgraph JVM["One Java 21 process"]
        subgraph App["Application HTTP listener"]
            Access["LocalAccessFilter"]
            Admin["AdminController"]
            SDK["BridgeToolServer / MCP SDK"]
        end
        Parser["FixtureContract"]
        Catalog["OperationCatalog"]
        Execution["ToolExecution"]
        Upstream["FixtureUpstream"]
        Observability["InvocationAudit and BridgeMetrics"]
        Fixture["Orders and Inventory / separate loopback listeners"]

        Access --> Admin
        Access --> SDK
        Access --> Observability
        Admin --> Catalog
        Admin --> SDK
        Admin --> Observability
        Catalog --> Parser
        SDK --> Catalog
        SDK --> Execution
        Execution --> Catalog
        Execution --> Upstream
        Execution --> Observability
        Upstream --> Fixture
    end
```

The Spring Boot application is one process with a management controller and an MCP SDK servlet. Upload validation builds a candidate catalog before acquiring the catalog lock. Preview uses the same parser and computes projected approvals and revocations against the catalog under that lock. It returns the catalog revision and an HMAC-SHA256 token over that revision and the SHA-256 digest of the exact uploaded bytes. The key is generated at process startup, and no candidate documents or preview sessions are retained. Catalog imports and effective approval changes advance the opaque revision. Conditional replacement checks both values within the synchronized state change, so neither stale state nor a substituted document can change approvals. An equivalent executable route retains its approval and registered tool. An omitted route loses both, so a later import requires a fresh approval. Tool invocations check approval immediately before starting the upstream call. Revocation prevents new calls. A call admitted before revocation may finish. Each fixture runs on its own ephemeral loopback port in the same JVM.


## Source and operation identity

The application configures `orders` and `inventory` as built-in sources. For local testing it can configure
up to seven additional names for the same trusted Orders fixture through
`APIBRIDGE_ADDITIONAL_ORDERS_SOURCES` (for example, `orders-sandbox`). Source IDs are
unique lowercase identifiers. Each name has a separate catalog, approvals, and preview
revision. The source ID and OpenAPI operation ID together identify an operation. MCP
tool names encode that pair as `<sourceId>_<operationId>`. Source IDs exclude underscores,
so namespace boundaries are unambiguous. The default tools retain their existing names.

Operators can discover the configured IDs at `GET /api/v1/sources` and pass
`?sourceId=orders-sandbox` to the import, preview, operations, and approval endpoints.
Omitting the parameter selects `orders` and preserves existing response shapes. The dashboard
uses the source list to select a catalog and clears import previews when switching sources. MCP clients discover the approved tools across configured sources.
A tool checks the catalog of the source that registered it before invoking the upstream.

Additional Orders namespaces share the Orders fixture. Inventory has a separate numeric loopback
origin, bearer, and route schema. The approved route selects its upstream from a fixed application
mapping. The two sources share operator and client authentication, client quotas, metrics, and the
invocation audit feed. Contract metadata cannot add a source or select an origin.

## Discovery and invocation sequence

The operator imports the contract and approves the operation through the management API. The MCP caller then discovers the tools and invokes one with its own bearer token. Rejection paths terminate before the upstream call.

```mermaid
sequenceDiagram
    actor Operator
    actor Client as MCP client
    participant Admin as Management API
    participant Catalog as Catalog and tool registry
    participant Filter as Auth and quota filter
    participant Exec as MCP handler and execution policy
    participant Fixture as Local fixture API
    participant Audit as Audit and metrics

    Operator->>Admin: Import OpenAPI and approve GET operation
    Admin->>Catalog: Validate candidate and register approved tool
    Catalog-->>Admin: Current catalog and approval state
    Admin-->>Operator: HTTP 200
    Client->>Filter: tools/list
    Filter->>Catalog: Authorized discovery
    Catalog-->>Client: Approved tool definitions
    Client->>Filter: tools/call with arguments
    alt Invalid token or quota exhausted
        Filter-->>Client: HTTP 401 or 429
    else Authenticated and within quota
        Filter->>Exec: Client ID and generated request ID
        Exec->>Catalog: Validate arguments and recheck approval
        alt Operation unavailable or invalid arguments
            Exec->>Audit: Record rejection
            Exec-->>Client: Sanitized MCP tool error
        else Approved and valid
            Exec->>Fixture: GET with encoded parameters and request ID
            Fixture-->>Exec: HTTP response
            Exec->>Audit: Record outcome and duration
            Exec-->>Client: Structured result or tool error
        end
    end
```

The request ID connects the MCP result metadata, HTTP response, outbound request, and operator audit. The quota filter counts authenticated MCP POST requests, including initialization and discovery.

## Repository structure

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
    demo/                          Synthetic Orders and Inventory HTTP fixtures
  src/main/resources/
    demo/*.openapi.json            Bundled upstream OpenAPI contracts
    static/openapi.yaml            Canonical management OpenAPI contract
    static/                        Same-origin dashboard
  src/test/                        Unit and HTTP integration tests
```

## Decision record

| Decision | Rationale and consequence |
| --- | --- |
| Java 21, Spring Boot 3.5, SDK 1.1 Streamable HTTP | Use the SDK servlet and real SDK client on the 2025-11-25 protocol family. Keep Spring MVC for management and static assets. There is no LLM dependency. [Spring Boot system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html) · [MCP transport specification](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) · [MCP Java SDK releases](https://github.com/modelcontextprotocol/java-sdk/releases) |
| OpenAPI-first management and upstream contracts | Serve the checked-in management specification directly. Parse bundled and uploaded JSON with the same size, nesting, and reference checks before handing the JSON tree to Swagger Parser. Contract and integration tests cover the runnable behavior. [Swagger Parser](https://github.com/swagger-api/swagger-parser) |
| Fixed fixture operation policy | Import lists the operations declared in the contract. Each source permits only application-owned GET paths with their expected operation IDs, parameter shapes, and response schemas. The same fixed output schema is advertised through MCP and enforced at the upstream boundary. Tool names derive from the fixed source and operation ID. Curated MCP descriptions keep upstream text out of model-facing instructions. |
| Document-bound imports | An opaque catalog revision changes on successful replacement and effective approval changes. A server-issued HMAC token binds the exact uploaded bytes to that revision. Validation runs before locking, then preview or conditional apply evaluates the catalog under the same lock. A stale revision returns `409 CATALOG_CHANGED`, a mismatched token returns `409 PREVIEW_MISMATCH`, and an incomplete header pair returns `400 PREVIEW_REQUIRED`. Direct API imports can omit both headers. |
| In-memory state and static browser assets | Catalog, counters, per-client quotas, and the latest 100 tool executions live in one process. Replicas would have independent state and quotas. A page with HTML, CSS, and JavaScript calls the same management API available to other clients. |
| Separate bearer credentials | One operator bearer protects management routes. Distinct caller bearers protect MCP. Each client ID has its own fixed 60-second window and a configured request quota. The bootstrap script generates both. The dashboard retains its entered operator credential in memory for the open page. The fixture uses a third random credential, generated and retained server-side. |

## Threat model

| Boundary | Control |
| --- | --- |
| Browser or other local client → APIBridge | The native demo binds to and accepts peers only on IPv4 loopback. Compose binds inside its private network and publishes to IPv4 loopback on the host. Both check the numeric loopback Host header and any Origin header. The dashboard uses same-origin requests and a restrictive CSP. Bearers are scope-specific. No CORS or browser-persisted credentials. |
| OpenAPI document → catalog | The preview and upload endpoints accept uncompressed OpenAPI 3.0 JSON up to 64 KiB and 64 nesting levels. Duplicate keys, trailing bytes other than JSON whitespace, all `$ref` and `$dynamicRef` keys, and incompatible input or response schemas are rejected. Swagger parses the JSON tree directly without running its resolver. Preview is read-only. Invalid uploads, stale revisions and document substitutions preserve the catalog and approvals. |
| Catalog → discovery and execution | Approval and the exact GET allowlist are both required. The POST fixture operation is visible as ineligible. MCP names and input schemas come from the mapped operation, and descriptions come from application-owned text. |
| Tool arguments → upstream | Only known string parameters are accepted. IDs use a restricted single-segment alphabet and query values are percent-encoded. Scheme, IP, port, method, and headers are constructed internally. A 16 KiB MCP request cap bounds protocol payloads. |
| Bridge → fixture | HTTP is restricted to the route’s in-process fixture on its dedicated numeric IPv4 loopback port. The client disables redirects and proxies, sets a one-second connection timeout and a two-second total deadline, and caps response bodies at 16 KiB. The fixture's bearer is attached internally. |
| Fixture → MCP and audit | Successful JSON objects must satisfy the route-specific closed output schema before becoming structured content. Required fields, types, nonnegative integer amounts and unexpected fields are checked. Treat all values as untrusted data. Map upstream failures to fixed messages. Audit only the server-generated request ID, completion time, client ID, tool, outcome, and elapsed milliseconds. The request ID also appears in the HTTP response, MCP result metadata, and outbound fixture request. The SDK enforces protocol-level failures before a tool handler is entered. |

Production deployment needs TLS, identity and credential rotation, shared state and quotas across replicas, and explicit egress enforcement. Any future configurable target must pass scheme/authority validation, DNS/IP checks at connection time against rebinding, and egress controls covering private, link-local, loopback, and metadata addresses. Redirects should stay disabled. The Compose profile permits bridge-network peers and depends on the loopback port publication and a trusted Docker host. Keep the container mode off in native runs. Both launch modes are scoped to a single trusted development machine.


## Technical discussion

Use the following points to explain the design and its tradeoffs in an engineering interview.

| Topic | Implementation and tradeoff |
| --- | --- |
| API-first integration | The management API is checked in as OpenAPI and serves its own contract. Swagger Parser produces operation metadata, then the application applies fixture-specific execution rules. This keeps protocol mapping testable as the supported subset evolves. |
| Approval consistency | `OperationCatalog` validates uploads before the synchronized replacement. The revision and server-issued token protect against concurrent catalog changes and substitution of the reviewed document. Equivalent routes retain approval, and removed routes are deregistered. The handler rechecks approval before execution to protect against stale discovery results. |
| SSRF and input validation | The approved metadata supplies a fixed application-owned method and path. The HTTP client builds requests against a configured numeric loopback origin, percent-encodes parameters, disables redirects, and bounds time and response bytes. OpenAPI references are rejected before parser resolution. |
| Concurrency and quotas | Each authenticated client has an independent synchronized fixed 60-second window. This makes the limit deterministic in a single process, with possible bursts at window boundaries. A shared rate limiter or sliding window would be a natural extension for multiple replicas. |
| Observability | A server-generated UUID follows the invocation across HTTP, MCP metadata, and audit storage. The audit is bounded at 100 events, and cumulative counters capture outcomes and request rejections. Persistent observability would require durable storage and an external metrics backend. |
| Deployment | Maven and Compose start the same service and fixture. Compose uses host loopback publication and a separate container-network boundary. Persistent approvals, TLS, delegated identity, and shared quotas are future production concerns. |

### Verification evidence

- The integration suite exercises the SDK over real HTTP, with explicit tests for rejected uploads preserving approvals, MCP tool revocation, bounded responses, and sanitized upstream failures.
- The concurrent quota test sends eight calls from a client with three remaining POSTs. Three calls succeed, five return HTTP 429, and another client retains its independent quota.
- The initial Compose run exposed a startup connection reset. A bounded readiness retry and container log capture resolved the race, and the Compose smoke test passed on the merged main branch.
- Chrome end-to-end verification confirmed that preview preserves both approvals, rejects stale application after another operator session changes an approval, and removes only the planned route on a fresh apply. Malformed JSON left the remaining approval intact, and an MCP smoke client discovered and invoked the retained tool. [PR #4 review and verification](https://github.com/Avi1405/apibridge/pull/4)
- Regression coverage also rejects a different document or missing preview header, incompatible response declarations, and upstream objects that violate the advertised output schema. A rejected conditional import leaves the approved tool registry intact.

[Integration tests](../src/test/java/dev/apibridge/execution/) · [Benchmark methodology](benchmark.md) · [GitHub Actions](https://github.com/Avi1405/apibridge/actions/workflows/ci.yml)
