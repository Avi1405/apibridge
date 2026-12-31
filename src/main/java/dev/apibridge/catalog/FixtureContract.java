package dev.apibridge.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import org.springframework.stereotype.Component;

@Component
class FixtureContract {
    static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_NESTING_DEPTH = 64;
    private static final Set<String> STRING_SCHEMA_FIELDS = Set.of(
            "type", "minLength", "maxLength", "pattern", "description", "title", "example");
    private static final List<String> SCHEMA_METADATA = List.of("description", "title", "example");

    private final ObjectMapper json;

    FixtureContract(ObjectMapper json) {
        this.json = json.copy();
        var factory = this.json.getFactory();
        factory.setStreamReadConstraints(factory.streamReadConstraints().rebuild()
                .maxNestingDepth(MAX_NESTING_DEPTH).build());
    }

    Candidate read(FixtureSource source, InputStream input) throws IOException {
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
            FixtureRoute route = null;
            FixtureRoute.Kind kind = FixtureRoute.Kind.find(source, id);
            if (kind != null) {
                if (method != PathItem.HttpMethod.GET || !kind.path().equals(path)) {
                    throw new Rejected("Expected the configured path and GET method for " + kind.operationId() + ".");
                }
                JsonNode declaration = tree.path("paths").path(path).path("get");
                checkSchemaFields(declaration.path("parameters"));
                route = mapReadOperation(kind, item, operation);
                checkResponseSchema(kind, declaration.path("responses").path("200").path("content")
                        .path("application/json").path("schema"));
            }
            entries.put(id, new Entry(id, method.name(), path, route));
        }));
        if (entries.values().stream().noneMatch(entry -> entry.route() != null)) {
            throw new Rejected("Expected at least one configured read operation for the selected source.");
        }
        return new Candidate(entries, digest(bytes));
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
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
                    throw new Rejected("Unsupported parameter schema keyword.");
                }
            }
        }
    }

    private void checkResponseSchema(FixtureRoute.Kind kind, JsonNode declaration) {
        var expected = kind.responseSchema();
        if (!(declaration instanceof ObjectNode schema)) {
            throw incompatibleResponse();
        }
        ObjectNode normalized = schema.deepCopy();
        normalized.remove(SCHEMA_METADATA);
        JsonNode additional = normalized.get("additionalProperties");
        if (additional != null && !additional.isBoolean()) {
            throw incompatibleResponse();
        }
        // The fixed execution policy is closed even when older contracts omitted this keyword.
        normalized.put("additionalProperties", false);

        JsonNode required = normalized.path("required");
        Set<String> names = new HashSet<>();
        if (!required.isArray() || required.size() != expected.required().size()) {
            throw incompatibleResponse();
        }
        for (JsonNode name : required) {
            if (!name.isTextual() || !names.add(name.textValue())) {
                throw incompatibleResponse();
            }
        }
        if (!names.equals(Set.copyOf(expected.required()))) {
            throw incompatibleResponse();
        }
        normalized.set("required", json.valueToTree(expected.required()));

        if (!(normalized.path("properties") instanceof ObjectNode properties)) {
            throw incompatibleResponse();
        }
        for (JsonNode property : properties) {
            if (!(property instanceof ObjectNode field)) {
                throw incompatibleResponse();
            }
            field.remove(SCHEMA_METADATA);
            JsonNode minimum = field.get("minimum");
            if (minimum != null && minimum.isNumber() && minimum.decimalValue().signum() == 0) {
                field.put("minimum", 0);
            }
        }
        if (!normalized.equals(json.valueToTree(expected.jsonSchema()))) {
            throw incompatibleResponse();
        }
    }

    private static Rejected incompatibleResponse() {
        return new Rejected("Response schema disagrees with execution policy.");
    }

    private FixtureRoute mapReadOperation(FixtureRoute.Kind kind, PathItem item, Operation operation) {
        if (item.getParameters() != null || operation.getRequestBody() != null
                || operation.getCallbacks() != null || operation.getParameters() == null
                || operation.getParameters().size() != 2 || operation.getResponses() == null
                || operation.getResponses().get("200") == null
                || operation.getResponses().get("200").getContent() == null
                || !operation.getResponses().get("200").getContent().containsKey("application/json")) {
            throw new Rejected("Unsupported read operation.");
        }

        Map<String, Parameter> parameters = new HashMap<>();
        for (Parameter parameter : operation.getParameters()) {
            if (Boolean.TRUE.equals(parameter.getAllowReserved()) || parameter.getContent() != null
                    || parameters.putIfAbsent(parameter.getName(), parameter) != null) {
                throw new Rejected("Unsupported operation parameters.");
            }
        }
        Parameter path = parameters.get(kind.idParameter());
        Parameter query = parameters.get("tag");
        if (path == null || query == null || !"path".equals(path.getIn()) || !"query".equals(query.getIn())
                || !Boolean.TRUE.equals(path.getRequired()) || Boolean.TRUE.equals(query.getRequired())
                || path.getStyle() != Parameter.StyleEnum.SIMPLE || Boolean.TRUE.equals(path.getExplode())
                || query.getStyle() != Parameter.StyleEnum.FORM || Boolean.FALSE.equals(query.getExplode())) {
            throw new Rejected("Expected the configured required path parameter and optional tag.");
        }

        var id = stringSchema(path);
        var tag = stringSchema(query);
        if (!id.equals(new FixtureRoute.ParameterSchema(1, 32, FixtureRoute.ID_PATTERN))
                || !tag.equals(new FixtureRoute.ParameterSchema(1, 64, null))) {
            throw new Rejected("Parameter constraints disagree with execution policy.");
        }
        return new FixtureRoute(kind, id, tag);
    }

    private FixtureRoute.ParameterSchema stringSchema(Parameter parameter) {
        var schema = parameter.getSchema();
        if (schema == null || !"string".equals(schema.getType())
                || schema.getMinLength() == null || schema.getMaxLength() == null) {
            throw new Rejected("Expected a bounded string parameter.");
        }
        return new FixtureRoute.ParameterSchema(schema.getMinLength(), schema.getMaxLength(), schema.getPattern());
    }

    record Entry(String operationId, String method, String path, FixtureRoute route) {}

    record Candidate(Map<String, Entry> entries, String digest) {}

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
