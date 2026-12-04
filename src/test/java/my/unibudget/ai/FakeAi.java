package my.unibudget.ai;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Test double for ILMU: returns a fixed reply (or fails) and records what was sent. */
class FakeAi implements AiChatClient {

    final List<String> userContents = new ArrayList<>();
    final List<String> systemPrompts = new ArrayList<>();
    final List<String> imageTypes = new ArrayList<>();
    final List<String> languages = new ArrayList<>();
    String reply;
    boolean fail;
    boolean enabled = true;

    FakeAi(String reply) {
        this.reply = reply;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public String complete(String systemPrompt, String userContent, int maxTokens) {
        systemPrompts.add(systemPrompt);
        userContents.add(userContent);
        if (fail) {
            throw new AiUnavailableException("simulated timeout");
        }
        return reply;
    }

    @Override
    public String completeWithImage(String systemPrompt, String userText, byte[] image, String mimeType,
                                    int maxTokens, Duration timeout) {
        imageTypes.add(mimeType);
        return complete(systemPrompt, userText, maxTokens);
    }

    @Override
    public String transcribe(byte[] audio, String fileName, String language, Duration timeout) {
        languages.add(language);
        if (fail) {
            throw new AiUnavailableException("simulated timeout");
        }
        return reply;
    }
}
