package my.unibudget.ai;

import java.util.ArrayList;
import java.util.List;

/** Test double for ILMU: returns a fixed reply (or fails) and records what was sent. */
class FakeAi implements AiChatClient {

    final List<String> userContents = new ArrayList<>();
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
        userContents.add(userContent);
        if (fail) {
            throw new AiUnavailableException("simulated timeout");
        }
        return reply;
    }
}
