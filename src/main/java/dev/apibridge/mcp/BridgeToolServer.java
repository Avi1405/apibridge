package dev.apibridge.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.apibridge.catalog.OperationCatalog;
import dev.apibridge.catalog.FixtureRoute;
import dev.apibridge.execution.InvocationOutcome;
import dev.apibridge.execution.ToolExecution;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.JsonSchema;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

@Component
public class BridgeToolServer {
    public static final String PATH = "/mcp";
    private final ToolExecution execution;
    private final HttpServletStatelessServerTransport transport;
    private final McpStatelessSyncServer server;

    BridgeToolServer(ToolExecution execution, ObjectMapper json) {
        this.execution = execution;
        var mapper = new JacksonMcpJsonMapper(json);
        transport = HttpServletStatelessServerTransport.builder()
                .messageEndpoint(PATH)
                .maxRequestSize(16 * 1024)
                .jsonMapper(mapper)
                .contextExtractor(request -> McpTransportContext.create(Map.of(
                        McpRequest.ATTRIBUTE, request.getAttribute(McpRequest.ATTRIBUTE))))
                .build();
        server = McpServer.sync(transport)
                .serverInfo("apibridge", "0.1.0")
                .capabilities(ServerCapabilities.builder().tools(false).build())
                .jsonMapper(mapper)
                .build();
    }

    @Bean
    ServletRegistrationBean<HttpServletStatelessServerTransport> mcpServlet() {
        var registration = new ServletRegistrationBean<>(transport, PATH);
        registration.setName("apiBridgeMcp");
        return registration;
    }

    public OperationCatalog.OperationView setApproval(OperationCatalog catalog, String operationId, boolean approved) {
        return catalog.setApproval(operationId, approved, (route, enabled) -> expose(catalog, route, enabled));
    }

    public OperationCatalog.Snapshot upload(OperationCatalog catalog, InputStream input, String expectedRevision, String previewToken)
            throws IOException {
        return catalog.upload(input, expectedRevision, previewToken, route -> server.removeTool(catalog.toolName(route)));
    }

    private void expose(OperationCatalog catalog, FixtureRoute route, boolean enabled) {
        if (!enabled) {
            server.removeTool(catalog.toolName(route));
            return;
        }

        String id = route.kind().idParameter();
        var schema = new JsonSchema("object", Map.of(id, route.id().jsonSchema(), "tag",
                route.tag().jsonSchema()), List.of(id), false, null, null);
        var tool = Tool.builder()
                .name(catalog.toolName(route))
                .description(route.kind().description() + " The optional tag is echoed by the fixture.")
                .inputSchema(schema)
                .outputSchema(route.kind().responseSchema().jsonSchema())
                .build();
        server.addTool(new SyncToolSpecification(tool,
                (context, request) -> call(catalog, route, request.arguments(), (McpRequest) context.get(McpRequest.ATTRIBUTE))));
    }

    private CallToolResult call(OperationCatalog catalog, FixtureRoute route, Map<String, Object> arguments, McpRequest request) {
        var result = execution.invoke(catalog, route, arguments, request);
        var response = CallToolResult.builder().meta(Map.of(McpRequest.RESULT_KEY, request.requestId().toString()));
        if (result.outcome() == InvocationOutcome.SUCCESS) {
            return response
                    .structuredContent(result.payload())
                    .addTextContent(result.payload().toString())
                    .build();
        }
        return response
                .isError(true)
                .addTextContent(result.outcome().name() + ": " + result.outcome().message())
                .build();
    }

    @PreDestroy
    void close() {
        server.close();
    }
}
