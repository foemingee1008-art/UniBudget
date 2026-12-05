package my.unibudget.ai;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import my.unibudget.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * ILMU (YTL AI Labs) via its OpenAI-compatible endpoints with a Bearer key: {@code POST {baseUrl}/chat/completions}
 * (text and image input) and {@code POST {baseUrl}/audio/transcriptions} (speech, multipart). The key is read
 * from the server environment and never leaves the server. Prompts, responses, images, audio and transcripts are
 * never logged (they can contain financial data); failures log only the HTTP status or error type.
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
        // Configuration status only: never the key itself.
        log.info("ILMU {}: text={}, vision={}, asr={}", config.enabled() ? "enabled" : "disabled (no ILMU_API_KEY)",
                config.model(), config.visionModel(), config.asrModel());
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
        return chat(config.model(), List.of(new Message("system", systemPrompt), new Message("user", userContent)),
                0.2, maxTokens, timeout);
    }

    @Override
    public String completeWithImage(String systemPrompt, String userText, byte[] image, String mimeType,
                                    int maxTokens, Duration timeout) {
        String dataUri = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(image);
        List<Object> parts = List.of(
                Map.of("type", "text", "text", userText),
                Map.of("type", "image_url", "image_url", Map.of("url", dataUri, "detail", "auto")));
        // Vision has no JSON mode: temperature 0 keeps the output as deterministic as the provider allows.
        return chat(config.visionModel(), List.of(new Message("system", systemPrompt), new Message("user", parts)),
                0.0, maxTokens, timeout);
    }

    @Override
    public String transcribe(byte[] audio, String fileName, String language, Duration timeout) {
        requireEnabled();
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", new ByteArrayResource(audio) {
            @Override
            public String getFilename() {
                return fileName;
            }
        });
        form.add("model", config.asrModel());
        form.add("response_format", "json");
        form.add("temperature", "0");
        if (language != null) {
            form.add("language", language);
        }
        try {
            Transcription response = client(timeout).post()
                    .uri("/audio/transcriptions")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(form)
                    .retrieve()
                    .body(Transcription.class);
            if (response == null || response.text() == null) {
                throw new AiUnavailableException("ILMU returned no transcript");
            }
            return response.text().strip();
        } catch (HttpStatusCodeException e) {
            log.warn("ILMU transcription failed: HTTP {}", e.getStatusCode().value());
            throw new AiUnavailableException("ILMU transcription failed with HTTP " + e.getStatusCode().value(), e);
        } catch (RestClientException e) {
            log.warn("ILMU transcription failed: {}", e.getClass().getSimpleName());
            throw new AiUnavailableException("ILMU transcription failed", e);
        } catch (AiUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            // Anything else (bad header value, unexpected body) must still fall back, never become a 500.
            log.warn("ILMU transcription failed: {}", e.getClass().getSimpleName());
            throw new AiUnavailableException("ILMU transcription failed", e);
        }
    }

    private void requireEnabled() {
        if (!isEnabled()) {
            throw new AiUnavailableException("ILMU_API_KEY is not set");
        }
    }

    private String chat(String model, List<Message> messages, double temperature, int maxTokens, Duration timeout) {
        requireEnabled();
        ChatRequest request = new ChatRequest(model, messages, temperature, maxTokens);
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
        } catch (AiUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            // Anything else (bad header value, unexpected body) must still fall back, never become a 500.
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

    /** {@code content} is a string, or a list of content parts for image input. */
    record Message(String role, Object content) {
    }

    record ReplyMessage(String content) {
    }

    record Transcription(String text) {
    }

    record ChatRequest(String model, List<Message> messages, double temperature, int max_tokens) {
    }

    record Choice(ReplyMessage message) {
    }

    record ChatResponse(List<Choice> choices) {
    }
}
