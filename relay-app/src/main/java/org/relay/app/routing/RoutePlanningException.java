package org.relay.app.routing;

import java.util.List;

public final class RoutePlanningException extends RuntimeException {
    private final String code;
    private final List<Violation> violations;

    public RoutePlanningException(String code, String message, List<Violation> violations) {
        super(message);
        this.code = code;
        this.violations = List.copyOf(violations);
    }

    public String code() { return code; }
    public List<Violation> violations() { return violations; }
    public record Violation(String path, String message) {}
}
