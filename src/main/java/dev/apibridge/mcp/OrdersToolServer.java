package dev.apibridge.mcp;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.apibridge.catalog.OperationCatalog;
import dev.apibridge.catalog.OrderRoute;
import dev.apibridge.execution.InvocationOutcome;
import dev.apibridge.execution.OrderExecution;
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
public class OrdersToolServer {
    public static final String PATH = "/mcp";
    private final OperationCatalog catalog;
    private final OrderExecution execution;
    private final HttpServletStatelessServerTransport transport;
    private final McpStatelessSyncServer server;

    OrdersToolServer(OperationCatalog catalog, OrderExecution execution, ObjectMapper json) {
        this.catalog = catalog;
        this.execution = execution;
        var mapper = new JacksonMcpJsonMapper(json);
        transport = HttpServletStatelessServerTransport.builder()
                .messageEndpoint(PATH)
                .maxRequestSize(16 * 1024)
                .jsonMapper(mapper)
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

    public OperationCatalog.OperationView setApproval(String operationId, boolean approved) {
        return catalog.setApproval(operationId, approved, this::expose);
    }

    private void expose(OrderRoute route, boolean enabled) {
        if (!enabled) {
            server.removeTool(route.toolName());
            return;
        }

        var schema = new JsonSchema("object", Map.of("orderId", route.orderId().jsonSchema(), "tag",
                route.tag().jsonSchema()), List.of("orderId"), false, null, null);
        var tool = Tool.builder()
                .name(route.toolName())
                .description("Retrieve a synthetic order by ID. The optional tag is echoed by the Orders API.")
                .inputSchema(schema)
                .build();
        server.addTool(new SyncToolSpecification(tool,
                (context, request) -> call(route, request.arguments())));
    }

    private CallToolResult call(OrderRoute route, Map<String, Object> arguments) {
        var result = execution.invoke(route, arguments);
        if (result.outcome() == InvocationOutcome.SUCCESS) {
            return CallToolResult.builder()
                    .structuredContent(result.payload())
                    .addTextContent(result.payload().toString())
                    .build();
        }
        return CallToolResult.builder()
                .isError(true)
                .addTextContent(result.outcome().name() + ": " + result.outcome().message())
                .build();
    }

    @PreDestroy
    void close() {
        server.close();
    }
}
