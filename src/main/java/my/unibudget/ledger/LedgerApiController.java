package my.unibudget.ledger;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.Page;
import my.unibudget.auth.AppUser;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.IdempotencyService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Ledger, drafts and balance corrections (contract v0.1 §04–06). */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Ledger")
public class LedgerApiController {

    private final LedgerService ledger;
    private final IdempotencyService idempotency;

    public LedgerApiController(LedgerService ledger, IdempotencyService idempotency) {
        this.ledger = ledger;
        this.idempotency = idempotency;
    }

    public record ConfirmRequest(@NotEmpty @Size(max = 500) List<UUID> ids, @NotNull Long expectedRevision) {
    }

    public record RevisionOnly(@NotNull Long expectedRevision) {
    }

    public record CorrectionRequest(@NotNull Long correctedBalanceSen, @Size(max = 200) String reason,
                                    @NotNull Long expectedRevision) {
    }

    // ---- transactions ----

    @GetMapping("/transactions")
    @Operation(summary = "List records (newest date first, null dates last)",
            description = "status=draft|confirmed (default confirmed); from inclusive, to exclusive; includeHistory default true.")
    public ApiResponse<Page<LedgerRecord>> list(@AuthenticationPrincipal AppUser user,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "true") boolean includeHistory,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        String s = status == null ? LedgerRecord.CONFIRMED : status;
        new ValidationException.Collector()
                .check(LedgerRecord.CONFIRMED.equals(s) || LedgerRecord.DRAFT.equals(s), "status", "Use draft or confirmed.")
                .check(type == null || Vocabulary.TYPES.contains(type), "type", "Use an RC6 type.")
                .check(category == null || Vocabulary.CATEGORIES.contains(category), "category", "Use an RC6 category.")
                .throwIfAny();
        return ledger.list(user.id(), new LedgerRepository.Filter(s, from, to, type, category, includeHistory),
                Page.request(cursor, limit));
    }

    @PostMapping("/transactions")
    @Operation(summary = "Create a confirmed transaction (manual entry)", description = "Idempotency-Key + expectedRevision required.")
    public ResponseEntity<String> create(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @Valid @RequestBody RecordInput body) {
        return idempotency.execute(user.id(), key, "POST /transactions", body,
                () -> new IdempotencyService.Result(HttpStatus.CREATED, ledger.create(user.id(), body)));
    }

    @PatchMapping("/transactions/{id}")
    @Operation(summary = "Edit a confirmed transaction", description = "Balance changes by the difference only.")
    public ApiResponse<LedgerService.RecordResult> update(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                          @Valid @RequestBody RecordInput body) {
        return ledger.update(user.id(), id, body);
    }

    @GetMapping("/transactions/{id}/deletion-preview")
    @Operation(summary = "Balance before/after deleting a confirmed record")
    public ApiResponse<LedgerService.DeletionPreview> deletionPreview(@AuthenticationPrincipal AppUser user,
                                                                      @PathVariable UUID id) {
        return ledger.deletionPreview(user.id(), id);
    }

    @DeleteMapping("/transactions/{id}")
    @Operation(summary = "Delete a confirmed transaction", description = "?expectedRevision= required; stale → 409.")
    public ApiResponse<LedgerService.RemovedResult> delete(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                           @RequestParam long expectedRevision) {
        return ledger.delete(user.id(), id, expectedRevision);
    }

    // ---- drafts ----

    @GetMapping("/drafts")
    @Operation(summary = "Pending drafts in review order, with reviewStatus READY | NEEDS_REVIEW | POSSIBLE_DUPLICATE")
    public ApiResponse<List<LedgerService.DraftView>> drafts(@AuthenticationPrincipal AppUser user) {
        return ApiResponse.of(ledger.draftViews(user.id()));
    }

    @PostMapping("/drafts")
    @Operation(summary = "Create a draft (no balance impact)", description = "Idempotency-Key + expectedRevision required.")
    public ResponseEntity<String> createDraft(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @Valid @RequestBody RecordInput body) {
        return idempotency.execute(user.id(), key, "POST /drafts", body,
                () -> new IdempotencyService.Result(HttpStatus.CREATED, ledger.createDraft(user.id(), body)));
    }

    @PatchMapping("/drafts/{id}")
    @Operation(summary = "Edit a draft")
    public ApiResponse<LedgerService.DraftResult> updateDraft(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                              @Valid @RequestBody RecordInput body) {
        return ledger.updateDraft(user.id(), id, body);
    }

    @PostMapping("/drafts/{id}/keep-both")
    @Operation(summary = "Resolve a possible duplicate by keeping both")
    public ApiResponse<LedgerService.DraftResult> keepBoth(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                           @Valid @RequestBody RevisionOnly body) {
        return ledger.keepBoth(user.id(), id, body.expectedRevision());
    }

    @PostMapping("/drafts/confirm")
    @Operation(summary = "Confirm Ready drafts in the given order",
            description = "Returns confirmed[] and skipped[{id, reason}]. Idempotency-Key + expectedRevision required.")
    public ResponseEntity<String> confirm(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @Valid @RequestBody ConfirmRequest body) {
        return idempotency.execute(user.id(), key, "POST /drafts/confirm", body,
                () -> new IdempotencyService.Result(HttpStatus.OK,
                        ledger.confirm(user.id(), body.ids(), body.expectedRevision())));
    }

    @PostMapping("/transactions/import")
    @Operation(summary = "Import reviewed TNG history rows",
            description = "mode=openingHistory. Rows are history (no cash effect). Each row returns confirmed, pending "
                    + "(NEEDS_REVIEW / POSSIBLE_DUPLICATE, left in the inbox) or skipped (EXACT_IMPORT_DUPLICATE). "
                    + "Idempotency-Key + expectedRevision required.")
    public ResponseEntity<String> importHistory(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @RequestBody LedgerService.ImportRequest body) {
        return idempotency.execute(user.id(), key, "POST /transactions/import", body,
                () -> new IdempotencyService.Result(HttpStatus.OK, ledger.importHistory(user.id(), body)));
    }

    @DeleteMapping("/drafts/{id}")
    @Operation(summary = "Discard a draft", description = "?expectedRevision= required.")
    public ApiResponse<LedgerService.RemovedResult> discard(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                            @RequestParam long expectedRevision) {
        return ledger.discardDraft(user.id(), id, expectedRevision);
    }

    // ---- balance corrections ----

    @PostMapping("/balance-adjustments")
    @Operation(summary = "Correct the balance", description = "Corrections are not income or spending.")
    public ApiResponse<LedgerService.AdjustmentResult> correct(@AuthenticationPrincipal AppUser user,
                                                               @Valid @RequestBody CorrectionRequest body) {
        return ledger.correctBalance(user.id(), body.correctedBalanceSen(), body.reason(), body.expectedRevision());
    }

    @GetMapping("/balance-adjustments")
    @Operation(summary = "Correction history, newest first")
    public ApiResponse<Page<LedgerService.AdjustmentView>> adjustments(@AuthenticationPrincipal AppUser user,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return ledger.adjustments(user.id(), Page.request(cursor, limit));
    }
}
