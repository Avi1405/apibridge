package dev.apibridge.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private OrderRoute approved;

    OperationCatalog(OrdersContract contract) {
        this.contract = contract;
    }

    public synchronized Snapshot importDemo() throws IOException {
        if (entries.isEmpty()) {
            try (InputStream input = new ClassPathResource("demo/orders.openapi.json").getInputStream()) {
                entries = contract.read(input);
            }
        }
        return snapshot();
    }

    public Snapshot upload(InputStream input) throws IOException {
        Map<String, OrdersContract.Entry> candidate;
        try {
            candidate = contract.read(input);
        } catch (OrdersContract.Rejected rejection) {
            HttpStatus status = switch (rejection.reason()) {
                case INVALID_JSON -> HttpStatus.BAD_REQUEST;
                case CONTRACT_TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
                case INVALID_OPENAPI -> HttpStatus.UNPROCESSABLE_ENTITY;
            };
            throw new ApiProblem(status, rejection.reason().name(), rejection.getMessage());
        }
        synchronized (this) {
            // Every valid import contains the same executable fixture route.
            entries = candidate;
            return snapshot();
        }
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
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "OPERATION_INELIGIBLE", "Only the configured read-only operation can be selected.");
        }
        if (enabled != isApproved(route)) {
            expose.accept(route, enabled);
            approved = enabled ? route : null;
        }
        return view(entry);
    }

    public synchronized boolean isApproved(OrderRoute route) {
        return Objects.equals(approved, route);
    }

    private OperationView view(OrdersContract.Entry entry) {
        OrderRoute route = entry.route();
        return new OperationView(entry.operationId(), entry.method(), entry.path(),
                route != null, route != null && isApproved(route), route == null ? null : route.toolName());
    }

    public record Snapshot(boolean imported, List<OperationView> operations) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OperationView(String operationId, String method, String path, boolean eligible,
                                boolean approved, String toolName) {}
}
