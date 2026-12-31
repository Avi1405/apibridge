package dev.apibridge.execution;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.apibridge.catalog.FixtureRoute;
import dev.apibridge.mcp.McpRequest;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "apibridge.admin-token=" + ApiBridgeIntegrationTest.ADMIN,
        "apibridge.tool-token=" + ApiBridgeIntegrationTest.TOOL,
        "apibridge.additional-orders-sources=orders-sandbox"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ApiBridgeIntegrationTest {
    static final String ADMIN = "test_admin_1111111111111111111111111111";
    static final String TOOL = "test_tool_22222222222222222222222222222";
    private static final String TOOL_NAME = "orders_getOrder";
    private static final String OPERATIONS = "/api/v1/operations";
    private static final String APPROVAL = OPERATIONS + "/getOrder/approval";
    private static final String UPLOAD = "/api/v1/imports/openapi";
    private static final String PREVIEW = UPLOAD + "/preview";
    private static final int UPLOAD_LIMIT = 64 * 1024;

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper json;

    @MockitoSpyBean
    FixtureUpstream upstream;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void operatorApprovesAndRevokesARealMcpCall() throws Exception {
        assertThat(body(admin("GET", OPERATIONS, null)).path("imported").asBoolean()).isFalse();
        assertThat(admin("PUT", APPROVAL, "{\"approved\":true}").statusCode()).isEqualTo(404);

        try (var mcp = connect()) {
            assertThat(mcp.listTools().tools()).isEmpty();
            assertThatThrownBy(() -> mcp.callTool(call(TOOL_NAME, Map.of("orderId", "A-100"))))
                    .isInstanceOf(McpError.class);

            JsonNode catalog = body(admin("POST", "/api/v1/imports/demo", null));
            assertThat(catalog.path("imported").asBoolean()).isTrue();
            assertThat(catalog.path("operations")).hasSize(3);
            assertThat(mcp.listTools().tools()).isEmpty();
            var mutation = admin("PUT", OPERATIONS + "/createOrder/approval", "{\"approved\":true}");
            assertThat(mutation.statusCode()).isEqualTo(422);
            assertThat(body(mutation).path("code").asText()).isEqualTo("OPERATION_INELIGIBLE");
            verify(upstream, never()).fetch(any(), any(), any(), any());

            assertThat(body(admin("PUT", APPROVAL, "{\"approved\":true}")).path("approved").asBoolean()).isTrue();
            assertThat(admin("PUT", APPROVAL, "{\"approved\":true}").statusCode()).isEqualTo(200);
            assertThat(admin("POST", "/api/v1/imports/demo", null).statusCode()).isEqualTo(200);
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            var schema = mcp.listTools().tools().getFirst().inputSchema();
            assertThat(schema.required()).containsExactly("orderId");
            assertThat(schema.properties()).containsOnlyKeys("orderId", "tag");
            assertThat(schema.additionalProperties()).isFalse();
            JsonNode outputSchema = json.valueToTree(mcp.listTools().tools().getFirst().outputSchema());
            assertThat(outputSchema.path("required")).isEqualTo(json.readTree("[\"id\",\"status\",\"totalCents\"]"));
            assertThat(outputSchema.path("properties").path("totalCents").path("type").asText()).isEqualTo("integer");
            assertThat(outputSchema.path("additionalProperties").asBoolean()).isFalse();

            for (Map<String, Object> invalid : List.<Map<String, Object>>of(Map.of(), Map.of("orderId", 42),
                    Map.of("orderId", "A/100"), Map.of("orderId", ".."),
                    Map.of("orderId", "http://example.invalid"), Map.of("orderId", "A-100", "tag", "bad\n"),
                    Map.of("orderId", "A-100", "host", "example.invalid"),
                    Map.of("orderId", "A-100", "headers", Map.of("Authorization", "custom")))) {
                var rejected = mcp.callTool(call(TOOL_NAME, invalid));
                assertThat(rejected.isError()).isTrue();
                assertThat(((TextContent) rejected.content().getFirst()).text()).startsWith("INVALID_ARGUMENTS:");
            }
            verify(upstream, never()).fetch(any(), any(), any(), any());

            String tag = "QA + café & priority=1 #?";
            var result = mcp.callTool(call(TOOL_NAME, Map.of("orderId", "A-100", "tag", tag)));
            assertThat(result.isError()).isFalse();
            JsonNode order = json.valueToTree(result.structuredContent());
            assertThat(order).isEqualTo(json.readTree("""
                    {"id":"A-100","status":"SHIPPED","totalCents":4999,"tag":"QA + café & priority=1 #?"}
                    """));

            var missing = mcp.callTool(call(TOOL_NAME, Map.of("orderId", "A-999")));
            assertThat(missing.isError()).isTrue();
            assertThat(((TextContent) missing.content().getFirst()).text()).startsWith("ORDER_NOT_FOUND:");

            var events = admin("GET", "/api/v1/audit", null);
            assertThat(events.body()).doesNotContain(tag, ADMIN, TOOL, "A-100", "totalCents", "Authorization");
            JsonNode audit = body(events).path("events");
            assertThat(audit).hasSize(10);
            assertThat(audit.get(0).path("outcome").asText()).isEqualTo("ORDER_NOT_FOUND");
            assertThat(audit.get(1).path("outcome").asText()).isEqualTo("SUCCESS");
            assertThat(audit.get(1).path("invocationId").asText()).isNotBlank();

            assertThat(admin("PUT", APPROVAL, "{\"approved\":false}").statusCode()).isEqualTo(200);
            assertThat(mcp.listTools().tools()).isEmpty();
            assertThatThrownBy(() -> mcp.callTool(call(TOOL_NAME, Map.of("orderId", "A-100"))))
                    .isInstanceOf(McpError.class);
            verify(upstream, times(2)).fetch(any(), any(), any(), any());
        }
    }

    @Test
    void enforcesCredentialSeparationAndLoopbackOrigin() throws Exception {
        assertThat(send("GET", OPERATIONS, null, null, null).statusCode()).isEqualTo(401);
        var denied = send("POST", "/api/v1/imports/demo", TOOL, null, null);
        assertThat(denied.statusCode()).isEqualTo(401);
        assertThat(denied.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(body(denied).path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(send("POST", "/mcp", ADMIN, "{}", null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/mcp", "unknown", "{}", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", OPERATIONS, ADMIN, null, "https://example.invalid").statusCode()).isEqualTo(403);
        assertThat(send("POST", "/mcp", TOOL, "{}", "https://example.invalid").statusCode()).isEqualTo(403);
        assertThat(send("GET", OPERATIONS, ADMIN, null, origin()).statusCode()).isEqualTo(200);
        assertThat(send("GET", OPERATIONS + ";alias", ADMIN, null, null).statusCode()).isEqualTo(403);
        var alternate = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/")).GET().build();
        assertThat(http.send(alternate, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        verify(upstream, never()).fetch(any(), any(), any(), any());
    }

    @Test
    void servesTheConsoleAndValidatesTheManagementAndMcpRequestBoundaries() throws Exception {
        var page = send("GET", "/", null, null, null);
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.headers().firstValue("Content-Security-Policy")).hasValueSatisfying(value ->
                assertThat(value).contains("frame-ancestors 'none'"));
        assertThat(page.body()).contains("Developer console", "source-id").doesNotContain(ADMIN, TOOL);
        assertThat(send("GET", "/dashboard.js", null, null, null).statusCode()).isEqualTo(200);

        var spec = send("GET", "/openapi.yaml", null, null, null);
        assertThat(spec.statusCode()).isEqualTo(200);
        var parsed = new io.swagger.v3.parser.OpenAPIV3Parser().readContents(spec.body());
        assertThat(parsed.getMessages()).isEmpty();
        assertThat(parsed.getOpenAPI().getPaths()).containsOnlyKeys(
                OPERATIONS, OPERATIONS + "/{operationId}/approval", "/api/v1/imports/demo", UPLOAD, PREVIEW,
                "/api/v1/audit", "/api/v1/metrics", "/api/v1/sources");
        assertThat(parsed.getOpenAPI().getPaths().get(UPLOAD).getPost().getResponses())
                .containsKeys("200", "400", "401", "403", "409", "413", "415", "422", "500");
        assertThat(parsed.getOpenAPI().getPaths().get(UPLOAD).getPost().getParameters())
                .extracting(parameter -> parameter.getName())
                .containsExactlyInAnyOrder("X-APIBridge-Catalog-Revision", "X-APIBridge-Preview-Token",
                        "sourceId");
        var sourceParameter = parsed.getOpenAPI().getComponents().getParameters().get("SourceId");
        assertThat(sourceParameter.getName()).isEqualTo("sourceId");
        assertThat(sourceParameter.getSchema().getDefault()).isEqualTo("orders");
        assertThat(parsed.getOpenAPI().getPaths().get(PREVIEW).getPost().getResponses())
                .containsKeys("200", "400", "401", "403", "413", "415", "422", "500");
        assertThat(parsed.getOpenAPI().getComponents().getSchemas().get("ImportPreview").getRequired())
                .contains("catalogRevision", "previewToken");

        for (String invalid : new String[]{"", "{", "{}", "{\"approved\":\"true\"}",
                "{\"approved\":true,\"approved\":false}", "{\"approved\":true} {}"}) {
            var bad = admin("PUT", APPROVAL, invalid);
            assertThat(bad.statusCode()).isEqualTo(400);
            assertThat(body(bad).path("code").asText()).isEqualTo("INVALID_APPROVAL");
        }
        assertThat(admin("PUT", APPROVAL, " ".repeat(1025)).statusCode()).isEqualTo(413);
        var unsupported = send("PUT", APPROVAL, ADMIN, null, null);
        assertThat(unsupported.statusCode()).isEqualTo(415);
        assertThat(body(unsupported).path("code").asText()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");

        var oversized = send("POST", "/mcp", TOOL, " ".repeat(16385), null);
        assertThat(oversized.statusCode()).isEqualTo(413);
        verify(upstream, never()).fetch(any(), any(), any(), any());
    }

    @Test
    void acceptsAnUploadAtTheByteLimitAndKeepsApprovalForTheEquivalentFixtureRoute() throws Exception {
        String fixture = ordersSpec();
        String exactLimit = fixture + " ".repeat(UPLOAD_LIMIT - fixture.getBytes(StandardCharsets.UTF_8).length);
        var uploaded = admin("POST", UPLOAD, exactLimit);
        assertThat(uploaded.statusCode()).isEqualTo(200);
        assertThat(body(uploaded).path("imported").asBoolean()).isTrue();

        try (var mcp = connect()) {
            assertThat(mcp.listTools().tools()).isEmpty();
            assertThat(admin("PUT", APPROVAL, "{\"approved\":true}").statusCode()).isEqualTo(200);
            var exposed = mcp.listTools().tools();
            assertThat(exposed).extracting(Tool::name).containsExactly(TOOL_NAME);

            String replacement = fixture.replace("createOrder", "deleteOrder").replace("\"post\"", "\"delete\"")
                    .replace("\"paths\":", """
                            "servers": [{"url": "https://example.invalid"}],
                            "paths":
                            """);
            var result = admin("POST", UPLOAD, replacement);
            assertThat(result.statusCode()).isEqualTo(200);
            JsonNode catalog = body(result);
            assertThat(catalog.path("operations")).hasSize(3);
            assertThat(catalog.path("operations")).anySatisfy(operation -> {
                assertThat(operation.path("operationId").asText()).isEqualTo("deleteOrder");
                assertThat(operation.path("method").asText()).isEqualTo("DELETE");
                assertThat(operation.path("eligible").asBoolean()).isFalse();
                assertThat(operation.path("approved").asBoolean()).isFalse();
            });
            assertThat(catalog.path("operations")).anySatisfy(operation -> {
                assertThat(operation.path("operationId").asText()).isEqualTo("getOrder");
                assertThat(operation.path("approved").asBoolean()).isTrue();
            });
            assertThat(body(admin("POST", "/api/v1/imports/demo", null))).isEqualTo(catalog);
            assertThat(mcp.listTools().tools()).isEqualTo(exposed);
            assertApprovedToolStillWorks(mcp);
        }
    }

    @Test
    void malformedAndIncompatibleUploadsLeaveCatalogAndMcpApprovalIntact() throws Exception {
        JsonNode catalog = approveDemo();
        String fixture = ordersSpec();
        var invalidUploads = List.of(
                new RejectedUpload("", 400, "INVALID_JSON"),
                new RejectedUpload("{", 400, "INVALID_JSON"),
                new RejectedUpload(fixture + "{}", 400, "INVALID_JSON"),
                new RejectedUpload(fixture.replace("\"openapi\":", "\"openapi\":\"3.0.3\",\"openapi\":"), 400, "INVALID_JSON"),
                new RejectedUpload("[".repeat(65) + "0" + "]".repeat(65), 400, "INVALID_JSON"),
                new RejectedUpload(fixture.replace("3.0.3", "3.1.0"), 422, "INVALID_OPENAPI"),
                new RejectedUpload(fixture.replace("createOrder", "getOrder"), 422, "INVALID_OPENAPI"),
                new RejectedUpload(fixture.replace("/orders/{orderId}", "/different/{orderId}"), 422, "INVALID_OPENAPI"),
                new RejectedUpload(fixture.replace("\"maxLength\": 64", "\"maxLength\": 512"), 422, "INVALID_OPENAPI"),
                new RejectedUpload(fixture.replace("\"description\": \"Synthetic order\"",
                        "\"$ref\": \"https://example.invalid/schema.json\""), 422, "INVALID_OPENAPI"),
                new RejectedUpload(fixture.replace("\"description\": \"Synthetic order\"",
                        "\"$dynamicRef\": \"#/components/schemas/Order\""), 422, "INVALID_OPENAPI"));

        try (var mcp = connect()) {
            var approvedTools = mcp.listTools().tools();
            assertThat(approvedTools).extracting(Tool::name).containsExactly(TOOL_NAME);
            for (RejectedUpload invalid : invalidUploads) {
                var result = admin("POST", UPLOAD, invalid.body());
                assertRejectedUpload(result, invalid.status(), invalid.code(), catalog);
                assertThat(mcp.listTools().tools()).isEqualTo(approvedTools);
            }
            assertApprovedToolStillWorks(mcp);
        }
    }

    @Test
    void oversizedAndUnauthorizedUploadsLeaveCatalogAndMcpApprovalIntact() throws Exception {
        JsonNode catalog = approveDemo();
        String fixture = ordersSpec();
        byte[] oversized = new byte[UPLOAD_LIMIT + 1];
        Arrays.fill(oversized, (byte) ' ');

        try (var mcp = connect()) {
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertRejectedUpload(upload(ADMIN, "application/json", null, HttpRequest.BodyPublishers.ofByteArray(oversized)),
                    413, "CONTRACT_TOO_LARGE", catalog);
            var unknownLength = HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(oversized));
            assertThat(unknownLength.contentLength()).isEqualTo(-1);
            assertRejectedUpload(upload(ADMIN, "application/json", null, unknownLength),
                    413, "CONTRACT_TOO_LARGE", catalog);
            assertRejectedUpload(upload(ADMIN, "text/plain", null, HttpRequest.BodyPublishers.ofString(fixture)),
                    415, "UNSUPPORTED_MEDIA_TYPE", catalog);
            assertRejectedUpload(upload(ADMIN, "application/json", "gzip", HttpRequest.BodyPublishers.ofString(fixture)),
                    415, "UNSUPPORTED_MEDIA_TYPE", catalog);
            assertRejectedUpload(send("POST", UPLOAD, null, fixture, null), 401, "UNAUTHORIZED", catalog);
            assertRejectedUpload(send("POST", UPLOAD, TOOL, fixture, null), 401, "UNAUTHORIZED", catalog);
            assertRejectedUpload(send("POST", UPLOAD, ADMIN, fixture, "https://example.invalid"),
                    403, "LOCAL_ACCESS_REQUIRED", catalog);
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertApprovedToolStillWorks(mcp);
        }
    }

    @Test
    void sameOperationIdHasIndependentApprovalsAndToolNamesPerConfiguredSource() throws Exception {
        String sourcesPath = "/api/v1/sources";
        String sandbox = "?sourceId=orders-sandbox";
        String sandboxTool = "orders-sandbox_getOrder";
        String approval = """
                {"approved":true}
                """;
        assertThat(send("GET", sourcesPath, TOOL, null, null).statusCode()).isEqualTo(401);
        assertThat(body(admin("GET", sourcesPath, null)).path("sourceIds"))
                .isEqualTo(json.readTree("[\"orders\",\"inventory\",\"orders-sandbox\"]"));
        var unknown = admin("GET", OPERATIONS + "?sourceId=unconfigured", null);
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(body(unknown).path("code").asText()).isEqualTo("SOURCE_NOT_FOUND");

        JsonNode defaultCatalog = approveDemo();
        assertThat(body(admin("GET", OPERATIONS + "?sourceId=orders", null))).isEqualTo(defaultCatalog);
        assertThat(body(admin("GET", OPERATIONS + sandbox, null)).path("imported").asBoolean()).isFalse();
        assertThat(admin("POST", "/api/v1/imports/demo" + sandbox, null).statusCode()).isEqualTo(200);
        assertThat(body(admin("GET", OPERATIONS + sandbox, null)).path("operations"))
                .noneSatisfy(operation -> assertThat(operation.path("approved").asBoolean()).isTrue());

        try (var mcp = connect()) {
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertThat(body(admin("PUT", APPROVAL + sandbox, approval)).path("toolName").asText())
                    .isEqualTo(sandboxTool);
            assertThat(mcp.listTools().tools()).extracting(Tool::name)
                    .containsExactlyInAnyOrder(TOOL_NAME, sandboxTool);
            assertThat(mcp.callTool(call(sandboxTool, Map.of("orderId", "A-100"))).isError()).isFalse();
            assertThat(body(admin("GET", "/api/v1/audit", null)).path("events").get(0).path("tool").asText())
                    .isEqualTo(sandboxTool);

            var replacement = json.readTree(ordersSpec());
            ((ObjectNode) replacement.path("paths")).remove(FixtureRoute.Kind.DETAILS.path());
            assertThat(admin("POST", UPLOAD + sandbox, replacement.toString()).statusCode()).isEqualTo(200);
            assertThat(body(admin("GET", OPERATIONS, null))).isEqualTo(defaultCatalog);
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertThatThrownBy(() -> mcp.callTool(call(sandboxTool, Map.of("orderId", "A-100"))))
                    .isInstanceOf(McpError.class);
            assertApprovedToolStillWorks(mcp);
        }
    }

    @Test
    void previewCannotCrossSourcesAndOtherSourceChangesDoNotInvalidateIt() throws Exception {
        String sandbox = "?sourceId=orders-sandbox";
        String document = ordersSpec();
        JsonNode original = body(admin("POST", PREVIEW + sandbox, document));
        String revision = original.path("catalogRevision").asText();
        String token = original.path("previewToken").asText();
        assertThat(revision).isNotBlank();
        assertThat(token).matches("[a-f0-9]{64}");

        JsonNode defaultCatalog = approveDemo();
        assertRejectedUpload(applyWithHeaders(document, revision, token), 409, "CATALOG_CHANGED", defaultCatalog);
        var currentDefault = body(admin("POST", PREVIEW, document));
        assertRejectedUpload(applyWithHeaders(document, currentDefault.path("catalogRevision").asText(), token),
                409, "PREVIEW_MISMATCH", defaultCatalog);

        var applied = applyWithHeaders(UPLOAD + sandbox, document, revision, token);
        assertThat(applied.statusCode()).isEqualTo(200);
        assertThat(body(applied).path("operations")).isEqualTo(original.path("operations"));
        assertThat(body(admin("GET", OPERATIONS, null))).isEqualTo(defaultCatalog);
    }

    @Test
    void importsApprovesAndInvokesInventoryWithoutChangingOrders() throws Exception {
        String inventory = "?sourceId=inventory";
        String inventoryTool = "inventory_getStock";
        String approval = """
                {"approved":true}
                """;
        JsonNode orders = approveDemo();
        assertThat(body(admin("GET", OPERATIONS + inventory, null)).path("imported").asBoolean()).isFalse();
        var demo = admin("POST", "/api/v1/imports/demo" + inventory, null);
        assertThat(demo.statusCode()).isEqualTo(200);
        assertThat(body(demo).path("operations")).singleElement().satisfies(operation -> {
            assertThat(operation.path("operationId").asText()).isEqualTo("getStock");
            assertThat(operation.path("approved").asBoolean()).isFalse();
        });
        assertThat(admin("PUT", OPERATIONS + "/getStock/approval", approval).statusCode()).isEqualTo(404);

        try (var mcp = connect()) {
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            var approved = admin("PUT", OPERATIONS + "/getStock/approval" + inventory, approval);
            assertThat(approved.statusCode()).isEqualTo(200);
            assertThat(mcp.listTools().tools()).extracting(Tool::name)
                    .containsExactlyInAnyOrder(TOOL_NAME, inventoryTool);
            var stockTool = mcp.listTools().tools().stream().filter(tool -> tool.name().equals(inventoryTool))
                    .findFirst().orElseThrow();
            assertThat(stockTool.inputSchema().required()).containsExactly("sku");
            assertThat(stockTool.inputSchema().properties()).containsOnlyKeys("sku", "tag");

            String sample;
            try (var input = new ClassPathResource("demo/inventory.openapi.json").getInputStream()) {
                sample = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
            var upload = (ObjectNode) json.readTree(sample);
            upload.putArray("servers").addObject().put("url", "https://example.invalid");
            String document = upload.toString();
            var previewResponse = admin("POST", PREVIEW + inventory, document);
            assertThat(previewResponse.statusCode()).isEqualTo(200);
            var preview = body(previewResponse);
            var apply = applyWithHeaders(UPLOAD + inventory, document, preview.path("catalogRevision").asText(),
                    preview.path("previewToken").asText());
            assertThat(apply.statusCode()).isEqualTo(200);

            var inventoryCatalog = body(admin("GET", OPERATIONS + inventory, null));
            var rejected = admin("POST", UPLOAD + inventory, ordersSpec());
            assertThat(rejected.statusCode()).isEqualTo(422);
            assertThat(body(rejected).path("code").asText()).isEqualTo("INVALID_OPENAPI");
            assertThat(body(admin("GET", OPERATIONS + inventory, null))).isEqualTo(inventoryCatalog);
            assertRejectedUpload(admin("POST", UPLOAD, sample), 422, "INVALID_OPENAPI", orders);

            var stock = mcp.callTool(call(inventoryTool, Map.of("sku", "SKU-100", "tag", "QA + café & review")));
            assertThat(stock.isError()).isFalse();
            assertThat(json.<JsonNode>valueToTree(stock.structuredContent())).isEqualTo(json.readTree("""
                    {"sku":"SKU-100","available":17,"tag":"QA + café & review"}
                    """));
            assertThat(body(admin("GET", "/api/v1/audit", null)).path("events").get(0).path("tool").asText())
                    .isEqualTo(inventoryTool);
            var missing = mcp.callTool(call(inventoryTool, Map.of("sku", "missing")));
            assertThat(missing.isError()).isTrue();
            assertThat(((TextContent) missing.content().getFirst()).text()).startsWith("ITEM_NOT_FOUND:");

            assertThat(admin("PUT", OPERATIONS + "/getStock/approval" + inventory, "{\"approved\":false}").statusCode())
                    .isEqualTo(200);
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertApprovedToolStillWorks(mcp);
        }
    }

    @Test
    void independentlyApprovesBothRoutesAndRevokesOnlyTheRemovedRoute() throws Exception {
        approveDemo();
        String statusApproval = OPERATIONS + "/getOrderStatus/approval";
        try (var client = connect()) {
            assertThat(client.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertThat(admin("PUT", statusApproval, "{\"approved\":true}").statusCode()).isEqualTo(200);
            assertThat(client.listTools().tools()).extracting(Tool::name)
                    .containsExactlyInAnyOrder(TOOL_NAME, "orders_getOrderStatus");
            var statusTool = client.listTools().tools().stream().filter(tool -> tool.name().equals("orders_getOrderStatus"))
                    .findFirst().orElseThrow();
            JsonNode statusSchema = json.valueToTree(statusTool.outputSchema());
            assertThat(statusSchema.path("required")).isEqualTo(json.readTree("[\"id\",\"status\"]"));
            assertThat(statusSchema.path("properties").has("totalCents")).isFalse();
            var status = client.callTool(call("orders_getOrderStatus", Map.of("orderId", "A-101", "tag", "+ &")));
            JsonNode payload = json.valueToTree(status.structuredContent());
            assertThat(payload).isEqualTo(json.readTree("""
                    {"id":"A-101","status":"PROCESSING","tag":"+ &"}
                    """));
            assertThat(body(admin("GET", "/api/v1/audit", null)).path("events").get(0)
                    .path("invocationId").asText()).isEqualTo(status.meta().get(McpRequest.RESULT_KEY));
            var document = json.readTree(ordersSpec());
            ((ObjectNode) document.path("paths")).remove(FixtureRoute.Kind.STATUS.path());
            assertThat(admin("POST", UPLOAD, document.toString()).statusCode()).isEqualTo(200);
            assertThat(client.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertThatThrownBy(() -> client.callTool(call("orders_getOrderStatus", Map.of("orderId", "A-101"))))
                    .isInstanceOf(McpError.class);
            assertThat(admin("POST", UPLOAD, ordersSpec()).statusCode()).isEqualTo(200);
            assertThat(client.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertApprovedToolStillWorks(client);
        }
    }

    @Test
    void previewsApprovalImpactWithoutChangingTheCatalogOrMcpTools() throws Exception {
        approveDemo();
        assertThat(admin("PUT", OPERATIONS + "/getOrderStatus/approval", "{\"approved\":true}").statusCode()).isEqualTo(200);
        JsonNode existing = body(admin("GET", OPERATIONS, null));
        var document = json.readTree(ordersSpec());
        ((ObjectNode) document.path("paths")).remove(FixtureRoute.Kind.STATUS.path());
        String replacement = document.toString();

        try (var client = connect()) {
            var exposed = client.listTools().tools();
            assertThat(exposed).extracting(Tool::name).containsExactlyInAnyOrder(TOOL_NAME, "orders_getOrderStatus");
            var response = admin("POST", PREVIEW, replacement);
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode preview = body(response);
            assertThat(preview.path("catalogRevision").asText()).isNotBlank();
            assertThat(preview.path("previewToken").asText()).matches("[a-f0-9]{64}");
            assertThat(preview.path("revokedOperationIds")).isEqualTo(json.readTree("[\"getOrderStatus\"]"));
            assertThat(preview.path("operations")).hasSize(2).anySatisfy(operation -> {
                assertThat(operation.path("operationId").asText()).isEqualTo("getOrder");
                assertThat(operation.path("approved").asBoolean()).isTrue();
            });
            assertThat(body(admin("GET", OPERATIONS, null))).isEqualTo(existing);
            assertThat(client.listTools().tools()).isEqualTo(exposed);

            assertRejectedUpload(admin("POST", PREVIEW, "{"), 400, "INVALID_JSON", existing);
            assertRejectedUpload(admin("POST", PREVIEW, " ".repeat(UPLOAD_LIMIT + 1)), 413, "CONTRACT_TOO_LARGE", existing);
            assertRejectedUpload(send("POST", PREVIEW, TOOL, replacement, null), 401, "UNAUTHORIZED", existing);
            assertThat(client.listTools().tools()).isEqualTo(exposed);

            var applied = applyPreview(replacement, preview);
            assertThat(applied.statusCode()).isEqualTo(200);
            assertThat(body(applied).path("operations")).isEqualTo(preview.path("operations"));
            assertThat(client.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            assertApprovedToolStillWorks(client);
        }
    }

    @Test
    void rejectsAReviewedImportWhenAnApprovalChangesAfterPreview() throws Exception {
        approveDemo();
        var document = json.readTree(ordersSpec());
        ((ObjectNode) document.path("paths")).remove(FixtureRoute.Kind.STATUS.path());
        String replacement = document.toString();
        JsonNode preview = body(admin("POST", PREVIEW, replacement));
        assertThat(preview.path("revokedOperationIds")).isEmpty();

        assertThat(admin("PUT", OPERATIONS + "/getOrderStatus/approval", "{\"approved\":true}").statusCode()).isEqualTo(200);
        JsonNode changed = body(admin("GET", OPERATIONS, null));
        try (var client = connect()) {
            assertRejectedUpload(applyPreview(replacement, preview),
                    409, "CATALOG_CHANGED", changed);
            assertThat(client.listTools().tools()).extracting(Tool::name)
                    .containsExactlyInAnyOrder(TOOL_NAME, "orders_getOrderStatus");

            JsonNode refreshed = body(admin("POST", PREVIEW, replacement));
            assertThat(refreshed.path("catalogRevision").asText()).isNotEqualTo(preview.path("catalogRevision").asText());
            assertThat(refreshed.path("revokedOperationIds")).isEqualTo(json.readTree("[\"getOrderStatus\"]"));
            assertThat(applyPreview(replacement, refreshed).statusCode()).isEqualTo(200);
            assertThat(client.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
        }
    }

    @Test
    void rejectsDifferentDocumentOrMissingPreviewHeadersWithoutChangingApprovals() throws Exception {
        approveDemo();
        assertThat(admin("PUT", OPERATIONS + "/getOrderStatus/approval", "{\"approved\":true}").statusCode()).isEqualTo(200);
        JsonNode existing = body(admin("GET", OPERATIONS, null));
        String original = ordersSpec();
        var document = json.readTree(original);
        ((ObjectNode) document.path("paths")).remove(FixtureRoute.Kind.STATUS.path());
        String replacement = document.toString();
        JsonNode preview = body(admin("POST", PREVIEW, original));
        assertThat(preview.path("revokedOperationIds")).isEmpty();
        String revision = preview.path("catalogRevision").asText();
        String token = preview.path("previewToken").asText();

        try (var client = connect()) {
            var exposed = client.listTools().tools();
            assertThat(exposed).extracting(Tool::name).containsExactlyInAnyOrder(TOOL_NAME, "orders_getOrderStatus");
            assertRejectedUpload(applyPreview(replacement, preview), 409, "PREVIEW_MISMATCH", existing);
            assertRejectedUpload(applyPreview(original + " ", preview), 409, "PREVIEW_MISMATCH", existing);
            assertRejectedUpload(applyWithHeaders(original, revision, null), 400, "PREVIEW_REQUIRED", existing);
            assertRejectedUpload(applyWithHeaders(original, null, token), 400, "PREVIEW_REQUIRED", existing);
            assertRejectedUpload(applyWithHeaders(original, revision, "invalid"), 409, "PREVIEW_MISMATCH", existing);
            assertThat(client.listTools().tools()).isEqualTo(exposed);

            JsonNode refreshed = body(admin("POST", PREVIEW, replacement));
            assertThat(refreshed.path("catalogRevision").asText()).isEqualTo(revision);
            assertThat(refreshed.path("previewToken").asText()).isNotEqualTo(token);
            assertThat(applyPreview(replacement, refreshed).statusCode()).isEqualTo(200);
            assertThat(client.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            JsonNode applied = body(admin("GET", OPERATIONS, null));
            assertRejectedUpload(applyPreview(replacement, refreshed), 409, "CATALOG_CHANGED", applied);
            assertApprovedToolStillWorks(client);
        }
    }

    @Test
    void rejectsIncompatibleResponseSchemasWithoutChangingTheCatalogOrTools() throws Exception {
        JsonNode existing = approveDemo();
        var original = json.readTree(ordersSpec());
        List<String> invalid = new ArrayList<>();
        var stringResponse = original.deepCopy();
        responseMedia(stringResponse).putObject("schema").put("type", "string");
        invalid.add(stringResponse.toString());
        var missingSchema = original.deepCopy();
        responseMedia(missingSchema).remove("schema");
        invalid.add(missingSchema.toString());
        var missingRequired = original.deepCopy();
        ((ObjectNode) responseMedia(missingRequired).path("schema")).putArray("required").add("id").add("status");
        invalid.add(missingRequired.toString());
        var wrongType = original.deepCopy();
        ((ObjectNode) responseMedia(wrongType).path("schema").path("properties").path("totalCents")).put("type", "number");
        invalid.add(wrongType.toString());
        var unknownProperty = original.deepCopy();
        ((ObjectNode) responseMedia(unknownProperty).path("schema").path("properties")).putObject("unexpected").put("type", "string");
        invalid.add(unknownProperty.toString());
        var constrained = original.deepCopy();
        ((ObjectNode) responseMedia(constrained).path("schema").path("properties").path("status")).putArray("enum").add("SHIPPED");
        invalid.add(constrained.toString());

        try (var client = connect()) {
            var exposed = client.listTools().tools();
            for (String document : invalid) {
                assertRejectedUpload(admin("POST", PREVIEW, document), 422, "INVALID_OPENAPI", existing);
                assertRejectedUpload(admin("POST", UPLOAD, document), 422, "INVALID_OPENAPI", existing);
                assertThat(client.listTools().tools()).isEqualTo(exposed);
            }
            assertApprovedToolStillWorks(client);
        }
    }

    private ObjectNode responseMedia(JsonNode document) {
        return (ObjectNode) document.path("paths").path(FixtureRoute.Kind.DETAILS.path()).path("get")
                .path("responses").path("200").path("content").path("application/json");
    }

    @Test
    void sanitizedUpstreamFailuresAreReportedInMcpAuditAndMetrics() throws Exception {
        approveDemo();
        var failures = List.of(InvocationOutcome.UPSTREAM_TIMEOUT, InvocationOutcome.UPSTREAM_RATE_LIMITED,
                InvocationOutcome.UPSTREAM_REJECTED, InvocationOutcome.INVALID_UPSTREAM_RESPONSE);
        try (var client = connect()) {
            for (var failure : failures) {
                doThrow(new FixtureUpstream.Failure(failure)).when(upstream).fetch(any(), any(), any(), any());
                var result = client.callTool(call(TOOL_NAME, Map.of("orderId", "A-100")));
                assertThat(result.isError()).isTrue();
                assertThat(((TextContent) result.content().getFirst()).text()).startsWith(failure.name() + ":");
                JsonNode event = body(admin("GET", "/api/v1/audit", null)).path("events").get(0);
                assertThat(event.path("outcome").asText()).isEqualTo(failure.name());
                assertThat(event.path("invocationId").asText()).isEqualTo(result.meta().get(McpRequest.RESULT_KEY));
            }
        }
        JsonNode metrics = body(admin("GET", "/api/v1/metrics", null));
        assertThat(metrics.path("invocations").asInt()).isEqualTo(failures.size());
        for (var failure : failures) {
            assertThat(metrics.path("outcomes").path(failure.name()).asInt()).isEqualTo(1);
        }
    }

    private String ordersSpec() throws Exception {
        try (var input = new ClassPathResource("demo/orders.openapi.json").getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private JsonNode approveDemo() throws Exception {
        assertThat(admin("POST", "/api/v1/imports/demo", null).statusCode()).isEqualTo(200);
        var approval = admin("PUT", APPROVAL, "{\"approved\":true}");
        assertThat(approval.statusCode()).isEqualTo(200);
        assertThat(body(approval).path("approved").asBoolean()).isTrue();
        return body(admin("GET", OPERATIONS, null));
    }

    private void assertRejectedUpload(HttpResponse<String> response, int status, String code, JsonNode previousCatalog)
            throws Exception {
        assertThat(response.statusCode()).as("%s: %s", code, response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(value ->
                assertThat(value).startsWith("application/problem+json"));
        assertThat(body(response).path("code").asText()).isEqualTo(code);
        assertThat(response.body()).doesNotContain("example.invalid", ADMIN, TOOL);
        assertThat(body(admin("GET", OPERATIONS, null))).isEqualTo(previousCatalog);
    }

    private void assertApprovedToolStillWorks(McpSyncClient mcp) {
        var result = mcp.callTool(call(TOOL_NAME, Map.of("orderId", "A-100", "tag", "QA + café")));
        assertThat(result.isError()).isFalse();
        JsonNode order = json.valueToTree(result.structuredContent());
        assertThat(order.path("id").asText()).isEqualTo("A-100");
        assertThat(order.path("tag").asText()).isEqualTo("QA + café");
    }

    private HttpResponse<String> upload(String token, String contentType, String encoding, HttpRequest.BodyPublisher payload)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin() + UPLOAD))
                .timeout(Duration.ofSeconds(6))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", contentType)
                .POST(payload);
        if (encoding != null) request.header("Content-Encoding", encoding);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> applyPreview(String document, JsonNode preview) throws Exception {
        return applyWithHeaders(document, preview.path("catalogRevision").asText(), preview.path("previewToken").asText());
    }

    private HttpResponse<String> applyWithHeaders(String document, String revision, String token) throws Exception {
        return applyWithHeaders(UPLOAD, document, revision, token);
    }

    private HttpResponse<String> applyWithHeaders(String path, String document, String revision, String token)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin() + path))
                .timeout(Duration.ofSeconds(6))
                .header("Authorization", "Bearer " + ADMIN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(document));
        if (revision != null) request.header("X-APIBridge-Catalog-Revision", revision);
        if (token != null) request.header("X-APIBridge-Preview-Token", token);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private record RejectedUpload(String body, int status, String code) {}

    private McpSyncClient connect() {
        var transport = HttpClientStreamableHttpTransport.builder(origin())
                .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + TOOL))
                .openConnectionOnStartup(false)
                .build();
        var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(6)).build();
        assertThat(client.initialize().serverInfo().name()).isEqualTo("apibridge");
        return client;
    }

    private CallToolRequest call(String name, Map<String, Object> args) {
        return new CallToolRequest(name, args);
    }

    private JsonNode body(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    private HttpResponse<String> admin(String method, String path, String body) throws Exception {
        return send(method, path, ADMIN, body, null);
    }

    private HttpResponse<String> send(String method, String path, String token, String body, String origin)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin() + path))
                .timeout(Duration.ofSeconds(6))
                .header("Accept", path.equals("/mcp") ? "application/json, text/event-stream" : "*/*")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) request.header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (origin != null) request.header("Origin", origin);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String origin() {
        return "http://127.0.0.1:" + port;
    }
}
