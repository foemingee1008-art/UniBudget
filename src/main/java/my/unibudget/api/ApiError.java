package my.unibudget.api;

import java.util.Map;

/**
 * Error envelope for every JSON route (contract v0.1 §02):
 * {@code {"error": {"code": "STALE_REVISION", "message": "...", "fieldErrors": {}, "requestId": "req_..."}}}.
 * Never contains stack traces, request bodies or financial values.
 */
public record ApiError(Body error) {

    public record Body(String code, String message, Map<String, String> fieldErrors, String requestId) {
    }

    public static ApiError of(String code, String message, String requestId) {
        return new ApiError(new Body(code, message, Map.of(), requestId));
    }

    public static ApiError of(String code, String message, Map<String, String> fieldErrors, String requestId) {
        return new ApiError(new Body(code, message, fieldErrors, requestId));
    }
}
