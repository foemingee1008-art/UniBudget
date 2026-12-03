package my.unibudget.ai;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import my.unibudget.api.ApiResponse;
import my.unibudget.auth.AppUser;
import my.unibudget.common.ValidationException;
import my.unibudget.ledger.Vocabulary;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ILMU gateway (contract v0.1 §10). Read-only: no AI output ever writes data. Provider credentials stay on the
 * server. Per-user rate limits protect the ILMU quota.
 */
@RestController
@RequestMapping("/api/v1/ai")
@Tag(name = "AI (ILMU)")
public class AiApiController {

    static final int COPILOT_PER_MINUTE = 20;
    static final int CATEGORIZE_PER_MINUTE = 60;

    private final CopilotService copilot;
    private final CategorySuggestionService categories;
    private final AiRateLimiter limiter;

    public AiApiController(CopilotService copilot, CategorySuggestionService categories, AiRateLimiter limiter) {
        this.copilot = copilot;
        this.categories = categories;
        this.limiter = limiter;
    }

    public record CopilotRequest(String question, String topic, String source, String now, String conversationId,
                                 String requestId) {
    }

    public record CategorizeRequest(String description, String type, String requestId) {
    }

    @PostMapping("/copilot")
    @Operation(summary = "Read-only financial explanation",
            description = "Numbers are computed by the server; ILMU only writes the text. provider = ilmu | local (fallback).")
    public ApiResponse<CopilotService.CopilotReply> copilot(@AuthenticationPrincipal AppUser user,
                                                           @RequestBody CopilotRequest body) {
        String q = body.question() == null ? "" : body.question().strip();
        String topic = body.topic() == null ? "overview" : body.topic();
        new ValidationException.Collector()
                .check(!q.isEmpty() && q.codePointCount(0, q.length()) <= 2000, "question", "Ask a question of 1-2000 characters.")
                .check(CopilotFacts.TOPICS.contains(topic), "topic", "Use one of " + CopilotFacts.TOPICS + ".")
                .check(body.source() == null || body.source().length() <= 256, "source", "At most 256 characters.")
                .check(body.requestId() == null || body.requestId().length() <= 128, "requestId", "At most 128 characters.")
                .check(body.conversationId() == null || body.conversationId().length() <= 128, "conversationId",
                        "At most 128 characters.")
                .throwIfAny();
        limiter.check(user.id(), "copilot", COPILOT_PER_MINUTE);
        return copilot.answer(user.id(), q, topic, body.source(), body.conversationId(), body.requestId());
    }

    @PostMapping("/categorize")
    @Operation(summary = "Suggest a category (or null)",
            description = "Local RC6 rules first, then ILMU for Expense/Refund. source = rules | ilmu | none. Never saves anything.")
    public ApiResponse<CategorySuggestionService.Suggestion> categorize(@AuthenticationPrincipal AppUser user,
                                                                      @RequestBody CategorizeRequest body) {
        new ValidationException.Collector()
                .check(body.description() != null && !body.description().isBlank() && body.description().length() <= 1000,
                        "description", "Give a description of 1-1000 characters.")
                .check(body.type() != null && Vocabulary.TYPES.contains(body.type()), "type", "Use an RC6 type.")
                .check(body.requestId() == null || body.requestId().length() <= 128, "requestId", "At most 128 characters.")
                .throwIfAny();
        limiter.check(user.id(), "categorize", CATEGORIZE_PER_MINUTE);
        return ApiResponse.of(categories.suggest(body.description(), body.type(), body.requestId()));
    }
}
