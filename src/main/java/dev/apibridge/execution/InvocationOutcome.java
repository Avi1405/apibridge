package dev.apibridge.execution;

public enum InvocationOutcome {
    SUCCESS("Order retrieved."),
    TOOL_UNAVAILABLE("The operation is no longer approved."),
    INVALID_ARGUMENTS("Supply a valid order ID and, optionally, a printable tag."),
    UPSTREAM_TIMEOUT("The Orders API did not respond within the deadline."),
    ORDER_NOT_FOUND("The order was not found."),
    UPSTREAM_RATE_LIMITED("The Orders API is rate limiting requests."),
    UPSTREAM_REJECTED("The Orders API rejected the request."),
    UPSTREAM_UNAVAILABLE("The Orders API could not be reached."),
    RESPONSE_TOO_LARGE("The Orders API response exceeds the size limit."),
    INVALID_UPSTREAM_RESPONSE("The Orders API did not return the expected JSON response."),
    INTERNAL_ERROR("The tool call could not be completed.");

    private final String message;

    InvocationOutcome(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }
}
