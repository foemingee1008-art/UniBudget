package my.unibudget.ai;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.Page;
import my.unibudget.common.NotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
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
    private final AiHistoryRepository history;

    public AiApiController(CopilotService copilot, CategorySuggestionService categories, AiRateLimiter limiter,
                           AiHistoryRepository history) {
        this.history = history;
        this.copilot = copilot;
        this.categories = categories;
        this.limiter = limiter;
    }

    public record CopilotRequest(String question, String topic, String source, String now, String conversationId,
                                 String requestId) {
    }

    public record CategorizeRequest(String description, String type, String requestId) {
    }

    public record FeedbackRequest(UUID turnId, Boolean helpful) {
    }

    public record FeedbackView(UUID turnId, boolean helpful) {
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

    @GetMapping("/conversations")
    @Operation(summary = "Your copilot history", description = "Conversations from the last 30 days, most recent first, "
            + "each with its turns. Older ones are deleted automatically.")
    public ApiResponse<Page<AiHistoryRepository.ConversationView>> conversations(@AuthenticationPrincipal AppUser user,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        Page.Request page = Page.request(cursor, limit);
        return ApiResponse.of(Page.of(history.list(user.id(), page.offset(), page.limit() + 1), page));
    }

    @DeleteMapping("/conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a conversation and all its turns")
    public void deleteConversation(@AuthenticationPrincipal AppUser user, @PathVariable UUID id) {
        if (!history.delete(user.id(), id)) {
            throw new NotFoundException("Conversation");
        }
    }

    @PostMapping("/conversations/{id}/feedback")
    @Operation(summary = "Mark one answer as helpful or not", description = "No financial change.")
    public ApiResponse<FeedbackView> feedback(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                              @RequestBody FeedbackRequest body) {
        new ValidationException.Collector()
                .check(body.turnId() != null, "turnId", "Send the turnId of the answer.")
                .check(body.helpful() != null, "helpful", "Send true or false.")
                .throwIfAny();
        if (!history.setHelpful(user.id(), id, body.turnId(), body.helpful())) {
            throw new NotFoundException("Conversation turn");
        }
        return ApiResponse.of(new FeedbackView(body.turnId(), body.helpful()));
    }
}
