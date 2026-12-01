package my.unibudget.common;

/** A business rule rejected the request. The message is safe to show to the user. */
public class DomainException extends RuntimeException {

    public DomainException(String userMessage) {
        super(userMessage);
    }
}
