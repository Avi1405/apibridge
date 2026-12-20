# Local demo measurements

Measured in two sequential runs on macOS 15.0 arm64 with Temurin 21.0.13.1 and Python 3.12.6. APIBridge and the synthetic Orders API ran in the same JVM on separate loopback listeners. The Python client reused one HTTP connection per tool. Timing covers the MCP HTTP round trip and decoding. Each tool used ten warm-up requests, excluded from the reported sample.

| Run | Tool | Measured calls | Errors | Median | p95 | Maximum |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Development checkout | `orders_getOrder` | 50 | 0 | 5.62 ms | 8.26 ms | 9.29 ms |
| Development checkout | `orders_getOrderStatus` | 25 | 0 | 2.01 ms | 2.96 ms | 3.01 ms |
| Clean checkout | `orders_getOrder` | 50 | 0 | 2.14 ms | 2.74 ms | 3.16 ms |
| Clean checkout | `orders_getOrderStatus` | 25 | 0 | 1.61 ms | 2.02 ms | 2.12 ms |

The details tool ran first in each run. These are observations from a local synthetic workload. The p95 is calculated using the nearest-rank method.

A separate call for `A-999` returned `ORDER_NOT_FOUND`, which appeared in cumulative metrics. The concurrent integration test uses a five-POST quota and spends two POSTs on the MCP handshake. Of eight simultaneous calls from one client, three succeed and five receive HTTP 429. A second client's call still succeeds.

## Reproduce

Start a fresh demo, then set the printed operator and tool tokens in the verification shell.

```sh
./scripts/verify-demo.sh
./scripts/mcp-smoke.py --warmup 10 --samples 50
./scripts/mcp-smoke.py --tool getOrderStatus --warmup 10 --samples 25
./scripts/mcp-smoke.py --order-id A-999
```

The last command should exit with status 1 and show `ORDER_NOT_FOUND`. With the default quota, the commands fit in one client window on a fresh instance. Reports from the client count MCP tool errors. Transport errors end the run with a nonzero exit.
