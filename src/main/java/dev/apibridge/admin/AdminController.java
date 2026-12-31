package dev.apibridge.admin;

import java.io.IOException;
import java.util.List;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.apibridge.catalog.OperationCatalog;
import dev.apibridge.catalog.SourceCatalogs;
import dev.apibridge.execution.BridgeMetrics;
import dev.apibridge.execution.InvocationAudit;
import dev.apibridge.mcp.BridgeToolServer;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class AdminController {
    private static final int MAX_APPROVAL_BYTES = 1024;
    private final SourceCatalogs sources;
    private final BridgeToolServer tools;
    private final InvocationAudit audit;
    private final ObjectMapper json;
    private final BridgeMetrics metrics;

    AdminController(SourceCatalogs sources, BridgeToolServer tools, InvocationAudit audit, ObjectMapper json, BridgeMetrics metrics) {
        this.sources = sources;
        this.tools = tools;
        this.audit = audit;
        this.json = json;
        this.metrics = metrics;
    }

    @GetMapping("/sources")
    SourceSnapshot listSources() {
        return new SourceSnapshot(sources.ids());
    }

    @PostMapping("/imports/demo")
    OperationCatalog.Snapshot importDemo(@RequestParam(name = "sourceId", required = false) String sourceId) throws IOException {
        return sources.resolve(sourceId).importDemo();
    }

    @PostMapping("/imports/openapi")
    OperationCatalog.Snapshot uploadOpenApi(@RequestParam(name = "sourceId", required = false) String sourceId,
                                            HttpServletRequest request) throws IOException {
        var catalog = sources.resolve(sourceId);
        validateOpenApiRequest(request);
        return tools.upload(catalog, request.getInputStream(), request.getHeader("X-APIBridge-Catalog-Revision"),
                request.getHeader("X-APIBridge-Preview-Token"));
    }

    @PostMapping("/imports/openapi/preview")
    OperationCatalog.Preview previewOpenApi(@RequestParam(name = "sourceId", required = false) String sourceId,
                                            HttpServletRequest request) throws IOException {
        var catalog = sources.resolve(sourceId);
        validateOpenApiRequest(request);
        return catalog.preview(request.getInputStream());
    }

    private void validateOpenApiRequest(HttpServletRequest request) {
        String encoding = request.getHeader("Content-Encoding");
        if (!isJson(request.getContentType()) || (encoding != null && !"identity".equalsIgnoreCase(encoding))) {
            throw new ApiProblem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                    "Send an uncompressed OpenAPI JSON document with Content-Type application/json.");
        }
    }

    @GetMapping("/operations")
    OperationCatalog.Snapshot listOperations(@RequestParam(name = "sourceId", required = false) String sourceId) {
        return sources.resolve(sourceId).snapshot();
    }

    @PutMapping("/operations/{operationId}/approval")
    OperationCatalog.OperationView setApproval(@PathVariable String operationId,
                                               @RequestParam(name = "sourceId", required = false) String sourceId,
                                               HttpServletRequest request) throws IOException {
        var catalog = sources.resolve(sourceId);
        if (!isJson(request.getContentType())) {
            throw new ApiProblem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                    "Send a JSON approval object with Content-Type application/json.");
        }
        byte[] body = request.getInputStream().readNBytes(MAX_APPROVAL_BYTES + 1);
        if (body.length > MAX_APPROVAL_BYTES) {
            throw new ApiProblem(HttpStatus.PAYLOAD_TOO_LARGE, "APPROVAL_TOO_LARGE", "Use a small approval object.");
        }
        try {
            var approval = json.readTree(body);
            if (approval != null && approval.isObject() && approval.size() == 1
                    && approval.path("approved").isBoolean()) {
                return tools.setApproval(catalog, operationId, approval.get("approved").booleanValue());
            }
        } catch (JacksonException e) {
            throw invalidApproval();
        }
        throw invalidApproval();
    }

    @GetMapping("/audit")
    AuditSnapshot listAudit() {
        return new AuditSnapshot(audit.latest());
    }

    @GetMapping("/metrics")
    BridgeMetrics.Snapshot metrics() {
        return metrics.snapshot();
    }

    private ApiProblem invalidApproval() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "INVALID_APPROVAL", "Provide one boolean property named approved.");
    }

    private boolean isJson(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            return MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(contentType));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    record SourceSnapshot(List<String> sourceIds) {}

    record AuditSnapshot(List<InvocationAudit.Event> events) {}
}
