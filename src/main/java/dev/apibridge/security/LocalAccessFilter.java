package dev.apibridge.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.apibridge.admin.ApiProblem;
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
    private final byte[] toolToken;
    private final ObjectMapper json;

    LocalAccessFilter(@Value("${apibridge.admin-token}") String adminToken,
                      @Value("${apibridge.tool-token}") String toolToken, ObjectMapper json) {
        if (!validToken(adminToken) || !validToken(toolToken) || adminToken.equals(toolToken)) {
            throw new IllegalArgumentException("Configure distinct admin and tool bearer tokens of 32–128 URL-safe characters");
        }
        this.adminToken = adminToken.getBytes(StandardCharsets.UTF_8);
        this.toolToken = toolToken.getBytes(StandardCharsets.UTF_8);
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; "
                + "connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'");

        String host = "127.0.0.1:" + request.getLocalPort();
        List<String> origins = Collections.list(request.getHeaders("Origin"));
        String path = request.getServletPath();
        if (!"127.0.0.1".equals(request.getRemoteAddr())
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

        byte[] expected = OrdersToolServer.PATH.equals(path) ? toolToken : adminToken;
        List<String> authorizations = Collections.list(request.getHeaders("Authorization"));
        if (authorizations.size() != 1 || !matchesBearer(authorizations.getFirst(), expected)) {
            response.setHeader("WWW-Authenticate", "Bearer");
            new ApiProblem(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                    "A valid bearer token is required for this endpoint.").writeTo(response, json);
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean matchesBearer(String value, byte[] expected) {
        return value.regionMatches(true, 0, "Bearer ", 0, 7)
                && MessageDigest.isEqual(expected, value.substring(7).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean validToken(String token) {
        return token.matches("[A-Za-z0-9_-]{32,128}");
    }
}
