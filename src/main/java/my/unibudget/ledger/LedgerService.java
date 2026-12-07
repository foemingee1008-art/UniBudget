package my.unibudget.ledger;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import my.unibudget.account.ProfileRepository;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.Page;
import my.unibudget.common.ApiException;
import my.unibudget.common.ConflictException;
import my.unibudget.common.NotFoundException;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.SummaryService.Summary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Confirmed transactions, drafts and balance corrections (contract v0.1 §04–06). Every financial write:
 * locks the account and checks {@code expectedRevision} → applies the change → bumps the revision once →
 * returns the affected record(s), the fresh summary and the new revision, all in one database transaction.
 * Ports RC6 TransactionLedger semantics exactly (see {@link LedgerRules}).
 */
@Service
public class LedgerService {

    private final LedgerRepository ledger;
    private final SummaryService summaries;
    private final RevisionGuard revisions;
    private final ProfileRepository profiles;
    private final Clock clock;

    public LedgerService(LedgerRepository ledger, SummaryService summaries, RevisionGuard revisions,
                         ProfileRepository profiles, Clock clock) {
        this.ledger = ledger;
        this.summaries = summaries;
        this.revisions = revisions;
        this.profiles = profiles;
        this.clock = clock;
    }

    // ---- response shapes -------------------------------------------------------------------------------

    public record RecordResult(LedgerRecord record, Summary summary) {
    }

    public record DraftView(LedgerRecord draft, String reviewStatus) {
    }

    public record DraftResult(DraftView draft, String clientMutationId, Summary summary) {
    }

    public record RemovedResult(UUID removedId, Summary summary) {
    }

    public record DeletionPreview(UUID id, long balanceBeforeSen, long balanceAfterSen, long balanceChangeSen) {
    }

    public record Skipped(UUID id, String reason) {
    }

    public record ConfirmResult(List<LedgerRecord> confirmed, List<Skipped> skipped, Summary summary) {
    }

    public record AdjustmentView(UUID id, long deltaSen, String reason, LocalDate date, long revision) {
    }

    public record AdjustmentResult(AdjustmentView adjustment, Summary summary) {
    }

