package my.unibudget.common;

/**
 * A request failed for a reason the client can act on. {@code status} is the HTTP status from contract v0.1
 * §02; {@code code} is the stable machine-readable error code; the message is safe to show to the user.
 */
public class ApiException extends RuntimeException {

    private final int status;
    private final String code;

    public ApiException(int status, String code, String userMessage) {
        super(userMessage);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    /** 400: malformed input, e.g. a missing required header. */
    public static ApiException badRequest(String code, String message) {
        return new ApiException(400, code, message);
    }

    /** 409: conflict, duplicate or stale state. */
    public static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message);
    }

    /** 422: invalid fields or a business rule. */
    public static ApiException unprocessable(String code, String message) {
        return new ApiException(422, code, message);
    }

    /** 503: a dependency (database, Supabase Auth, ILMU) is unavailable. */
    public static ApiException unavailable(String code, String message) {
        return new ApiException(503, code, message);
    }
}
