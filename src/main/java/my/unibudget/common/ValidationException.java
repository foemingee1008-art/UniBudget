package my.unibudget.common;

import java.util.LinkedHashMap;
import java.util.Map;

/** 422 VALIDATION_FAILED with per-field messages ({@code fieldErrors} in the error envelope). */
public class ValidationException extends ApiException {

    private final Map<String, String> fieldErrors;

    public ValidationException(Map<String, String> fieldErrors) {
        super(422, "VALIDATION_FAILED", "Some fields need attention.");
        this.fieldErrors = Map.copyOf(fieldErrors);
    }

    public Map<String, String> fieldErrors() {
        return fieldErrors;
    }

    /** Collects field problems; {@link #throwIfAny()} raises them together. */
    public static final class Collector {
        private final Map<String, String> errors = new LinkedHashMap<>();

        public Collector check(boolean ok, String field, String message) {
            if (!ok) {
                errors.putIfAbsent(field, message);
            }
            return this;
        }

        public boolean isEmpty() {
            return errors.isEmpty();
        }

        public void throwIfAny() {
            if (!errors.isEmpty()) {
                throw new ValidationException(errors);
            }
        }
    }
}
