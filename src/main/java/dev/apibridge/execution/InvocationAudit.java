package dev.apibridge.execution;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

@Component
public class InvocationAudit {
    private static final int LIMIT = 100;
    private final ArrayDeque<Event> events = new ArrayDeque<>(LIMIT);

    synchronized void record(Event event) {
        if (events.size() == LIMIT) {
            events.removeLast();
        }
        events.addFirst(event);
    }

    public synchronized List<Event> latest() {
        return List.copyOf(events);
    }

    public record Event(UUID invocationId, Instant occurredAt, String clientId, String tool, InvocationOutcome outcome,
                        long durationMs) {}
}
