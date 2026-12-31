package dev.apibridge.execution;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.apibridge.catalog.FixtureRoute;
import dev.apibridge.mcp.McpRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static dev.apibridge.execution.InvocationOutcome.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

class FixtureUpstreamTest {
    private static final UUID REQUEST_ID = UUID.fromString("ea835626-3c4b-4726-88b3-f876f9ae1883");
    private final ObjectMapper json = new ObjectMapper();
    private HttpServer stub;
    private FixtureUpstream upstream;
    private AtomicInteger calls;

    @BeforeEach
    void startStub() throws IOException {
        calls = new AtomicInteger();
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        stub.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        upstream = new FixtureUpstream(URI.create("http://127.0.0.1:" + stub.getAddress().getPort()),
                "Bearer test-fixture-token", json);
        stub.start();
    }

    @AfterEach
    void stopStub() {
        if (upstream != null) upstream.stop();
        if (stub != null) {
            stub.stop(0);
            if (stub.getExecutor() instanceof java.util.concurrent.ExecutorService executor) {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void sendsOneFixedGetAndEncodesUnicodeAndQueryDelimiters() {
        stub.createContext("/orders", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                assertThat(exchange.getRequestHeaders().getFirst(McpRequest.HEADER)).isEqualTo(REQUEST_ID.toString());
                assertThat(exchange.getRequestMethod()).isEqualTo("GET");
                assertThat(exchange.getRequestURI().getRawPath()).isEqualTo("/orders/A-100");
                assertThat(exchange.getRequestURI().getRawQuery()).isEqualTo("tag=QA%20%2B%20caf%C3%A9%20%26%20test%3D1");
                assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer test-fixture-token");
                respond(exchange, 200, "application/json", "{\"id\":\"A-100\",\"status\":\"SHIPPED\",\"totalCents\":4999}", false);
            }
        });
        assertThat(upstream.fetch(FixtureRoute.Kind.DETAILS, "A-100", "QA + café & test=1", REQUEST_ID).path("id").asText()).isEqualTo("A-100");
        assertThat(calls).hasValue(1);
    }

    @Test
    void rejectsNonSuccessWithoutFollowingRedirectsOrRetrying() {
        stub.createContext("/orders", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                switch (path) {
                    case "/orders/missing" -> respond(exchange, 404, "text/plain", "private details", false);
                    case "/orders/limited" -> respond(exchange, 429, "text/plain", "private details", false);
                    case "/orders/error" -> respond(exchange, 500, "text/plain", "private details", false);
                    default -> {
                        exchange.getResponseHeaders().set("Location", "/unexpected");
                        exchange.sendResponseHeaders(302, -1);
                    }
                }
            }
        });
        stub.createContext("/unexpected", exchange -> {
            calls.incrementAndGet();
            exchange.close();
        });
        assertFailure("missing", ORDER_NOT_FOUND);
        assertFailure("limited", UPSTREAM_RATE_LIMITED);
        assertFailure("error", UPSTREAM_REJECTED);
        assertFailure("redirect", UPSTREAM_REJECTED);
        assertThat(calls).hasValue(4);
    }

    @Test
    void rejectsMalformedNonObjectWrongTypeAndOversizedBodies() {
        stub.createContext("/orders", exchange -> {
            try (exchange) {
                switch (exchange.getRequestURI().getPath()) {
                    case "/orders/malformed" -> respond(exchange, 200, "application/json", "{", false);
                    case "/orders/array" -> respond(exchange, 200, "application/json", "[]", false);
                    case "/orders/wrong-type" -> respond(exchange, 200, "text/html", "{}", false);
                    case "/orders/fixed" -> respond(exchange, 200, "application/json", oversized(), false);
                    default -> respond(exchange, 200, "application/json", oversized(), true);
                }
            }
        });
        assertFailure("malformed", INVALID_UPSTREAM_RESPONSE);
        assertFailure("array", INVALID_UPSTREAM_RESPONSE);
        assertFailure("wrong-type", INVALID_UPSTREAM_RESPONSE);
        assertFailure("fixed", RESPONSE_TOO_LARGE);
        assertFailure("chunked", RESPONSE_TOO_LARGE);
    }

    @Test
    void validatesTheRouteSpecificResponseEnvelope() {
        stub.createContext("/orders", exchange -> {
            try (exchange) {
                String payload = switch (exchange.getRequestURI().getPath()) {
                    case "/orders/missing" -> "{\"id\":\"missing\",\"status\":\"SHIPPED\"}";
                    case "/orders/wrong" -> "{\"id\":\"wrong\",\"status\":42,\"totalCents\":4999}";
                    case "/orders/negative" -> "{\"id\":\"negative\",\"status\":\"SHIPPED\",\"totalCents\":-1}";
                    case "/orders/decimal" -> "{\"id\":\"decimal\",\"status\":\"SHIPPED\",\"totalCents\":1.5}";
                    case "/orders/extra" -> "{\"id\":\"extra\",\"status\":\"SHIPPED\",\"totalCents\":4999,\"unexpected\":true}";
                    case "/orders/tag" -> "{\"id\":\"tag\",\"status\":\"SHIPPED\",\"totalCents\":4999,\"tag\":null}";
                    case "/orders/A-100/status" -> "{\"id\":\"A-100\",\"status\":\"SHIPPED\",\"tag\":\"demo\"}";
                    default -> "{\"id\":\"A-100\",\"status\":\"SHIPPED\",\"totalCents\":4999}";
                };
                respond(exchange, 200, "application/json", payload, false);
            }
        });
        for (String id : new String[]{"missing", "wrong", "negative", "decimal", "extra", "tag"}) {
            assertFailure(id, INVALID_UPSTREAM_RESPONSE);
        }
        assertThat(upstream.fetch(FixtureRoute.Kind.STATUS, "A-100", "demo", REQUEST_ID).path("status").asText())
                .isEqualTo("SHIPPED");
        assertThatThrownBy(() -> upstream.fetch(FixtureRoute.Kind.STATUS, "unexpected", null, REQUEST_ID))
                .isInstanceOfSatisfying(FixtureUpstream.Failure.class, failure ->
                        assertThat(failure.outcome()).isEqualTo(INVALID_UPSTREAM_RESPONSE));
    }

    @Test
    void deadlineCoversABodyThatStallsAfterHeaders() {
        var headersSent = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        stub.createContext("/orders", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                headersSent.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            assertTimeout(Duration.ofSeconds(4), () -> assertFailure("slow", UPSTREAM_TIMEOUT));
            assertThat(headersSent.getCount()).isZero();
        } finally {
            release.countDown();
        }
    }

    @Test
    void acceptsOnlyAnExplicitNumericLoopbackOrigin() {
        for (String origin : new String[]{"https://127.0.0.1:1234", "http://localhost:1234",
                "http://169.254.169.254:1234", "http://10.0.0.2:1234", "http://127.0.0.1:1234/path"}) {
            assertThatThrownBy(() -> new FixtureUpstream(URI.create(origin), "test", json))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private String oversized() {
        return "{\"data\":\"" + "x".repeat(FixtureUpstream.MAX_RESPONSE_BYTES) + "\"}";
    }

    private void assertFailure(String id, InvocationOutcome outcome) {
        assertThatThrownBy(() -> upstream.fetch(FixtureRoute.Kind.DETAILS, id, null, REQUEST_ID)).isInstanceOfSatisfying(FixtureUpstream.Failure.class, failure ->
                assertThat(failure.outcome()).isEqualTo(outcome));
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body, boolean chunked)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, chunked ? 0 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
