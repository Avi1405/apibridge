package dev.apibridge.catalog;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

public record OrderRoute(Kind kind, ParameterSchema orderId, ParameterSchema tag) {
    public static final String ORDER_ID_PATTERN = "^[A-Za-z0-9_-]{1,32}$";

    public String toolName() {
        return "orders_" + kind.operationId();
    }

    public enum Kind {
        DETAILS("getOrder", "/orders/{orderId}", "Retrieve a synthetic order by ID.", ResponseSchema.DETAILS),
        STATUS("getOrderStatus", "/orders/{orderId}/status", "Retrieve the status of a synthetic order by ID.", ResponseSchema.STATUS);

        private final String operationId;
        private final String path;
        private final String description;
        private final ResponseSchema responseSchema;

        Kind(String operationId, String path, String description, ResponseSchema responseSchema) {
            this.operationId = operationId;
            this.path = path;
            this.description = description;
            this.responseSchema = responseSchema;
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

        static Kind find(String operationId) {
            return Arrays.stream(values()).filter(kind -> kind.operationId.equals(operationId)).findFirst().orElse(null);
        }
    }

    public record ResponseSchema(List<String> required, Map<String, Object> properties) {
        private static final Map<String, Object> STRING = Map.of("type", "string");
        private static final ResponseSchema DETAILS = new ResponseSchema(List.of("id", "status", "totalCents"),
                Map.of("id", STRING, "status", STRING, "totalCents", Map.of("type", "integer", "minimum", 0),
                        "tag", STRING));
        private static final ResponseSchema STATUS = new ResponseSchema(List.of("id", "status"),
                Map.of("id", STRING, "status", STRING, "tag", STRING));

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
            if ("totalCents".equals(name)) {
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
