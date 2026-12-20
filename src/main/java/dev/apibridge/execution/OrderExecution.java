package dev.apibridge.execution;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.apibridge.catalog.OperationCatalog;
import dev.apibridge.catalog.OrderRoute;
import dev.apibridge.mcp.McpRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import static dev.apibridge.execution.InvocationOutcome.*;

@Service
public class OrderExecution {
    private static final Logger LOG = LoggerFactory.getLogger(OrderExecution.class);
    private static final Set<String> ARGUMENT_NAMES = Set.of("orderId", "tag");
    private static final Pattern ORDER_ID = Pattern.compile(OrderRoute.ORDER_ID_PATTERN);
    private static final Pattern NON_PRINTING = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

    private final OperationCatalog catalog;
    private final OrdersUpstream upstream;
    private final InvocationAudit audit;
    private final BridgeMetrics metrics;

    OrderExecution(OperationCatalog catalog, OrdersUpstream upstream, InvocationAudit audit, BridgeMetrics metrics) {
        this.catalog = catalog;
        this.upstream = upstream;
        this.audit = audit;
        this.metrics = metrics;
    }

    public Result invoke(OrderRoute route, Map<String, Object> arguments, McpRequest request) {
        long start = System.nanoTime();
        Result result;
        try {
            result = execute(route, arguments, request);
        } catch (OrdersUpstream.Failure e) {
            result = failed(e.outcome());
        } catch (RuntimeException e) {
            LOG.error("Unexpected tool execution failure for invocation {} ({})", request.requestId(), e.getClass().getSimpleName());
            result = failed(INTERNAL_ERROR);
        }
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        audit.record(new InvocationAudit.Event(request.requestId(), Instant.now(), request.clientId(),
                route.toolName(), result.outcome(), durationMs));
        metrics.record(result.outcome(), durationMs);
        return result;
    }

    private Result execute(OrderRoute route, Map<String, Object> arguments, McpRequest request) {
        if (arguments == null || !ARGUMENT_NAMES.containsAll(arguments.keySet())
                || !(arguments.get("orderId") instanceof String orderId) || !ORDER_ID.matcher(orderId).matches()) {
            return failed(INVALID_ARGUMENTS);
        }
        String tag = null;
        if (arguments.containsKey("tag")) {
            if (!(arguments.get("tag") instanceof String value) || !validTag(value, route.tag())) {
                return failed(INVALID_ARGUMENTS);
            }
            tag = value;
        }
        if (!catalog.isApproved(route)) {
            return failed(TOOL_UNAVAILABLE);
        }
        return new Result(SUCCESS, upstream.fetch(route.kind(), orderId, tag, request.requestId()));
    }

    private boolean validTag(String value, OrderRoute.ParameterSchema schema) {
        int length = value.codePointCount(0, value.length());
        return length >= schema.minLength() && length <= schema.maxLength()
                && !NON_PRINTING.matcher(value).find();
    }

    private Result failed(InvocationOutcome outcome) {
        return new Result(outcome, null);
    }

    public record Result(InvocationOutcome outcome, ObjectNode payload) {}
}
