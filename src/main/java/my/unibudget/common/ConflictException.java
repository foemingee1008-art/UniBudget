package my.unibudget.common;

/** The request conflicts with current state (duplicate, stale, already done): HTTP 409. */
public class ConflictException extends ApiException {

    public ConflictException(String code, String userMessage) {
        super(409, code, userMessage);
    }
}
