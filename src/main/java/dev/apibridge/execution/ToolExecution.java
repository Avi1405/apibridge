package dev.apibridge.execution;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.apibridge.catalog.OperationCatalog;
import dev.apibridge.catalog.FixtureRoute;
import dev.apibridge.mcp.McpRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import static dev.apibridge.execution.InvocationOutcome.*;

@Service
public class ToolExecution {
    private static final Logger LOG = LoggerFactory.getLogger(ToolExecution.class);
    private static final Pattern RESOURCE_ID = Pattern.compile(FixtureRoute.ID_PATTERN);
    private static final Pattern NON_PRINTING = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

    private final FixtureUpstream upstream;
    private final InvocationAudit audit;
    private final BridgeMetrics metrics;

    ToolExecution(FixtureUpstream upstream, InvocationAudit audit, BridgeMetrics metrics) {
        this.upstream = upstream;
        this.audit = audit;
        this.metrics = metrics;
    }

    public Result invoke(OperationCatalog catalog, FixtureRoute route, Map<String, Object> arguments, McpRequest request) {
        long start = System.nanoTime();
        Result result;
        try {
            result = execute(catalog, route, arguments, request);
        } catch (FixtureUpstream.Failure e) {
            result = failed(e.outcome());
        } catch (RuntimeException e) {
            LOG.error("Unexpected tool execution failure for invocation {} ({})", request.requestId(), e.getClass().getSimpleName());
            result = failed(INTERNAL_ERROR);
        }
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        audit.record(new InvocationAudit.Event(request.requestId(), Instant.now(), request.clientId(),
                catalog.toolName(route), result.outcome(), durationMs));
        metrics.record(result.outcome(), durationMs);
        return result;
    }

    private Result execute(OperationCatalog catalog, FixtureRoute route, Map<String, Object> arguments, McpRequest request) {
        String idParameter = route.kind().idParameter();
        if (arguments == null || arguments.keySet().stream().anyMatch(name -> !idParameter.equals(name) && !"tag".equals(name))
                || !(arguments.get(idParameter) instanceof String id) || !RESOURCE_ID.matcher(id).matches()) {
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
        return new Result(SUCCESS, upstream.fetch(route.kind(), id, tag, request.requestId()));
    }

    private boolean validTag(String value, FixtureRoute.ParameterSchema schema) {
        int length = value.codePointCount(0, value.length());
        return length >= schema.minLength() && length <= schema.maxLength()
                && !NON_PRINTING.matcher(value).find();
    }

    private Result failed(InvocationOutcome outcome) {
        return new Result(outcome, null);
    }

    public record Result(InvocationOutcome outcome, ObjectNode payload) {}
}
