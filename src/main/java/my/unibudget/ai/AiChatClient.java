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

    /**
     * Reads one image with the vision model. The image is sent to the provider only for this call and is never
     * stored or logged.
     *
     * @param mimeType image/jpeg or image/png
     */
    default String completeWithImage(String systemPrompt, String userText, byte[] image, String mimeType,
                                     int maxTokens, Duration timeout) {
        throw new AiUnavailableException("Image input is not supported by this client");
    }

    /**
     * Speech to text with the ASR model. Returns the raw transcript (no translation or correction).
     *
     * @param language en, ms, zh, or null to let the model detect it
     */
    default String transcribe(byte[] audio, String fileName, String language, Duration timeout) {
        throw new AiUnavailableException("Speech input is not supported by this client");
    }
}
