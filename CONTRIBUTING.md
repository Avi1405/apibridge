# Contributing

Use Java 21 and Maven 3.9 or later. Run the full suite before opening a pull request.

```sh
mvn --batch-mode verify
```

Start the demo with `./scripts/demo.sh` and verify the management and MCP workflows with `./scripts/verify-demo.sh`. Use the launcher tokens in the verification shell. To test the container distribution, use `./scripts/demo.sh --compose` and run the same verification script.

Update [the management OpenAPI contract](src/main/resources/static/openapi.yaml) before changing an endpoint and [the MCP contract](docs/mcp-contract.md) before changing tool discovery, inputs, or error behavior. Use the synthetic fixture and test credentials in test cases. Keep execution limited to explicitly approved, locally configured read operations. Include a regression case when changing upload policy, credentials, limits, or upstream handling.

Summarize the behavior, verification commands, and any changed constraints in the pull request. Contributions are distributed under the project’s [MIT license](LICENSE).
