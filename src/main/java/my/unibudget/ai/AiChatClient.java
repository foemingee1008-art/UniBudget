package my.unibudget.ai;

import java.time.Duration;

/**
 * A text-in, text-out language model. Implementations only return text; callers must validate it and must never
 * let it decide amounts or write data.
 */
public interface AiChatClient {

    boolean isEnabled();

    /**
     * @param systemPrompt fixed instructions written by us
     * @param userContent  untrusted user text or minimised financial facts
     * @throws AiUnavailableException if disabled, timed out, or the provider returned an error
     */
    String complete(String systemPrompt, String userContent, int maxTokens);

    /** As {@link #complete(String, String, int)}, with a per-call deadline. */
    default String complete(String systemPrompt, String userContent, int maxTokens, Duration timeout) {
        return complete(systemPrompt, userContent, maxTokens);
    }
}
