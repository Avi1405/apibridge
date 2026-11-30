package dev.apibridge.catalog;

import java.util.Map;

import io.swagger.v3.oas.models.parameters.Parameter;

public record OrderRoute(String operationId, ParameterSchema orderId, ParameterSchema tag) {
    public static final String PATH = "/orders/{orderId}";
    public static final String ORDER_ID_PATTERN = "^[A-Za-z0-9_-]{1,32}$";

    public String toolName() {
        return "orders_" + operationId;
    }

    public record ParameterSchema(int minLength, int maxLength, String pattern) {
        static ParameterSchema from(Parameter parameter) {
            var schema = parameter.getSchema();
            if (schema == null || !"string".equals(schema.getType())
                    || schema.getMinLength() == null || schema.getMaxLength() == null) {
                throw new IllegalArgumentException("Expected a bounded string parameter");
            }
            return new ParameterSchema(schema.getMinLength(), schema.getMaxLength(), schema.getPattern());
        }

        public Map<String, Object> jsonSchema() {
            if (pattern == null) {
                return Map.of("type", "string", "minLength", minLength, "maxLength", maxLength);
            }
            return Map.of("type", "string", "minLength", minLength, "maxLength", maxLength, "pattern", pattern);
        }
    }
}
