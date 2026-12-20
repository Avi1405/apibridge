package dev.apibridge.execution;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

import org.springframework.stereotype.Component;

@Component
public class BridgeMetrics {
    private final EnumMap<InvocationOutcome, Long> outcomes = new EnumMap<>(InvocationOutcome.class);
    private final LongAdder rateLimitedRequests = new LongAdder();
    private long invocations;
    private long totalDurationMs;

    synchronized void record(InvocationOutcome outcome, long durationMs) {
        outcomes.merge(outcome, 1L, Long::sum);
        invocations++;
        totalDurationMs += durationMs;
    }

    public void recordRateLimitedRequest() {
        rateLimitedRequests.increment();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(invocations, totalDurationMs, rateLimitedRequests.sum(), Map.copyOf(outcomes));
    }

    public record Snapshot(long invocations, long totalDurationMs, long rateLimitedRequests,
                           Map<InvocationOutcome, Long> outcomes) {}
}
