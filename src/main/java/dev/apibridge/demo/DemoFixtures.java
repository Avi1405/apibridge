package dev.apibridge.demo;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.Function;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.apibridge.catalog.FixtureRoute;
import dev.apibridge.catalog.FixtureSource;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

@Component
public class DemoFixtures {
    private static final Map<String, Order> ORDERS = Map.of(
            "A-100", new Order("SHIPPED", 4999),
            "A-101", new Order("PROCESSING", 1250)
    );
    private static final Map<String, Integer> INVENTORY = Map.of("SKU-100", 17, "SKU-200", 0);

    private final Map<FixtureSource, Listener> listeners = new EnumMap<>(FixtureSource.class);
    private final ObjectMapper json;

    DemoFixtures(ObjectMapper json) throws IOException {
        this.json = json;
        try {
            start(FixtureSource.ORDERS, "/orders/", this::order);
            start(FixtureSource.INVENTORY, "/inventory/", this::inventory);
        } catch (IOException | RuntimeException failure) {
            stop();
            throw failure;
        }
    }

    private void start(FixtureSource source, String prefix, Function<String, ObjectNode> lookup) throws IOException {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String bearer = "Bearer " + HexFormat.of().formatHex(random);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        listeners.put(source, new Listener(server, bearer));
        server.createContext(prefix, exchange -> handle(exchange, prefix, bearer, lookup));
        server.start();
    }

    public URI origin(FixtureSource source) {
        return URI.create("http://127.0.0.1:" + listeners.get(source).server().getAddress().getPort());
    }

    public String authorizationHeader(FixtureSource source) {
        return listeners.get(source).bearer();
    }

    @PreDestroy
    void stop() {
        listeners.values().forEach(listener -> listener.server().stop(0));
    }

    private void handle(HttpExchange exchange, String prefix, String bearer, Function<String, ObjectNode> lookup)
            throws IOException {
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
            ObjectNode payload = path.startsWith(prefix) ? lookup.apply(path.substring(prefix.length())) : null;
            if (payload == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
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

    private ObjectNode order(String relative) {
        boolean statusOnly = relative.endsWith("/status");
        String id = statusOnly ? relative.substring(0, relative.length() - "/status".length()) : relative;
        Order order = id.matches(FixtureRoute.ID_PATTERN) ? ORDERS.get(id) : null;
        if (order == null) {
            return null;
        }
        var payload = json.createObjectNode().put("id", id).put("status", order.status());
        if (!statusOnly) {
            payload.put("totalCents", order.totalCents());
        }
        return payload;
    }

    private ObjectNode inventory(String sku) {
        Integer available = sku.matches(FixtureRoute.ID_PATTERN) ? INVENTORY.get(sku) : null;
        return available == null ? null : json.createObjectNode().put("sku", sku).put("available", available);
    }

    private record Listener(HttpServer server, String bearer) {}
    private record Order(String status, int totalCents) {}
}
