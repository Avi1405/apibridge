package dev.apibridge.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.apibridge.admin.ApiProblem;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;

public class OperationCatalog {
    private static final String PREVIEW_MAC = "HmacSHA256";
    private final String sourceId;
    private final FixtureSource source;
    private final FixtureContract contract;
    private final SecretKeySpec previewKey = newPreviewKey();
    private Map<String, FixtureContract.Entry> entries = Map.of();
    private final Map<String, FixtureRoute> approved = new HashMap<>();
    private UUID revision = UUID.randomUUID();

    OperationCatalog(String sourceId, FixtureSource source, FixtureContract contract) {
        this.sourceId = sourceId;
        this.source = source;
        this.contract = contract;
    }

    public String toolName(FixtureRoute route) {
        return sourceId + "_" + route.kind().operationId();
    }

    public synchronized Snapshot importDemo() throws IOException {
        if (entries.isEmpty()) {
            try (InputStream input = new ClassPathResource(source.contractResource()).getInputStream()) {
                entries = contract.read(source, input).entries();
                revision = UUID.randomUUID();
            }
        }
        return snapshot();
    }

    public Preview preview(InputStream input) throws IOException {
        var candidate = readCandidate(input);
        synchronized (this) {
            return new Preview(revision, signPreview(candidate.digest()),
                    candidate.entries().values().stream().map(this::view).toList(),
                    revokedApprovals(candidate.entries()));
        }
    }

    public Snapshot upload(InputStream input, String expectedRevision, String previewToken, Consumer<FixtureRoute> hide)
            throws IOException {
        var candidate = readCandidate(input);
        synchronized (this) {
            verifyPreview(candidate.digest(), expectedRevision, previewToken);
            for (String id : revokedApprovals(candidate.entries())) {
                hide.accept(approved.get(id));
                approved.remove(id);
            }
            entries = candidate.entries();
            revision = UUID.randomUUID();
            return snapshot();
        }
    }

    private void verifyPreview(String digest, String expectedRevision, String previewToken) {
        if (expectedRevision == null && previewToken == null) {
            return;
        }
        if (expectedRevision == null || expectedRevision.isBlank() || previewToken == null || previewToken.isBlank()) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "PREVIEW_REQUIRED", "Supply both headers returned by the import preview.");
        }
        if (!revision.toString().equals(expectedRevision)) {
            throw new ApiProblem(HttpStatus.CONFLICT, "CATALOG_CHANGED", "Preview the contract again before applying it.");
        }
        if (!MessageDigest.isEqual(signPreview(digest).getBytes(StandardCharsets.US_ASCII),
                previewToken.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiProblem(HttpStatus.CONFLICT, "PREVIEW_MISMATCH", "The document does not match the review. Preview it again before applying it.");
        }
    }

    private static SecretKeySpec newPreviewKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new SecretKeySpec(key, PREVIEW_MAC);
    }

    private String signPreview(String digest) {
        try {
            Mac mac = Mac.getInstance(PREVIEW_MAC);
            mac.init(previewKey);
            return HexFormat.of().formatHex(mac.doFinal((revision + ":" + digest).getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Preview authentication is unavailable", e);
        }
    }

    private FixtureContract.Candidate readCandidate(InputStream input) throws IOException {
        try {
            return contract.read(source, input);
        } catch (FixtureContract.Rejected rejection) {
            HttpStatus status = switch (rejection.reason()) {
                case INVALID_JSON -> HttpStatus.BAD_REQUEST;
                case CONTRACT_TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
                case INVALID_OPENAPI -> HttpStatus.UNPROCESSABLE_ENTITY;
            };
            throw new ApiProblem(status, rejection.reason().name(), rejection.getMessage());
        }
    }

    private List<String> revokedApprovals(Map<String, FixtureContract.Entry> candidate) {
        return approved.entrySet().stream().filter(approval -> {
            var replacement = candidate.get(approval.getKey());
            return replacement == null || !approval.getValue().equals(replacement.route());
        }).map(Map.Entry::getKey).sorted().toList();
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(!entries.isEmpty(), entries.values().stream().map(this::view).toList());
    }

    public synchronized OperationView setApproval(String id, boolean enabled, BiConsumer<FixtureRoute, Boolean> expose) {
        var entry = entries.get(id);
        if (entry == null) {
            throw new ApiProblem(HttpStatus.NOT_FOUND, "OPERATION_NOT_FOUND", "Import the contract and select a listed operation.");
        }
        FixtureRoute route = entry.route();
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

    public synchronized boolean isApproved(FixtureRoute route) {
        return route.equals(approved.get(route.kind().operationId()));
    }

    private OperationView view(FixtureContract.Entry entry) {
        FixtureRoute route = entry.route();
        return new OperationView(entry.operationId(), entry.method(), entry.path(),
                route != null, route != null && isApproved(route), route == null ? null : toolName(route));
    }

    public record Snapshot(boolean imported, List<OperationView> operations) {}

    public record Preview(UUID catalogRevision, String previewToken, List<OperationView> operations,
                          List<String> revokedOperationIds) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OperationView(String operationId, String method, String path, boolean eligible,
                                boolean approved, String toolName) {}
}
