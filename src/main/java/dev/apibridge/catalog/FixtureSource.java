package dev.apibridge.catalog;

public enum FixtureSource {
    ORDERS("orders"),
    INVENTORY("inventory");

    private final String id;

    FixtureSource(String id) {
        this.id = id;
    }

    String id() {
        return id;
    }

    String contractResource() {
        return "demo/" + id + ".openapi.json";
    }
}
