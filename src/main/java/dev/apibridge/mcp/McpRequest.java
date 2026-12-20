package dev.apibridge.mcp;

import java.util.UUID;

public record McpRequest(UUID requestId, String clientId) {
    public static final String ATTRIBUTE = McpRequest.class.getName();
    public static final String HEADER = "X-Request-Id";
    public static final String RESULT_KEY = "dev.apibridge/requestId";
}
