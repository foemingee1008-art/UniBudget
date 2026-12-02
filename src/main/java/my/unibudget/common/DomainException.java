package my.unibudget.common;

/**
 * A business rule rejected the request. The message is safe to show to the user; {@code code} is a stable
 * machine-readable identifier for API clients (e.g. "ALREADY_ONBOARDED").
 */
public class DomainException extends RuntimeException {

    private final String code;

    public DomainException(String userMessage) {
        this("INVALID_REQUEST", userMessage);
    }

    public DomainException(String code, String userMessage) {
        super(userMessage);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
