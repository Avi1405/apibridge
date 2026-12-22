package dev.apibridge.execution;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.apibridge.catalog.OrderRoute;
import dev.apibridge.demo.OrdersFixture;
import dev.apibridge.mcp.McpRequest;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import static dev.apibridge.execution.InvocationOutcome.*;

@Component
public class OrdersUpstream {
    static final int MAX_RESPONSE_BYTES = 16 * 1024;

    private final URI origin;
    private final String authorization;
    private final ObjectMapper json;
    private final HttpClient client;

    @Autowired
    OrdersUpstream(OrdersFixture fixture, ObjectMapper json) {
        this(fixture.origin(), fixture.authorizationHeader(), json);
    }

    OrdersUpstream(URI origin, String authorization, ObjectMapper json) {
        if (!"http".equals(origin.getScheme()) || origin.getPort() < 1
                || !("127.0.0.1:" + origin.getPort()).equals(origin.getRawAuthority())
                || !"".equals(origin.getRawPath()) || origin.getRawQuery() != null || origin.getRawFragment() != null) {
            throw new IllegalArgumentException("Expected the dedicated numeric loopback fixture origin");
        }
        this.origin = origin;
        this.authorization = authorization;
        this.json = json;
        this.client = HttpClient.newBuilder()
                .proxy(ProxySelector.of(null))
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
    }

    ObjectNode fetch(OrderRoute.Kind kind, String orderId, String tag, UUID requestId) {
        String path = kind.path().replace("{orderId}", UriUtils.encode(orderId, StandardCharsets.UTF_8));
        String query = tag == null ? "" : "?tag=" + UriUtils.encode(tag, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(origin.resolve(path + query))
                .timeout(Duration.ofSeconds(2))
                .header("Accept", "application/json")
                .header("Authorization", authorization)
                .header(McpRequest.HEADER, requestId.toString())
                .GET()
                .build();

        var pending = client.sendAsync(request, this::readBody);
        byte[] body;
        try {
            body = pending.get(2, TimeUnit.SECONDS).body();
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new Failure(UPSTREAM_TIMEOUT);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new Failure(UPSTREAM_UNAVAILABLE);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof CompletionException) {
                cause = cause.getCause();
            }
            if (cause instanceof Failure failure) {
                throw failure;
            }
            throw new Failure(cause instanceof HttpTimeoutException ? UPSTREAM_TIMEOUT : UPSTREAM_UNAVAILABLE);
        }

        try {
            if (json.readTree(body) instanceof ObjectNode object && kind.responseSchema().accepts(object)) {
                return object;
            }
        } catch (IOException e) {
            throw new Failure(INVALID_UPSTREAM_RESPONSE);
        }
        throw new Failure(INVALID_UPSTREAM_RESPONSE);
    }

    private HttpResponse.BodySubscriber<byte[]> readBody(HttpResponse.ResponseInfo response) {
        int status = response.statusCode();
        if (status == 404) {
            throw new Failure(ORDER_NOT_FOUND);
        }
        if (status == 429) {
            throw new Failure(UPSTREAM_RATE_LIMITED);
        }
        if (status < 200 || status >= 300) {
            throw new Failure(UPSTREAM_REJECTED);
        }

        String mediaType = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
        if (!"application/json".equalsIgnoreCase(mediaType)) {
            throw new Failure(INVALID_UPSTREAM_RESPONSE);
        }
        if (response.headers().firstValueAsLong("Content-Length").orElse(0) > MAX_RESPONSE_BYTES) {
            throw new Failure(RESPONSE_TOO_LARGE);
        }

        var body = new ByteArrayOutputStream();
        var subscriber = HttpResponse.BodySubscribers.ofByteArrayConsumer(chunk -> chunk.ifPresent(bytes -> {
            if (bytes.length > MAX_RESPONSE_BYTES - body.size()) {
                throw new Failure(RESPONSE_TOO_LARGE);
            }
            body.writeBytes(bytes);
        }));
        return HttpResponse.BodySubscribers.mapping(subscriber, unused -> body.toByteArray());
    }

    @PreDestroy
    void stop() {
        client.shutdownNow();
    }

    static final class Failure extends RuntimeException {
        private final InvocationOutcome outcome;

        Failure(InvocationOutcome outcome) {
            super(outcome.message());
            this.outcome = outcome;
        }

        InvocationOutcome outcome() {
            return outcome;
        }
    }
}
