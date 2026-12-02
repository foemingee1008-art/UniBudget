package my.unibudget.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Success envelope (contract v0.1 §02): {@code {"data": ..., "revision": 8}}. {@code revision} is the
 * account's financial revision; it is present on financial reads/writes and omitted elsewhere.
 */
public record ApiResponse<T>(
        T data,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long revision) {

    public static <T> ApiResponse<T> of(T data) {
        return new ApiResponse<>(data, null);
    }

    public static <T> ApiResponse<T> of(T data, long revision) {
        return new ApiResponse<>(data, revision);
    }
}
