package my.unibudget.api;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import my.unibudget.common.ApiException;
import my.unibudget.common.ValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Maps every failure to the contract error envelope and status (contract v0.1 §02):
 * 400 malformed input, 404 unknown/other-user resource, 405, 409 conflict, 415, 422 invalid fields or business
 * rule, 429, 500, 503. Never echoes request bodies, never logs financial values, never exposes stack traces.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> api(ApiException e, HttpServletRequest req) {
        Map<String, String> fields = e instanceof ValidationException v ? v.fieldErrors() : Map.of();
        return ResponseEntity.status(e.status()).body(ApiError.of(e.code(), e.getMessage(), fields, RequestIds.of(req)));
    }

    /** A unique constraint fired (e.g. a concurrent duplicate import fingerprint): treat as a duplicate. */
    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    public ResponseEntity<ApiError> duplicate(Exception e, HttpServletRequest req) {
        return ResponseEntity.status(409).body(ApiError.of("DUPLICATE",
                "This record already exists.", RequestIds.of(req)));
    }

    /** Bean-validation failures on a JSON body: 422 with one message per field. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> invalid(MethodArgumentNotValidException e, HttpServletRequest req) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError f : e.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(f.getField(), f.getDefaultMessage());
        }
        return ResponseEntity.unprocessableContent()
                .body(ApiError.of("VALIDATION_FAILED", "Some fields need attention.", fields, RequestIds.of(req)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException e, HttpServletRequest req) {
        return ResponseEntity.badRequest()
                .body(ApiError.of("MALFORMED_REQUEST", "The request body is not valid JSON for this route.",
                        RequestIds.of(req)));
    }

    @ExceptionHandler({MissingRequestHeaderException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class,
            org.springframework.web.multipart.MultipartException.class})
    public ResponseEntity<ApiError> malformed(Exception e, HttpServletRequest req) {
        String what = switch (e) {
            case MissingRequestHeaderException h -> "Missing required header " + h.getHeaderName() + ".";
            case MissingServletRequestParameterException p -> "Missing required parameter " + p.getParameterName() + ".";
            case MethodArgumentTypeMismatchException t -> "Invalid value for " + t.getName() + ".";
            case org.springframework.web.multipart.support.MissingServletRequestPartException p ->
                    "Missing required file " + p.getRequestPartName() + ".";
            case org.springframework.web.multipart.MultipartException m -> "Send a valid multipart/form-data upload.";
            default -> "Malformed request.";
        };
        return ResponseEntity.badRequest().body(ApiError.of("MALFORMED_REQUEST", what, RequestIds.of(req)));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> tooLarge(Exception e, HttpServletRequest req) {
        return ResponseEntity.status(413).body(ApiError.of("PAYLOAD_TOO_LARGE",
                "Each image may be at most 5 MB (3 images per ticket).", RequestIds.of(req)));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> noRoute(NoResourceFoundException e, HttpServletRequest req) {
        return ResponseEntity.status(404).body(ApiError.of("NOT_FOUND", "Unknown route.", RequestIds.of(req)));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> method(HttpRequestMethodNotSupportedException e, HttpServletRequest req) {
        return ResponseEntity.status(405)
                .body(ApiError.of("METHOD_NOT_ALLOWED", "Method not allowed on this route.", RequestIds.of(req)));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> mediaType(HttpMediaTypeNotSupportedException e, HttpServletRequest req) {
        return ResponseEntity.status(415)
                .body(ApiError.of("UNSUPPORTED_MEDIA_TYPE", "Send application/json (or multipart/form-data for uploads).", RequestIds.of(req)));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> unexpected(Exception e, HttpServletRequest req) {
        log.error("Unhandled error [{}]: {}", RequestIds.of(req), e.getClass().getName(), e);
        return ResponseEntity.internalServerError()
                .body(ApiError.of("INTERNAL_ERROR", "Something went wrong. Please try again.", RequestIds.of(req)));
    }
}
