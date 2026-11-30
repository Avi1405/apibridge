package dev.apibridge.execution;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "apibridge.admin-token=" + ApiBridgeIntegrationTest.ADMIN,
        "apibridge.tool-token=" + ApiBridgeIntegrationTest.TOOL
})
class ApiBridgeIntegrationTest {
    static final String ADMIN = "test_admin_1111111111111111111111111111";
    static final String TOOL = "test_tool_22222222222222222222222222222";
    private static final String TOOL_NAME = "orders_getOrder";
    private static final String OPERATIONS = "/api/v1/operations";
    private static final String APPROVAL = OPERATIONS + "/getOrder/approval";

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper json;

    @MockitoSpyBean
    OrdersUpstream upstream;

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
            assertThat(catalog.path("operations")).hasSize(2);
            assertThat(mcp.listTools().tools()).isEmpty();
            var mutation = admin("PUT", OPERATIONS + "/createOrder/approval", "{\"approved\":true}");
            assertThat(mutation.statusCode()).isEqualTo(422);
            assertThat(body(mutation).path("code").asText()).isEqualTo("OPERATION_INELIGIBLE");
            verify(upstream, never()).fetch(any(), any());

            assertThat(body(admin("PUT", APPROVAL, "{\"approved\":true}")).path("approved").asBoolean()).isTrue();
            assertThat(admin("PUT", APPROVAL, "{\"approved\":true}").statusCode()).isEqualTo(200);
            assertThat(admin("POST", "/api/v1/imports/demo", null).statusCode()).isEqualTo(200);
            assertThat(mcp.listTools().tools()).extracting(Tool::name).containsExactly(TOOL_NAME);
            var schema = mcp.listTools().tools().getFirst().inputSchema();
            assertThat(schema.required()).containsExactly("orderId");
            assertThat(schema.properties()).containsOnlyKeys("orderId", "tag");
            assertThat(schema.additionalProperties()).isFalse();

            for (Map<String, Object> invalid : java.util.List.<Map<String, Object>>of(Map.of(), Map.of("orderId", 42),
                    Map.of("orderId", "A/100"), Map.of("orderId", ".."),
                    Map.of("orderId", "http://example.invalid"), Map.of("orderId", "A-100", "tag", "bad\n"),
                    Map.of("orderId", "A-100", "host", "example.invalid"),
                    Map.of("orderId", "A-100", "headers", Map.of("Authorization", "custom")))) {
                var rejected = mcp.callTool(call(TOOL_NAME, invalid));
                assertThat(rejected.isError()).isTrue();
                assertThat(((TextContent) rejected.content().getFirst()).text()).startsWith("INVALID_ARGUMENTS:");
            }
            verify(upstream, never()).fetch(any(), any());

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
            verify(upstream, times(2)).fetch(any(), any());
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
        verify(upstream, never()).fetch(any(), any());
    }

    @Test
    void servesTheConsoleAndValidatesTheManagementAndMcpRequestBoundaries() throws Exception {
        var page = send("GET", "/", null, null, null);
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.headers().firstValue("Content-Security-Policy")).hasValueSatisfying(value ->
                assertThat(value).contains("frame-ancestors 'none'"));
        assertThat(page.body()).contains("Developer console").doesNotContain(ADMIN, TOOL);
        assertThat(send("GET", "/dashboard.js", null, null, null).statusCode()).isEqualTo(200);

        var spec = send("GET", "/openapi.yaml", null, null, null);
        assertThat(spec.statusCode()).isEqualTo(200);
        var parsed = new io.swagger.v3.parser.OpenAPIV3Parser().readContents(spec.body());
        assertThat(parsed.getMessages()).isEmpty();
        assertThat(parsed.getOpenAPI().getPaths()).containsOnlyKeys(
                OPERATIONS, OPERATIONS + "/{operationId}/approval", "/api/v1/imports/demo", "/api/v1/audit");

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
        verify(upstream, never()).fetch(any(), any());
    }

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
