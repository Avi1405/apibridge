package dev.apibridge.catalog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import dev.apibridge.admin.ApiProblem;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class SourceCatalogs {
    private static final String DEFAULT_SOURCE = "orders";
    private static final int MAX_SOURCES = 8;
    private static final Pattern SOURCE_ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private final Map<String, OperationCatalog> catalogs;

    SourceCatalogs(OrdersContract contract, @Value("${apibridge.additional-orders-sources:}") String additionalSources) {
        var configured = new LinkedHashMap<String, OperationCatalog>();
        configured.put(DEFAULT_SOURCE, new OperationCatalog(DEFAULT_SOURCE, contract));
        if (!additionalSources.isBlank()) {
            for (String value : additionalSources.split(",", -1)) {
                String id = value.strip();
                if (!SOURCE_ID.matcher(id).matches() || configured.containsKey(id) || configured.size() == MAX_SOURCES) {
                    throw new IllegalArgumentException("Configure up to seven distinct additional Orders source IDs matching "
                            + SOURCE_ID.pattern() + ". The orders ID is reserved.");
                }
                configured.put(id, new OperationCatalog(id, contract));
            }
        }
        catalogs = Collections.unmodifiableMap(configured);
    }

    public List<String> ids() {
        return List.copyOf(catalogs.keySet());
    }

    public OperationCatalog resolve(String sourceId) {
        var catalog = catalogs.get(sourceId == null ? DEFAULT_SOURCE : sourceId);
        if (catalog == null) {
            throw new ApiProblem(HttpStatus.NOT_FOUND, "SOURCE_NOT_FOUND", "Select an application-configured source.");
        }
        return catalog;
    }
}
