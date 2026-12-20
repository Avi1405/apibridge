package dev.apibridge.execution;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.apibridge.mcp.McpRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "apibridge.admin-token=" + McpRateLimitIntegrationTest.ADMIN,
        "apibridge.tool-token=" + McpRateLimitIntegrationTest.DEFAULT,
        "apibridge.tool-clients=qa=" + McpRateLimitIntegrationTest.QA,
        "apibridge.requests-per-minute=5"
})
class McpRateLimitIntegrationTest {
    static final String ADMIN = "rate_admin_1111111111111111111111111111";
    static final String DEFAULT = "rate_default_22222222222222222222222222";
    static final String QA = "rate_qa_333333333333333333333333333333";
    private static final String CALL = """
            {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{
              "name":"orders_getOrder","arguments":{"orderId":"A-100"}
            }}
            """;

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper json;

    @Test
    void enforcesIndependentQuotasAndCorrelatesConcurrentCalls() throws Exception {
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            assertThat(send(http, "/api/v1/imports/demo", "POST", ADMIN, "").statusCode()).isEqualTo(200);
            assertThat(send(http, "/api/v1/operations/getOrder/approval", "PUT", ADMIN,
                    "{\"approved\":true}").statusCode()).isEqualTo(200);
            initialize(http, DEFAULT);

            var requests = new ArrayList<CompletableFuture<HttpResponse<String>>>();
            for (int i = 0; i < 8; i++) {
                requests.add(http.sendAsync(request("/mcp", "POST", DEFAULT, CALL),
                        HttpResponse.BodyHandlers.ofString()));
            }
            var acceptedIds = new HashSet<String>();
            int rejected = 0;
            for (var pending : requests) {
                var response = pending.get();
                String id = response.headers().firstValue(McpRequest.HEADER).orElseThrow();
                assertThat(UUID.fromString(id)).isNotNull();
                if (response.statusCode() == 429) {
                    rejected++;
                    assertThat(response.headers().firstValue("Retry-After")).hasValueSatisfying(seconds ->
                            assertThat(Integer.parseInt(seconds)).isBetween(1, 60));
                    assertThat(json.readTree(response.body()).path("code").asText()).isEqualTo("CLIENT_RATE_LIMITED");
                } else {
                    assertThat(response.statusCode()).isEqualTo(200);
                    var result = json.readTree(response.body()).path("result");
                    assertThat(result.path("structuredContent").path("id").asText()).isEqualTo("A-100");
                    assertThat(result.path("_meta").path(McpRequest.RESULT_KEY).asText()).isEqualTo(id);
                    assertThat(acceptedIds.add(id)).isTrue();
                }
            }
            assertThat(acceptedIds).hasSize(3);
            assertThat(rejected).isEqualTo(5);
            initialize(http, QA);
            assertThat(send(http, "/mcp", "POST", QA, CALL).statusCode()).isEqualTo(200);

            var events = json.readTree(send(http, "/api/v1/audit", "GET", ADMIN, "").body()).path("events");
            assertThat(events).hasSize(4);
            assertThat(events.get(0).path("clientId").asText()).isEqualTo("qa");
            for (int i = 1; i < events.size(); i++) {
                assertThat(events.get(i).path("clientId").asText()).isEqualTo("default");
                assertThat(acceptedIds).contains(events.get(i).path("invocationId").asText());
            }
            var metrics = json.readTree(send(http, "/api/v1/metrics", "GET", ADMIN, "").body());
            assertThat(metrics.path("invocations").asInt()).isEqualTo(4);
            assertThat(metrics.path("rateLimitedRequests").asInt()).isEqualTo(5);
            assertThat(metrics.path("outcomes").path("SUCCESS").asInt()).isEqualTo(4);
            assertThat(send(http, "/api/v1/metrics", "GET", QA, "").statusCode()).isEqualTo(401);
        }
    }

    private void initialize(HttpClient http, String token) throws Exception {
        assertThat(send(http, "/mcp", "POST", token, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{
                  "protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"test","version":"1"}
                }}
                """).statusCode()).isEqualTo(200);
        assertThat(send(http, "/mcp", "POST", token,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").statusCode()).isEqualTo(202);
    }

    private HttpResponse<String> send(HttpClient http, String path, String method, String token, String body)
            throws Exception {
        return http.send(request(path, method, token, body), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String path, String method, String token, String body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(7))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", path.equals("/mcp") ? "application/json, text/event-stream" : "*/*")
                .header("MCP-Protocol-Version", "2025-11-25")
                .header(McpRequest.HEADER, "client-supplied")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
    }
}
