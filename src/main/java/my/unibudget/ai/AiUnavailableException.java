package my.unibudget.ai;

/** The AI provider could not produce a usable answer; callers fall back to deterministic logic. */
public class AiUnavailableException extends RuntimeException {

    public AiUnavailableException(String reason) {
        super(reason);
    }

    public AiUnavailableException(String reason, Throwable cause) {
        super(reason, cause);
    }
}
