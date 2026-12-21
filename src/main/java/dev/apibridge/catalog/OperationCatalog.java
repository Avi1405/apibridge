package dev.apibridge.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.apibridge.admin.ApiProblem;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class OperationCatalog {
    private final OrdersContract contract;
    private Map<String, OrdersContract.Entry> entries = Map.of();
    private final Map<String, OrderRoute> approved = new HashMap<>();
    private UUID revision = UUID.randomUUID();

    OperationCatalog(OrdersContract contract) {
        this.contract = contract;
    }

    public synchronized Snapshot importDemo() throws IOException {
        if (entries.isEmpty()) {
            try (InputStream input = new ClassPathResource("demo/orders.openapi.json").getInputStream()) {
                entries = contract.read(input);
                revision = UUID.randomUUID();
            }
        }
        return snapshot();
    }

    public Preview preview(InputStream input) throws IOException {
        var candidate = readCandidate(input);
        synchronized (this) {
            return new Preview(revision, candidate.values().stream().map(this::view).toList(),
                    revokedApprovals(candidate));
        }
    }

    public Snapshot upload(InputStream input, String expectedRevision, Consumer<OrderRoute> hide) throws IOException {
        var candidate = readCandidate(input);
        synchronized (this) {
            if (expectedRevision != null && !revision.toString().equals(expectedRevision)) {
                throw new ApiProblem(HttpStatus.CONFLICT, "CATALOG_CHANGED", "Preview the contract again before applying it.");
            }
            for (String id : revokedApprovals(candidate)) {
                hide.accept(approved.get(id));
                approved.remove(id);
            }
            entries = candidate;
            revision = UUID.randomUUID();
            return snapshot();
        }
    }

    private Map<String, OrdersContract.Entry> readCandidate(InputStream input) throws IOException {
        try {
            return contract.read(input);
        } catch (OrdersContract.Rejected rejection) {
            HttpStatus status = switch (rejection.reason()) {
                case INVALID_JSON -> HttpStatus.BAD_REQUEST;
                case CONTRACT_TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
                case INVALID_OPENAPI -> HttpStatus.UNPROCESSABLE_ENTITY;
            };
            throw new ApiProblem(status, rejection.reason().name(), rejection.getMessage());
        }
    }

    private List<String> revokedApprovals(Map<String, OrdersContract.Entry> candidate) {
        return approved.entrySet().stream().filter(approval -> {
            var replacement = candidate.get(approval.getKey());
            return replacement == null || !approval.getValue().equals(replacement.route());
        }).map(Map.Entry::getKey).sorted().toList();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(!entries.isEmpty(), entries.values().stream().map(this::view).toList());
    }

    public synchronized OperationView setApproval(String id, boolean enabled, BiConsumer<OrderRoute, Boolean> expose) {
        var entry = entries.get(id);
        if (entry == null) {
            throw new ApiProblem(HttpStatus.NOT_FOUND, "OPERATION_NOT_FOUND", "Import the contract and select a listed operation.");
        }
        OrderRoute route = entry.route();
        if (route == null) {
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "OPERATION_INELIGIBLE", "Only configured read-only operations can be selected.");
        }
        if (enabled != isApproved(route)) {
            expose.accept(route, enabled);
            if (enabled) {
                approved.put(id, route);
            } else {
                approved.remove(id);
            }
            revision = UUID.randomUUID();
        }
        return view(entry);
    }

    public synchronized boolean isApproved(OrderRoute route) {
        return route.equals(approved.get(route.kind().operationId()));
    }

    private OperationView view(OrdersContract.Entry entry) {
        OrderRoute route = entry.route();
        return new OperationView(entry.operationId(), entry.method(), entry.path(),
                route != null, route != null && isApproved(route), route == null ? null : route.toolName());
    }

    public record Snapshot(boolean imported, List<OperationView> operations) {}

    public record Preview(UUID catalogRevision, List<OperationView> operations, List<String> revokedOperationIds) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OperationView(String operationId, String method, String path, boolean eligible,
                                boolean approved, String toolName) {}
}
