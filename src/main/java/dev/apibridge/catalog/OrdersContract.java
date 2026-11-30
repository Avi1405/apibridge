package dev.apibridge.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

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
    private static final Set<String> STRING_SCHEMA_FIELDS = Set.of(
            "type", "minLength", "maxLength", "pattern", "description", "title", "example");

    private final ObjectMapper json;

    OrdersContract(ObjectMapper json) {
        this.json = json;
    }

    Map<String, Entry> read(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("Contract exceeds the size limit");
        }

        JsonNode tree = json.readTree(bytes);
        if (tree == null || !tree.isObject() || !tree.path("openapi").asText().matches("3\\.0\\.[0-9]+")) {
            throw new IllegalArgumentException("Expected an OpenAPI 3.0 JSON document");
        }
        if (tree.findValue("$ref") != null || tree.findValue("$dynamicRef") != null) {
            throw new IllegalArgumentException("Contract references are unsupported");
        }

        var options = new ParseOptions();
        options.setResolve(false);
        var result = new OpenAPIV3Parser().readContents(tree.toString(), null, options);
        if (result.getOpenAPI() == null || !result.getMessages().isEmpty() || result.getOpenAPI().getPaths() == null) {
            throw new IllegalArgumentException("Contract failed OpenAPI validation");
        }

        Map<String, Entry> entries = new LinkedHashMap<>();
        result.getOpenAPI().getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
            String id = operation.getOperationId();
            if (id == null || !id.matches("[A-Za-z][A-Za-z0-9_]{0,40}") || entries.containsKey(id)) {
                throw new IllegalArgumentException("Expected a unique, stable operation ID");
            }
            OrderRoute route = null;
            if (method == PathItem.HttpMethod.GET && OrderRoute.PATH.equals(path) && "getOrder".equals(id)) {
                checkSchemaFields(tree.path("paths").path(path).path("get").path("parameters"));
                route = mapReadOperation(item, operation);
            }
            entries.put(id, new Entry(id, method.name(), path, route));
        }));
        if (entries.values().stream().noneMatch(entry -> entry.route() != null)) {
            throw new IllegalArgumentException("Expected the configured Orders read operation");
        }
        return entries;
    }

    private void checkSchemaFields(JsonNode parameters) {
        for (JsonNode parameter : parameters) {
            var fields = parameter.path("schema").fieldNames();
            while (fields.hasNext()) {
                if (!STRING_SCHEMA_FIELDS.contains(fields.next())) {
                    throw new IllegalArgumentException("Unsupported Orders parameter schema keyword");
                }
            }
        }
    }

    private OrderRoute mapReadOperation(PathItem item, Operation operation) {
        if (item.getParameters() != null || operation.getRequestBody() != null
                || operation.getCallbacks() != null || operation.getParameters() == null
                || operation.getParameters().size() != 2 || operation.getResponses() == null
                || operation.getResponses().get("200") == null
                || operation.getResponses().get("200").getContent() == null
                || !operation.getResponses().get("200").getContent().containsKey("application/json")) {
            throw new IllegalArgumentException("Unsupported Orders operation");
        }

        Map<String, Parameter> parameters = new HashMap<>();
        for (Parameter parameter : operation.getParameters()) {
            if (Boolean.TRUE.equals(parameter.getAllowReserved()) || parameter.getContent() != null
                    || parameters.putIfAbsent(parameter.getName(), parameter) != null) {
                throw new IllegalArgumentException("Unsupported Orders parameters");
            }
        }
        Parameter path = parameters.get("orderId");
        Parameter query = parameters.get("tag");
        if (path == null || query == null || !"path".equals(path.getIn()) || !"query".equals(query.getIn())
                || !Boolean.TRUE.equals(path.getRequired()) || Boolean.TRUE.equals(query.getRequired())
                || path.getStyle() != Parameter.StyleEnum.SIMPLE || Boolean.TRUE.equals(path.getExplode())
                || query.getStyle() != Parameter.StyleEnum.FORM || Boolean.FALSE.equals(query.getExplode())) {
            throw new IllegalArgumentException("Expected a required order ID and optional tag");
        }

        var orderId = OrderRoute.ParameterSchema.from(path);
        var tag = OrderRoute.ParameterSchema.from(query);
        if (!orderId.equals(new OrderRoute.ParameterSchema(1, 32, OrderRoute.ORDER_ID_PATTERN))
                || !tag.equals(new OrderRoute.ParameterSchema(1, 64, null))) {
            throw new IllegalArgumentException("Orders parameter constraints disagree with execution policy");
        }
        return new OrderRoute(operation.getOperationId(), orderId, tag);
    }

    record Entry(String operationId, String method, String path, OrderRoute route) {}
}
