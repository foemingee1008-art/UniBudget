package my.unibudget.subscriptions;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.auth.AppUser;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.IdempotencyService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Subscriptions (contract v0.1 §07). Tracking never pays, charges or cancels a real service. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Subscriptions")
public class SubscriptionApiController {

    private final SubscriptionService subscriptions;
    private final IdempotencyService idempotency;

    public SubscriptionApiController(SubscriptionService subscriptions, IdempotencyService idempotency) {
        this.subscriptions = subscriptions;
        this.idempotency = idempotency;
    }

    @GetMapping("/subscriptions")
    @Operation(summary = "Tracked subscriptions, detected suggestions and cost estimates",
            description = "monthlySen = round(annual / 12); Unknown cycles have no annual cost. reservedSen counts toward planned funds.")
    public ApiResponse<SubscriptionService.Overview> list(@AuthenticationPrincipal AppUser user) {
        return subscriptions.list(user.id());
    }

    @PostMapping("/subscriptions")
    @Operation(summary = "Track a subscription", description = "Idempotency-Key + expectedRevision required. Unique name.")
    public ResponseEntity<String> create(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @RequestBody SubscriptionService.SubscriptionInput body) {
        return idempotency.execute(user.id(), key, "POST /subscriptions", body,
                () -> new IdempotencyService.Result(HttpStatus.CREATED, subscriptions.create(user.id(), body)));
    }

    @PatchMapping("/subscriptions/{id}")
    @Operation(summary = "Edit a subscription or stop tracking it (active=false)",
            description = "Absent fields stay unchanged; \"date\": null clears the renewal date.")
    public ApiResponse<SubscriptionService.SubscriptionResult> update(@AuthenticationPrincipal AppUser user,
            @PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return subscriptions.update(user.id(), id, patch(body));
    }

    @PostMapping("/subscription-suggestions/{id}/resolve")
    @Operation(summary = "Resolve a detected payment: track | ordinary | dismiss",
            description = "id is the payment's transaction id. track requires details (the reviewed subscription).")
    public ApiResponse<SubscriptionService.ResolveResult> resolve(@AuthenticationPrincipal AppUser user,
            @PathVariable UUID id, @RequestBody SubscriptionService.ResolveRequest body) {
        return subscriptions.resolve(user.id(), id, body);
    }

    /** Reads a JSON-merge-style PATCH body so an explicit null date can be told apart from an absent one. */
    static SubscriptionService.SubscriptionPatch patch(Map<String, Object> b) {
        ValidationException.Collector errors = new ValidationException.Collector();
        Object name = b.get("name");
        Object cycle = b.get("cycle");
        errors.check(name == null || name instanceof String, "name", "Name must be text.");
        errors.check(cycle == null || cycle instanceof String, "cycle", "Cycle must be text.");
        Long amount = wholeNumber(b.get("amountSen"), "amountSen", errors);
        Long revision = wholeNumber(b.get("expectedRevision"), "expectedRevision", errors);
        LocalDate date = null;
        if (b.get("date") != null) {
            try {
                date = LocalDate.parse(String.valueOf(b.get("date")));
            } catch (DateTimeParseException e) {
                errors.check(false, "date", "Use a date like 2026-12-31.");
            }
        }
        Boolean reminder = bool(b.get("reminder"), "reminder", errors);
        Boolean reserve = bool(b.get("reserve"), "reserve", errors);
        Boolean active = bool(b.get("active"), "active", errors);
        errors.throwIfAny();
        return new SubscriptionService.SubscriptionPatch(b.containsKey("name"), (String) name,
                b.containsKey("amountSen"), amount, b.containsKey("cycle"), (String) cycle,
                b.containsKey("date"), date, reminder, reserve, active, revision);
    }

    private static Long wholeNumber(Object v, String field, ValidationException.Collector errors) {
        if (v == null) {
            return null;
        }
        if (v instanceof Integer || v instanceof Long) {
            return ((Number) v).longValue();
        }
        errors.check(false, field, "Use a whole number.");
        return null;
    }

    private static Boolean bool(Object v, String field, ValidationException.Collector errors) {
        if (v == null || v instanceof Boolean) {
            return (Boolean) v;
        }
        errors.check(false, field, "Use true or false.");
        return null;
    }
}