    // ---- reads -------------------------------------------------------------------------------------------

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<Page<LedgerRecord>> list(UUID userId, LedgerRepository.Filter filter, Page.Request page) {
        List<LedgerRecord> rows = withEffects(userId, ledger.list(userId, filter, page.offset(), page.limit() + 1));
        return ApiResponse.of(Page.of(rows, page), revisions.current(userId));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<DeletionPreview> deletionPreview(UUID userId, UUID id) {
        LedgerRecord r = confirmedOr404(userId, id);
        long before = summaries.balance(userId);
        return ApiResponse.of(new DeletionPreview(id, before, before - r.cashDelta(), -r.cashDelta()),
                revisions.current(userId));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<DraftView> draftViews(UUID userId) {
        LocalDate today = LocalDate.now(clock);
        List<LedgerRecord> drafts = ledger.drafts(userId);
        List<DraftView> out = new ArrayList<>();
        for (LedgerRecord d : drafts) {
            out.add(new DraftView(d, status(userId, d, drafts, today)));
        }
        return out;
    }

    // ---- confirmed transactions ----------------------------------------------------------------------------

    /** POST /transactions: a complete, valid record saved directly as confirmed (RC6 manual entry). */
    @Transactional
    public ApiResponse<RecordResult> create(UUID userId, RecordInput in) {
        long expected = requireRevision(in.expectedRevision());
        ValidationException.Collector c = new ValidationException.Collector();
        in.checkValues(c, true);
        c.throwIfAny();
        LedgerRepository.Fields f = fields(in, null);
        requireValid(f, false);
        start(userId, expected);
        checkFingerprint(userId, in.source(), in.importFingerprint());
        LedgerRecord r = ledger.insert(userId, LedgerRecord.CONFIRMED, f, in.source(), false, in.importFingerprint());
        return finish(userId, new RecordResult(r, null));
    }

    /** PATCH /transactions/{id}: edits a confirmed record; the balance changes by the difference only. */
    @Transactional
    public ApiResponse<RecordResult> update(UUID userId, UUID id, RecordInput in) {
        long expected = requireRevision(in.expectedRevision());
        ValidationException.Collector c = new ValidationException.Collector();
        in.checkValues(c, false);
        c.throwIfAny();
        start(userId, expected);
        LedgerRecord old = confirmedOr404(userId, id);
        rejectImmutable(old, in);
        LedgerRepository.Fields f = fields(in, old);
        requireValid(f, old.history());
        LedgerRecord r = ledger.update(userId, id, f);
        return finish(userId, new RecordResult(r, null));
    }

    /** DELETE /transactions/{id}: reverses exactly this record's cash effect once. */
    @Transactional
    public ApiResponse<RemovedResult> delete(UUID userId, UUID id, long expectedRevision) {
        start(userId, expectedRevision);
        confirmedOr404(userId, id);
        ledger.delete(userId, id);
        return finish(userId, new RemovedResult(id, null));
    }

    // ---- drafts ----------------------------------------------------------------------------------------------

    /** POST /drafts: may be incomplete; no balance impact. Exact import fingerprints are unique per source. */
    @Transactional
    public ApiResponse<DraftResult> createDraft(UUID userId, RecordInput in) {
        long expected = requireRevision(in.expectedRevision());
        ValidationException.Collector c = new ValidationException.Collector();
        in.checkValues(c, true);
        c.throwIfAny();
        start(userId, expected);
        checkFingerprint(userId, in.source(), in.importFingerprint());
        LedgerRecord d = ledger.insert(userId, LedgerRecord.DRAFT, fields(in, null), in.source(), false,
                in.importFingerprint());
        return finishDraft(userId, d, in.clientMutationId());
    }

    /** PATCH /drafts/{id}. */
    @Transactional
    public ApiResponse<DraftResult> updateDraft(UUID userId, UUID id, RecordInput in) {
        long expected = requireRevision(in.expectedRevision());
        ValidationException.Collector c = new ValidationException.Collector();
        in.checkValues(c, false);
        c.throwIfAny();
        start(userId, expected);
        LedgerRecord old = draftOr404(userId, id);
        rejectImmutable(old, in);
        LedgerRecord d = ledger.update(userId, id, fields(in, old));
        return finishDraft(userId, d, in.clientMutationId());
    }

    /** POST /drafts/{id}/keep-both: explicit decision; resolves the fuzzy-duplicate flag only. */
    @Transactional
    public ApiResponse<DraftResult> keepBoth(UUID userId, UUID id, long expectedRevision) {
        start(userId, expectedRevision);
        draftOr404(userId, id);
        ledger.setDuplicateResolved(userId, id);
        return finishDraft(userId, draftOr404(userId, id), null);
    }

    /** DELETE /drafts/{id}: discards a draft; no cash impact. */
    @Transactional
    public ApiResponse<RemovedResult> discardDraft(UUID userId, UUID id, long expectedRevision) {
        start(userId, expectedRevision);
        draftOr404(userId, id);
        ledger.delete(userId, id);
        return finish(userId, new RemovedResult(id, null));
    }

    /**
     * POST /drafts/confirm (RC6 {@code confirm}): processes ids in the supplied order and confirms only Ready
     * drafts; others are skipped with a reason. Each draft is confirmed at most once (its id is kept).
     */
    @Transactional
    public ApiResponse<ConfirmResult> confirm(UUID userId, List<UUID> ids, long expectedRevision) {
        start(userId, expectedRevision);
        LocalDate today = LocalDate.now(clock);
        List<LedgerRecord> confirmed = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        for (UUID id : new java.util.LinkedHashSet<>(ids)) {
            List<LedgerRecord> drafts = ledger.drafts(userId);
            LedgerRecord d = drafts.stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
            if (d == null) {
                skipped.add(new Skipped(id, "NOT_FOUND"));
                continue;
            }
            String status = status(userId, d, drafts, today);
            if (!LedgerRules.READY.equals(status)) {
                skipped.add(new Skipped(id, status));
                continue;
            }
            confirmed.add(ledger.confirm(userId, id));
        }
        long revision = confirmed.isEmpty() ? revisions.current(userId) : revisions.bump(userId);
        return ApiResponse.of(new ConfirmResult(withEffects(userId, confirmed), skipped, summaries.summary(userId)),
                revision);
    }

    // ---- TNG history import ------------------------------------------------------------------------------------

    public static final String IMPORT_SOURCE = "TNG History Import";
    public static final int MAX_IMPORT_ROWS = 500;
    /** RC6 kept the statement reference in the note; it is protected metadata now, never a visible note. */
    static final String TNG_NOTE_PREFIX = "TNG PDF row:";

    /** One reviewed statement row (contract §05). {@code type} or {@code category} may be missing: it stays in review. */
    public record ImportRow(String clientMutationId, String name, Long amountSen, String type, String category,
                            LocalDate date, String note, String importFingerprint, Boolean duplicateResolved) {
    }

    public record ImportRequest(String mode, List<ImportRow> rows, Long expectedRevision) {
    }

    /** status: confirmed | pending | skipped; reason for pending/skipped; id of the saved record (null if skipped). */
    public record RowOutcome(int index, String clientMutationId, String status, String reason, UUID id) {
    }

    public record ImportResult(List<RowOutcome> rows, int confirmedCount, int pendingCount, int skippedCount,
                               Summary summary) {
    }

    /**
     * POST /transactions/import (RC6 commitRecorderRecords with confirm): rows are processed in order. Each row
     * is history (zero cash effect). An exact fingerprint already used by this user and source (confirmed or
     * draft, or earlier in this request) is skipped as EXACT_IMPORT_DUPLICATE, and Keep Both cannot override
     * that. Otherwise the row becomes a draft and is confirmed at once if Ready; if it needs review or may be a
     * duplicate it stays pending in the inbox. One revision bump for the whole import.
     */
    @Transactional
    public ApiResponse<ImportResult> importHistory(UUID userId, ImportRequest req) {
        long expected = requireRevision(req.expectedRevision());
        List<ImportRow> rows = req.rows() == null ? List.of() : req.rows();
        LocalDate today = LocalDate.now(clock);
        ValidationException.Collector c = new ValidationException.Collector()
                .check("openingHistory".equals(req.mode()), "mode", "Use mode openingHistory.")
                .check(!rows.isEmpty() && rows.size() <= MAX_IMPORT_ROWS, "rows",
                        "Send 1-" + MAX_IMPORT_ROWS + " reviewed rows.");
        for (int i = 0; i < rows.size(); i++) {
            ImportRow r = rows.get(i);
            String p = "rows[" + i + "].";
            if (r == null) {
                c.check(false, p.substring(0, p.length() - 1), "Row is empty.");
                continue;
            }
            c.check(r.name() == null || r.name().length() <= 120, p + "name", "At most 120 characters.")
                    .check(r.amountSen() == null || (r.amountSen() >= 0 && r.amountSen() <= Vocabulary.MAX_LEDGER_SEN),
                            p + "amountSen", "Amount must be between 0 and 99,999,999 sen.")
                    .check(r.type() == null || Vocabulary.TYPES.contains(r.type()), p + "type",
                            "Use one of " + Vocabulary.TYPES + ".")
                    .check(r.category() == null || Vocabulary.CATEGORIES.contains(r.category()), p + "category",
                            "Use one of the RC6 categories.")
                    .check(r.date() == null || !r.date().isAfter(today), p + "date", "Date cannot be in the future.")
                    .check(r.note() == null || r.note().length() <= 500, p + "note", "At most 500 characters.")
                    .check(r.importFingerprint() != null && !r.importFingerprint().isBlank()
                            && r.importFingerprint().length() <= 200, p + "importFingerprint",
                            "Each imported row needs its opaque fingerprint (1-200 characters).")
                    .check(r.clientMutationId() == null || r.clientMutationId().length() <= 100,
                            p + "clientMutationId", "At most 100 characters.");
        }
        c.throwIfAny();
        start(userId, expected);

        List<RowOutcome> outcomes = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int confirmedCount = 0;
        int pendingCount = 0;
        for (int i = 0; i < rows.size(); i++) {
            ImportRow r = rows.get(i);
            String fp = r.importFingerprint();
            if (!seen.add(fp) || ledger.fingerprintTaken(userId, IMPORT_SOURCE, fp)) {
                outcomes.add(new RowOutcome(i, r.clientMutationId(), "skipped", "EXACT_IMPORT_DUPLICATE", null));
                continue;
            }
            String note = r.note() == null || r.note().startsWith(TNG_NOTE_PREFIX) ? "" : r.note();
            LedgerRecord d = ledger.insert(userId, LedgerRecord.DRAFT, new LedgerRepository.Fields(
                    r.name() == null ? "" : r.name().strip(), r.amountSen(), r.type(),
                    r.category() == null ? Vocabulary.UNCATEGORISED : r.category(), r.date(), note, null,
                    r.type() == null), IMPORT_SOURCE, true, fp);
            if (Boolean.TRUE.equals(r.duplicateResolved())) {
                ledger.setDuplicateResolved(userId, d.id());
                d = ledger.find(userId, d.id()).orElseThrow();
            }
            String status = status(userId, d, ledger.drafts(userId), today);
            if (LedgerRules.READY.equals(status)) {
                ledger.confirm(userId, d.id());
                outcomes.add(new RowOutcome(i, r.clientMutationId(), "confirmed", null, d.id()));
                confirmedCount++;
            } else {
                outcomes.add(new RowOutcome(i, r.clientMutationId(), "pending", status, d.id()));
                pendingCount++;
            }
        }
        int skipped = rows.size() - confirmedCount - pendingCount;
        long revision = skipped == rows.size() ? revisions.current(userId) : revisions.bump(userId);
        return ApiResponse.of(new ImportResult(outcomes, confirmedCount, pendingCount, skipped,
                summaries.summary(userId)), revision);
    }

    // ---- balance corrections ---------------------------------------------------------------------------------

    /** POST /balance-adjustments: appends a correction so the balance equals {@code correctedBalanceSen}. */
    @Transactional
    public ApiResponse<AdjustmentResult> correctBalance(UUID userId, long correctedBalanceSen, String reason,
                                                        long expectedRevision) {
        String why = reason == null ? "" : reason.strip();
        new ValidationException.Collector()
                .check(correctedBalanceSen >= 0 && correctedBalanceSen <= Vocabulary.MAX_SETTINGS_SEN,
                        "correctedBalanceSen", "Corrected balance must be between 0 and 99,999,999 sen.")
                .check(!why.isEmpty() && why.length() <= 100, "reason", "Give a reason of 1-100 characters.")
                .throwIfAny();
        start(userId, expectedRevision);
        long delta = Math.subtractExact(correctedBalanceSen, summaries.balance(userId));
        if (delta == 0) {
            throw ApiException.unprocessable("BALANCE_UNCHANGED", "The corrected balance equals the current balance.");
        }
        long revision = revisions.bump(userId);
        AdjustmentView a = profiles.insertAdjustment(userId, delta, why, revision);
        return ApiResponse.of(new AdjustmentResult(a, summaries.summary(userId)), revision);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<Page<AdjustmentView>> adjustments(UUID userId, Page.Request page) {
        return ApiResponse.of(Page.of(profiles.adjustments(userId, page.offset(), page.limit() + 1), page),
                revisions.current(userId));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private void start(UUID userId, long expectedRevision) {
        revisions.lockAndCheck(userId, expectedRevision);
        if (!profiles.isOnboarded(userId)) {
            throw new ConflictException("ONBOARDING_REQUIRED", "Finish setting up your financial plan first.");
        }
    }

    private ApiResponse<RecordResult> finish(UUID userId, RecordResult r) {
        long revision = revisions.bump(userId);
        return ApiResponse.of(new RecordResult(withEffects(userId, List.of(r.record())).getFirst(),
                summaries.summary(userId)), revision);
    }

    /**
     * Adds each confirmed record's allocation ({@code fundingEffect}) from the same snapshot the summary uses.
     * Skipped when the field is hidden (financial model v1), so v1 does no extra work.
     */
    public List<LedgerRecord> withEffects(UUID userId, List<LedgerRecord> records) {
        if (!summaries.model().showsNewFields() || records.isEmpty()) {
            return records;
        }
        return summaries.allocations(userId).withEffects(records);
    }

    private ApiResponse<RemovedResult> finish(UUID userId, RemovedResult r) {
        long revision = revisions.bump(userId);
        return ApiResponse.of(new RemovedResult(r.removedId(), summaries.summary(userId)), revision);
    }

    private ApiResponse<DraftResult> finishDraft(UUID userId, LedgerRecord d, String clientMutationId) {
        long revision = revisions.bump(userId);
        String status = status(userId, d, ledger.drafts(userId), LocalDate.now(clock));
        return ApiResponse.of(new DraftResult(new DraftView(d, status), clientMutationId, summaries.summary(userId)),
                revision);
    }

    private String status(UUID userId, LedgerRecord d, List<LedgerRecord> draftsInOrder, LocalDate today) {
        return LedgerRules.reviewStatus(d, today, ledger.confirmedMatches(userId, d), draftsInOrder);
    }

    private static long requireRevision(Long expected) {
        if (expected == null) {
            throw new ValidationException(Map.of("expectedRevision", "Send the revision your change is based on."));
        }
        return expected;
    }

    private LedgerRecord confirmedOr404(UUID userId, UUID id) {
        return ledger.find(userId, id).filter(r -> !r.isDraft()).orElseThrow(() -> new NotFoundException("Transaction"));
    }

    private LedgerRecord draftOr404(UUID userId, UUID id) {
        return ledger.find(userId, id).filter(LedgerRecord::isDraft).orElseThrow(() -> new NotFoundException("Draft"));
    }

    private void checkFingerprint(UUID userId, String source, String fingerprint) {
        if (fingerprint != null && ledger.fingerprintTaken(userId, source, fingerprint)) {
            throw new ConflictException("EXACT_IMPORT_DUPLICATE", "This record was already imported.");
        }
    }

    private static void rejectImmutable(LedgerRecord old, RecordInput in) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (in.source() != null && !in.source().equals(old.source())) {
            errors.put("source", "The source of a record cannot be changed.");
        }
        if (in.importFingerprint() != null && !in.importFingerprint().equals(old.importFingerprint())) {
            errors.put("importFingerprint", "The import fingerprint cannot be changed.");
        }
        if (!errors.isEmpty()) {
            throw new ValidationException(errors);
        }
    }

    /** Merges input over an existing record ({@code null} = keep); defaults for new records. */
    private static LedgerRepository.Fields fields(RecordInput in, LedgerRecord old) {
        String category = in.category() != null ? in.category()
                : old != null ? old.category() : Vocabulary.UNCATEGORISED;
        // Notification capture is not proof of a transaction type. Preserve unknown type
        // until the existing Inbox editor supplies an explicit choice.
        boolean detectorTypeUnknown = old == null && "Notification Detector".equals(in.source()) && in.type() == null;
        String type = in.type() != null ? in.type() : old != null ? old.type() : detectorTypeUnknown ? null : "Expense";
        boolean categoryChanged = old != null && in.category() != null && !in.category().equals(old.category());
        String categoryStatus = categoryChanged ? "manual" : old != null ? old.categoryStatus() : null;
        return new LedgerRepository.Fields(
                in.name() != null ? in.name().strip() : old != null ? old.name() : "",
                in.amountSen() != null ? in.amountSen() : old != null ? old.amountSen() : null,
                type,
                category,
                in.date() != null ? in.date() : old != null ? old.date() : null,
                in.note() != null ? in.note() : old != null ? old.note() : "",
                categoryStatus,
                detectorTypeUnknown || (old != null && in.type() == null && old.typeReview()),
                fundingSource(in, old, type));
    }

    /**
     * Financial model v2 funding source: omitted = unchanged on edits. Only Expense and Refund carry one (drafts
     * may hold one while their type is still unknown). Sending one for another type is an error; an inherited one
     * is cleared when an edit changes the type, so an older app changing Expense to Income never fails or leaves
     * an invalid record (docs/FINANCIAL_MODEL_V2.md §7).
     */
    static String fundingSource(RecordInput in, LedgerRecord old, String type) {
        boolean typeAllows = type == null || Vocabulary.FUNDED_TYPES.contains(type);
        if (in.fundingSource() != null) {
            if (!typeAllows) {
                throw new ValidationException(Map.of("fundingSource",
                        "Paid from applies only to Expense and Refund records."));
            }
            return in.fundingSource();
        }
        String inherited = old != null ? old.fundingSource() : null;
        return typeAllows ? inherited : null;
    }

    /** RC6 {@code valid} for a record that is (or stays) confirmed, reported per field. */
    private void requireValid(LedgerRepository.Fields f, boolean history) {
        LocalDate today = LocalDate.now(clock);
        new ValidationException.Collector()
                .check(f.name() != null && !f.name().isBlank(), "name", "Name is required.")
                .check(f.amountSen() != null && f.amountSen() > 0 && f.amountSen() <= Vocabulary.MAX_LEDGER_SEN,
                        "amountSen", "Amount must be between 1 and 99,999,999 sen.")
                .check(f.category() != null && !Vocabulary.UNCATEGORISED.equals(f.category()),
                        "category", "Choose a category.")
                .check(f.type() != null && !f.typeReview(), "type", "Choose a type.")
                .check(history || f.date() != null, "date", "Date is required.")
                .check(history || f.date() == null || !f.date().isAfter(today), "date", "Date cannot be in the future.")
                .throwIfAny();
    }
}
