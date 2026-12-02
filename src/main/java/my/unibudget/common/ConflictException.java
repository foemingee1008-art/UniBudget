package my.unibudget.common;

/** The request conflicts with the current state (e.g. onboarding twice). Rendered as HTTP 409 by the API. */
public class ConflictException extends DomainException {

    public ConflictException(String code, String userMessage) {
        super(code, userMessage);
    }
}
