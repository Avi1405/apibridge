package dev.apibridge.catalog;

import java.util.Arrays;
import java.util.Map;

public record OrderRoute(Kind kind, ParameterSchema orderId, ParameterSchema tag) {
    public static final String ORDER_ID_PATTERN = "^[A-Za-z0-9_-]{1,32}$";

    public String toolName() {
        return "orders_" + kind.operationId();
    }

    public enum Kind {
        DETAILS("getOrder", "/orders/{orderId}", "Retrieve a synthetic order by ID."),
        STATUS("getOrderStatus", "/orders/{orderId}/status", "Retrieve the status of a synthetic order by ID.");

        private final String operationId;
        private final String path;
        private final String description;

        Kind(String operationId, String path, String description) {
            this.operationId = operationId;
            this.path = path;
            this.description = description;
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

        static Kind find(String operationId) {
            return Arrays.stream(values()).filter(kind -> kind.operationId.equals(operationId)).findFirst().orElse(null);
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
