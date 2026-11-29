package org.relay.app.intake;

import java.util.List;

public final class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final List<Violation> violations;

    public ApiException(int status, String code, String message, List<Violation> violations) {
        super(message);
        this.status = status;
        this.code = code;
        this.violations = List.copyOf(violations);
    }

    public ApiException(int status, String code, String message) {
        this(status, code, message, List.of());
    }

    public int status() { return status; }
    public String code() { return code; }
    public List<Violation> violations() { return violations; }
    public record Violation(String path, String message) {}

    public static ApiException invalid(String code, String message, String path) {
        return new ApiException(422, code, message, List.of(new Violation(path, message)));
    }
}
