package my.unibudget.ai;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import my.unibudget.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * ILMU (YTL AI Labs) via its OpenAI-compatible endpoint: {@code POST {baseUrl}/chat/completions} with a Bearer
 * key. The key is read from the server environment and never leaves the server. Prompts and responses are never
 * logged (they can contain financial data); failures log only the HTTP status or error type.
 */
@Component
public class IlmuChatClient implements AiChatClient {

    private static final Logger log = LoggerFactory.getLogger(IlmuChatClient.class);

    private final AppProperties.Ilmu config;
    private final RestClient.Builder builder;
    private final Map<Duration, RestClient> clients = new ConcurrentHashMap<>();

    public IlmuChatClient(AppProperties properties, RestClient.Builder builder) {
        this.config = properties.ilmu();
        this.builder = builder;
    }

    @Override
    public boolean isEnabled() {
        return config.enabled();
    }

    @Override
    public String complete(String systemPrompt, String userContent, int maxTokens) {
        return complete(systemPrompt, userContent, maxTokens, config.timeout());
    }

    @Override
    public String complete(String systemPrompt, String userContent, int maxTokens, Duration timeout) {
        if (!isEnabled()) {
            throw new AiUnavailableException("ILMU_API_KEY is not set");
        }
        ChatRequest request = new ChatRequest(
                config.model(),
                List.of(new Message("system", systemPrompt), new Message("user", userContent)),
                0.2,
                maxTokens);
        try {
            ChatResponse response = client(timeout).post()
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
        } catch (HttpStatusCodeException e) {
            log.warn("ILMU request failed: HTTP {}", e.getStatusCode().value());
            throw new AiUnavailableException("ILMU request failed with HTTP " + e.getStatusCode().value(), e);
        } catch (RestClientException e) {
            log.warn("ILMU request failed: {}", e.getClass().getSimpleName());
            throw new AiUnavailableException("ILMU request failed", e);
        }
    }

    private RestClient client(Duration timeout) {
        return clients.computeIfAbsent(timeout, t -> {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(t);
            factory.setReadTimeout(t);
            return builder.clone()
                    .baseUrl(config.baseUrl())
                    .requestFactory(factory)
                    .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + config.apiKey())
                    .build();
        });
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
