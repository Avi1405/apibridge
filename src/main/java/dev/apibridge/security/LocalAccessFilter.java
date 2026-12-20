package dev.apibridge.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.apibridge.admin.ApiProblem;
import dev.apibridge.execution.BridgeMetrics;
import dev.apibridge.mcp.McpRequest;
import dev.apibridge.mcp.OrdersToolServer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class LocalAccessFilter extends OncePerRequestFilter {
    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/", "/index.html", "/dashboard.js", "/dashboard.css", "/openapi.yaml"
    );
    private final byte[] adminToken;
    private final ToolClients toolClients;
    private final boolean containerMode;
    private final ObjectMapper json;
    private final BridgeMetrics metrics;

    LocalAccessFilter(@Value("${apibridge.admin-token}") String adminToken,
                      @Value("${apibridge.tool-token}") String toolToken,
                      @Value("${apibridge.tool-clients}") String additionalClients,
                      @Value("${apibridge.requests-per-minute}") int requestsPerMinute,
                      @Value("${apibridge.container-mode}") boolean containerMode,
                      ObjectMapper json, BridgeMetrics metrics) {
        this.toolClients = new ToolClients(adminToken, toolToken, additionalClients, requestsPerMinute);
        this.adminToken = adminToken.getBytes(StandardCharsets.UTF_8);
        this.containerMode = containerMode;
        this.json = json;
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID requestId = UUID.randomUUID();
        response.setHeader(McpRequest.HEADER, requestId.toString());
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; "
                + "connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'");

        String host = "127.0.0.1:" + request.getLocalPort();
        List<String> origins = Collections.list(request.getHeaders("Origin"));
        String path = request.getServletPath();
        if ((!containerMode && !"127.0.0.1".equals(request.getRemoteAddr()))
                || !Collections.list(request.getHeaders("Host")).equals(List.of(host))
                || (!origins.isEmpty() && !origins.equals(List.of("http://" + host)))
                || !request.getRequestURI().equals(path)) {
            new ApiProblem(HttpStatus.FORBIDDEN, "LOCAL_ACCESS_REQUIRED",
                    "Use the canonical loopback address and a same-origin client.").writeTo(response, json);
            return;
        }

        if (PUBLIC_PATHS.contains(path) && ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))) {
            chain.doFilter(request, response);
            return;
        }

        List<String> authorizations = Collections.list(request.getHeaders("Authorization"));
        String token = authorizations.size() == 1 ? bearerToken(authorizations.getFirst()) : null;
        if (OrdersToolServer.PATH.equals(path)) {
            ToolClients.Client client = toolClients.authenticate(token);
            if (client == null) {
                unauthorized(response);
                return;
            }
            if ("POST".equals(request.getMethod())) {
                long retryAfter = client.retryAfterSeconds();
                if (retryAfter > 0) {
                    metrics.recordRateLimitedRequest();
                    response.setHeader("Retry-After", Long.toString(retryAfter));
                    new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "CLIENT_RATE_LIMITED",
                            "The MCP client request quota has been reached.").writeTo(response, json);
                    return;
                }
            }
            request.setAttribute(McpRequest.ATTRIBUTE, new McpRequest(requestId, client.id()));
        } else if (!ToolClients.matches(token, adminToken)) {
            unauthorized(response);
            return;
        }
        chain.doFilter(request, response);
    }

    private void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        new ApiProblem(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                "A valid bearer token is required for this endpoint.").writeTo(response, json);
    }

    private static String bearerToken(String value) {
        return value.regionMatches(true, 0, "Bearer ", 0, 7) ? value.substring(7) : null;
    }
}
