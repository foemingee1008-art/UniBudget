package my.unibudget.api;

import java.util.Map;

/**
 * Error envelope for every JSON endpoint:
 * {@code {"error": {"code": "VALIDATION_FAILED", "message": "...", "fields": {"currentBalance": "..."}}}}.
 * {@code fields} is empty unless specific inputs were rejected.
 */
public record ApiError(Body error) {

    public record Body(String code, String message, Map<String, String> fields) {
    }

    public static ApiError of(String code, String message) {
        return new ApiError(new Body(code, message, Map.of()));
    }

    public static ApiError of(String code, String message, Map<String, String> fields) {
        return new ApiError(new Body(code, message, fields));
    }
}
