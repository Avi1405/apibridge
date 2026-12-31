package dev.apibridge.catalog;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

public record FixtureRoute(Kind kind, ParameterSchema id, ParameterSchema tag) {
    public static final String ID_PATTERN = "^[A-Za-z0-9_-]{1,32}$";

    public enum Kind {
        DETAILS(FixtureSource.ORDERS, "getOrder", "/orders/{orderId}", "orderId",
                "Retrieve a synthetic order by ID.", ResponseSchema.DETAILS),
        STATUS(FixtureSource.ORDERS, "getOrderStatus", "/orders/{orderId}/status", "orderId",
                "Retrieve the status of a synthetic order by ID.", ResponseSchema.STATUS),
        STOCK(FixtureSource.INVENTORY, "getStock", "/inventory/{sku}", "sku",
                "Retrieve synthetic inventory by SKU.", ResponseSchema.STOCK);

        private final FixtureSource source;
        private final String operationId;
        private final String idParameter;
        private final String path;
        private final String description;
        private final ResponseSchema responseSchema;

        Kind(FixtureSource source, String operationId, String path, String idParameter,
             String description, ResponseSchema responseSchema) {
            this.source = source;
            this.idParameter = idParameter;
            this.operationId = operationId;
            this.path = path;
            this.description = description;
            this.responseSchema = responseSchema;
        }

        public FixtureSource source() {
            return source;
        }

        public String idParameter() {
            return idParameter;
        }

        public String operationId() {
            return operationId;
        }

        public String path() {
            return path;
        }

        public String description() {
            return description;
        }

        public ResponseSchema responseSchema() {
            return responseSchema;
        }

        static Kind find(FixtureSource source, String operationId) {
            return Arrays.stream(values())
                    .filter(kind -> kind.source == source && kind.operationId.equals(operationId))
                    .findFirst().orElse(null);
        }
    }

    public record ResponseSchema(List<String> required, Map<String, Object> properties) {
        private static final Map<String, Object> STRING = Map.of("type", "string");
        private static final Map<String, Object> QUANTITY = Map.of("type", "integer", "minimum", 0);
        private static final ResponseSchema DETAILS = new ResponseSchema(List.of("id", "status", "totalCents"),
                Map.of("id", STRING, "status", STRING, "totalCents", QUANTITY,
                        "tag", STRING));
        private static final ResponseSchema STATUS = new ResponseSchema(List.of("id", "status"),
                Map.of("id", STRING, "status", STRING, "tag", STRING));

        private static final ResponseSchema STOCK = new ResponseSchema(List.of("sku", "available"),
                Map.of("sku", STRING, "available", QUANTITY, "tag", STRING));

        public Map<String, Object> jsonSchema() {
            return Map.of("type", "object", "required", required, "properties", properties, "additionalProperties", false);
        }

        public boolean accepts(ObjectNode response) {
            if (!required.stream().allMatch(response::hasNonNull)) {
                return false;
            }
            var fields = response.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                JsonNode value = field.getValue();
                if (!properties.containsKey(field.getKey()) || !validField(field.getKey(), value)) {
                    return false;
                }
            }
            return true;
        }

        private boolean validField(String name, JsonNode value) {
            if (QUANTITY.equals(properties.get(name))) {
                return value.isIntegralNumber() && value.bigIntegerValue().signum() >= 0;
            }
            return value.isTextual();
        }
    }

    public record ParameterSchema(int minLength, int maxLength, String pattern) {
        public Map<String, Object> jsonSchema() {
            if (pattern == null) {
                return Map.of("type", "string", "minLength", minLength, "maxLength", maxLength);
            }
            return Map.of("type", "string", "minLength", minLength, "maxLength", maxLength, "pattern", pattern);
        }
    }
}
