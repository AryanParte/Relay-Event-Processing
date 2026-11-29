package org.relay.adapter;

import java.net.URI;
import java.util.Map;
import java.util.Objects;

/** Immutable outbound request data. Destination addresses and secrets are runtime configuration. */
public record PreparedRequest(String method, String path, String contentType,
                              Map<String, String> headers, byte[] body) {
    public PreparedRequest {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(contentType, "contentType");
        if (!method.matches("[A-Z]+")) throw new IllegalArgumentException("Invalid HTTP method");
        URI relativePath = URI.create(path);
        if (!path.startsWith("/") || path.startsWith("//") || relativePath.isAbsolute()
                || relativePath.getRawAuthority() != null || relativePath.getRawFragment() != null) {
            throw new IllegalArgumentException("Request path must be relative to its configured destination");
        }
        if (contentType.isBlank() || contentType.contains("\r") || contentType.contains("\n")) {
            throw new IllegalArgumentException("Invalid content type");
        }
        headers = Map.copyOf(Objects.requireNonNull(headers, "headers"));
        headers.forEach((name, value) -> {
            if (!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+") || value.contains("\r") || value.contains("\n")) {
                throw new IllegalArgumentException("Invalid request header");
            }
        });
        body = Objects.requireNonNull(body, "body").clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }
}
