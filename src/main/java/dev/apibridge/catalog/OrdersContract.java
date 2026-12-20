package dev.apibridge.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import org.springframework.stereotype.Component;

@Component
class OrdersContract {
    static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_NESTING_DEPTH = 64;
    private static final Set<String> STRING_SCHEMA_FIELDS = Set.of(
            "type", "minLength", "maxLength", "pattern", "description", "title", "example");

    private final ObjectMapper json;

    OrdersContract(ObjectMapper json) {
        this.json = json.copy();
        var factory = this.json.getFactory();
        factory.setStreamReadConstraints(factory.streamReadConstraints().rebuild()
                .maxNestingDepth(MAX_NESTING_DEPTH).build());
    }

    Map<String, Entry> read(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new Rejected(Reason.CONTRACT_TOO_LARGE, "The OpenAPI document exceeds the 65,536-byte size limit.");
        }

        JsonNode tree;
        try {
            tree = json.readTree(bytes);
        } catch (JacksonException e) {
            throw invalidJson();
        }
        if (tree == null || tree.isMissingNode()) {
            throw invalidJson();
        }
        if (!tree.isObject() || !tree.path("openapi").asText().matches("3\\.0\\.[0-9]+")) {
            throw new Rejected("Expected an OpenAPI 3.0 JSON document.");
        }
        if (tree.findValue("$ref") != null || tree.findValue("$dynamicRef") != null) {
            throw new Rejected("Contract references are unsupported.");
        }

        var options = new ParseOptions();
        options.setResolve(false);
        var result = new OpenAPIV3Parser().parseJsonNode(null, tree, options);
        if (result.getOpenAPI() == null || !result.getMessages().isEmpty() || result.getOpenAPI().getPaths() == null) {
            throw new Rejected("The document failed OpenAPI validation.");
        }

        Map<String, Entry> entries = new LinkedHashMap<>();
        result.getOpenAPI().getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
            String id = operation.getOperationId();
            if (id == null || !id.matches("[A-Za-z][A-Za-z0-9_]{0,40}") || entries.containsKey(id)) {
                throw new Rejected("Expected a unique, stable operation ID for each operation.");
            }
            OrderRoute route = null;
            OrderRoute.Kind kind = OrderRoute.Kind.find(id);
            if (kind != null) {
                if (method != PathItem.HttpMethod.GET || !kind.path().equals(path)) {
                    throw new Rejected("Expected the configured Orders path and GET method for " + kind.operationId() + ".");
                }
                checkSchemaFields(tree.path("paths").path(path).path("get").path("parameters"));
                route = mapReadOperation(kind, item, operation);
            }
            entries.put(id, new Entry(id, method.name(), path, route));
        }));
        if (entries.values().stream().noneMatch(entry -> entry.route() != null)) {
            throw new Rejected("Expected at least one configured Orders read operation.");
        }
        return entries;
    }

    private static Rejected invalidJson() {
        return new Rejected(Reason.INVALID_JSON,
                "Provide one valid JSON document with unique keys and at most 64 levels of nesting.");
    }

    private void checkSchemaFields(JsonNode parameters) {
        for (JsonNode parameter : parameters) {
            var fields = parameter.path("schema").fieldNames();
            while (fields.hasNext()) {
                if (!STRING_SCHEMA_FIELDS.contains(fields.next())) {
                    throw new Rejected("Unsupported Orders parameter schema keyword.");
                }
            }
        }
    }

    private OrderRoute mapReadOperation(OrderRoute.Kind kind, PathItem item, Operation operation) {
        if (item.getParameters() != null || operation.getRequestBody() != null
                || operation.getCallbacks() != null || operation.getParameters() == null
                || operation.getParameters().size() != 2 || operation.getResponses() == null
                || operation.getResponses().get("200") == null
                || operation.getResponses().get("200").getContent() == null
                || !operation.getResponses().get("200").getContent().containsKey("application/json")) {
            throw new Rejected("Unsupported Orders operation.");
        }

        Map<String, Parameter> parameters = new HashMap<>();
        for (Parameter parameter : operation.getParameters()) {
            if (Boolean.TRUE.equals(parameter.getAllowReserved()) || parameter.getContent() != null
                    || parameters.putIfAbsent(parameter.getName(), parameter) != null) {
                throw new Rejected("Unsupported Orders parameters.");
            }
        }
        Parameter path = parameters.get("orderId");
        Parameter query = parameters.get("tag");
        if (path == null || query == null || !"path".equals(path.getIn()) || !"query".equals(query.getIn())
                || !Boolean.TRUE.equals(path.getRequired()) || Boolean.TRUE.equals(query.getRequired())
                || path.getStyle() != Parameter.StyleEnum.SIMPLE || Boolean.TRUE.equals(path.getExplode())
                || query.getStyle() != Parameter.StyleEnum.FORM || Boolean.FALSE.equals(query.getExplode())) {
            throw new Rejected("Expected a required order ID and optional tag.");
        }

        var orderId = stringSchema(path);
        var tag = stringSchema(query);
        if (!orderId.equals(new OrderRoute.ParameterSchema(1, 32, OrderRoute.ORDER_ID_PATTERN))
                || !tag.equals(new OrderRoute.ParameterSchema(1, 64, null))) {
            throw new Rejected("Orders parameter constraints disagree with execution policy.");
        }
        return new OrderRoute(kind, orderId, tag);
    }

    private OrderRoute.ParameterSchema stringSchema(Parameter parameter) {
        var schema = parameter.getSchema();
        if (schema == null || !"string".equals(schema.getType())
                || schema.getMinLength() == null || schema.getMaxLength() == null) {
            throw new Rejected("Expected a bounded string parameter.");
        }
        return new OrderRoute.ParameterSchema(schema.getMinLength(), schema.getMaxLength(), schema.getPattern());
    }

    record Entry(String operationId, String method, String path, OrderRoute route) {}

    enum Reason { INVALID_JSON, CONTRACT_TOO_LARGE, INVALID_OPENAPI }

    static final class Rejected extends IllegalArgumentException {
        private final Reason reason;

        Rejected(String detail) {
            this(Reason.INVALID_OPENAPI, detail);
        }

        Rejected(Reason reason, String detail) {
            super(detail);
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }
}
