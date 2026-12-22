package dev.apibridge.catalog;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrdersContractTest {
    private final OrdersContract contract = new OrdersContract(new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));

    @Test
    void mapsOnlyTheConfiguredReadOperation() throws IOException {
        var entries = read(fixture());
        assertThat(entries).containsOnlyKeys("getOrder", "getOrderStatus", "createOrder");
        assertThat(entries.get("getOrder").route().toolName()).isEqualTo("orders_getOrder");
        assertThat(entries.get("getOrder").route().orderId().jsonSchema()).containsEntry("maxLength", 32);
        assertThat(entries.get("getOrderStatus").route().toolName()).isEqualTo("orders_getOrderStatus");
        assertThat(entries.get("createOrder").route()).isNull();
    }

    @Test
    void rejectsMalformedDuplicateOversizedAndUnsupportedDocuments() throws IOException {
        assertThatThrownBy(() -> read("{")).isInstanceOf(OrdersContract.Rejected.class);
        assertThatThrownBy(() -> read("{\"openapi\":\"3.0.3\",\"openapi\":\"3.0.3\"}"))
                .isInstanceOf(OrdersContract.Rejected.class);
        assertThatThrownBy(() -> read(fixture() + "{}")).isInstanceOf(OrdersContract.Rejected.class);
        assertThatThrownBy(() -> read(" ".repeat(OrdersContract.MAX_BYTES + 1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("size");
        assertThatThrownBy(() -> read(fixture().replace("3.0.3", "3.1.0")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("3.0");
        assertThatThrownBy(() -> read(fixture().replace("/orders/{orderId}", "/unexpected/{orderId}")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("configured");
        assertThatThrownBy(() -> read(fixture().replace("\"maxLength\": 64", "\"maxLength\": 512")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("constraints");
        assertThatThrownBy(() -> read(fixture().replace("\"maxLength\": 64", "\"maxLength\": 64, \"nullable\": true")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("keyword");
    }

    @Test
    void rejectsReferencesBeforePassingTheDocumentToSwagger() throws IOException {
        for (String reference : new String[]{"https://example.invalid/model.json", "#/components/schemas/Order"}) {
            assertThatThrownBy(() -> read(fixture().replace(
                    "\"description\": \"Synthetic order\"", "\"$ref\": \"" + reference + "\"")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("references");
        }
    }

    @Test
    void treatsDescriptionsAndServerUrlsAsInertMetadata() throws IOException {
        String metadata = fixture().replace("\"paths\":", """
                "servers": [{"url": "http://example.invalid"}],
                "paths":
                """).replace("Get a synthetic order", "An untrusted description about server selection");

        assertThat(read(metadata).get("getOrder").route()).isEqualTo(read(fixture()).get("getOrder").route());
    }

    @Test
    void acceptsEquivalentResponseSchemasWithLegacyDefaultsAndReorderedRequiredFields() throws IOException {
        var document = new ObjectMapper().readTree(fixture());
        var details = (ObjectNode) document.path("paths").path("/orders/{orderId}").path("get")
                .path("responses").path("200").path("content").path("application/json").path("schema");
        details.remove("additionalProperties");
        details.putArray("required").add("totalCents").add("id").add("status");
        ((ObjectNode) details.path("properties").path("totalCents")).put("minimum", 0.0);
        ((ObjectNode) details.path("properties").path("id")).put("description", "Untrusted metadata");
        var status = (ObjectNode) document.path("paths").path("/orders/{orderId}/status").path("get")
                .path("responses").path("200").path("content").path("application/json").path("schema");
        status.put("additionalProperties", true);
        assertThat(read(document.toString())).isEqualTo(read(fixture()));
    }

    private String fixture() throws IOException {
        try (var in = new ClassPathResource("demo/orders.openapi.json").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Map<String, OrdersContract.Entry> read(String input) throws IOException {
        return contract.read(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8))).entries();
    }
}
