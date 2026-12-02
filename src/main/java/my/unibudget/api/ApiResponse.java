package my.unibudget.api;

/** Success envelope for every JSON endpoint: {@code {"data": ...}}. */
public record ApiResponse<T>(T data) {

    public static <T> ApiResponse<T> of(T data) {
        return new ApiResponse<>(data);
    }
}
