package my.unibudget.common;

/** A business rule rejected the request: HTTP 422. The message is safe to show to the user. */
public class DomainException extends ApiException {

    public DomainException(String userMessage) {
        this("BUSINESS_RULE", userMessage);
    }

    public DomainException(String code, String userMessage) {
        super(422, code, userMessage);
    }
}
