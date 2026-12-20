package dev.apibridge.demo;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.apibridge.catalog.OrderRoute;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

@Component
public class OrdersFixture {
    private static final Map<String, Order> ORDERS = Map.of(
            "A-100", new Order("SHIPPED", 4999),
            "A-101", new Order("PROCESSING", 1250)
    );

    private final HttpServer server;
    private final ObjectMapper json;
    private final String bearer;

    OrdersFixture(ObjectMapper json) throws IOException {
        this.json = json;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        bearer = "Bearer " + HexFormat.of().formatHex(random);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.createContext("/orders", this::handle);
        server.start();
    }

    public URI origin() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public String authorizationHeader() {
        return bearer;
    }

    @PreDestroy
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (authorization == null || !MessageDigest.isEqual(bearer.getBytes(StandardCharsets.UTF_8),
                    authorization.getBytes(StandardCharsets.UTF_8))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            String path = exchange.getRequestURI().getRawPath();
            String relative = path.startsWith("/orders/") ? path.substring("/orders/".length()) : "";
            boolean statusOnly = relative.endsWith("/status");
            String id = statusOnly ? relative.substring(0, relative.length() - "/status".length()) : relative;
            Order order = id.matches(OrderRoute.ORDER_ID_PATTERN) ? ORDERS.get(id) : null;
            if (order == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }

            var payload = json.createObjectNode().put("id", id).put("status", order.status());
            if (!statusOnly) {
                payload.put("totalCents", order.totalCents());
            }
            String rawQuery = exchange.getRequestURI().getRawQuery();
            if (rawQuery != null) {
                if (!rawQuery.startsWith("tag=") || rawQuery.contains("&")) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                payload.put("tag", URLDecoder.decode(rawQuery.substring(4), StandardCharsets.UTF_8));
            }

            byte[] body = json.writeValueAsBytes(payload);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private record Order(String status, int totalCents) {}
}
