package dev.apibridge.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class ToolClients {
    private static final long WINDOW_NANOS = Duration.ofMinutes(1).toNanos();
    private final Map<String, Client> clients;

    ToolClients(String adminToken, String defaultToken, String additional, int requestsPerMinute) {
        if (!validToken(adminToken) || requestsPerMinute < 1) {
            throw invalidConfiguration();
        }
        Map<String, Client> configured = new LinkedHashMap<>();
        add(configured, "default", defaultToken, adminToken, requestsPerMinute);
        if (!additional.isBlank()) {
            for (String entry : additional.split(",", -1)) {
                String[] parts = entry.split("=", 2);
                if (parts.length != 2 || configured.size() >= 16) {
                    throw invalidConfiguration();
                }
                add(configured, parts[0], parts[1], adminToken, requestsPerMinute);
            }
        }
        clients = Map.copyOf(configured);
    }

    private static void add(Map<String, Client> configured, String id, String token,
                            String adminToken, int requestsPerMinute) {
        if (!id.matches("[A-Za-z][A-Za-z0-9_-]{0,31}") || !validToken(token) || token.equals(adminToken)
                || configured.containsKey(id)
                || configured.values().stream().anyMatch(client -> matches(token, client.token))) {
            throw invalidConfiguration();
        }
        configured.put(id, new Client(id, token.getBytes(StandardCharsets.UTF_8), requestsPerMinute));
    }

    Client authenticate(String token) {
        Client authenticated = null;
        for (Client client : clients.values()) {
            if (matches(token, client.token)) {
                authenticated = client;
            }
        }
        return authenticated;
    }

    static boolean matches(String token, byte[] expected) {
        return token != null && MessageDigest.isEqual(expected, token.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean validToken(String token) {
        return token.matches("[A-Za-z0-9_-]{32,128}");
    }

    private static IllegalArgumentException invalidConfiguration() {
        return new IllegalArgumentException("Configure distinct admin and tool tokens, unique client IDs, and a positive rate limit");
    }

    static final class Client {
        private final String id;
        private final byte[] token;
        private final int quota;
        private long windowStartedAt = System.nanoTime();
        private int used;

        Client(String id, byte[] token, int quota) {
            this.id = id;
            this.token = token;
            this.quota = quota;
        }

        String id() {
            return id;
        }

        synchronized long retryAfterSeconds() {
            long now = System.nanoTime();
            long elapsed = now - windowStartedAt;
            if (elapsed >= WINDOW_NANOS) {
                windowStartedAt = now;
                elapsed = 0;
                used = 0;
            }
            if (used < quota) {
                used++;
                return 0;
            }
            return TimeUnit.NANOSECONDS.toSeconds(WINDOW_NANOS - elapsed - 1) + 1;
        }
    }
}
