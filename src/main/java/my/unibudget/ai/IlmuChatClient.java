package my.unibudget.ai;

import java.util.List;
import my.unibudget.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * ILMU (YTL AI Labs) via its OpenAI-compatible endpoint: {@code POST {baseUrl}/chat/completions} with a
 * Bearer key. The key is read from the server environment and never leaves the server. Prompts and
 * responses are not logged because they can contain financial data.
 */
@Component
public class IlmuChatClient implements AiChatClient {

    private static final Logger log = LoggerFactory.getLogger(IlmuChatClient.class);

    private final AppProperties.Ilmu config;
    private final RestClient http;

    public IlmuChatClient(AppProperties properties, RestClient.Builder builder) {
        this.config = properties.ilmu();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(config.timeout());
        factory.setReadTimeout(config.timeout());
        this.http = builder
                .baseUrl(config.baseUrl())
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + (config.enabled() ? config.apiKey() : ""))
                .build();
    }

    @Override
    public boolean isEnabled() {
        return config.enabled();
    }

    @Override
    public String complete(String systemPrompt, String userContent, int maxTokens) {
        if (!isEnabled()) {
            throw new AiUnavailableException("ILMU_API_KEY is not set");
        }
        ChatRequest request = new ChatRequest(
                config.model(),
                List.of(new Message("system", systemPrompt), new Message("user", userContent)),
                0.2,
                maxTokens);
        try {
            ChatResponse response = http.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(ChatResponse.class);
            if (response == null || response.choices() == null || response.choices().isEmpty()
                    || response.choices().getFirst().message() == null) {
                throw new AiUnavailableException("ILMU returned no choices");
            }
            String content = response.choices().getFirst().message().content();
            if (content == null || content.isBlank()) {
                throw new AiUnavailableException("ILMU returned empty content");
            }
            return content.strip();
        } catch (RestClientException e) {
            // Log the failure type only; never the prompt, response body or key.
            log.warn("ILMU request failed: {}", e.getClass().getSimpleName());
            throw new AiUnavailableException("ILMU request failed", e);
        }
    }

    record Message(String role, String content) {
    }

    record ChatRequest(String model, List<Message> messages, double temperature, int max_tokens) {
    }

    record Choice(Message message) {
    }

    record ChatResponse(List<Choice> choices) {
    }
}
