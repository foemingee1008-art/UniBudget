package my.unibudget.plans;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import my.unibudget.account.ProfileRepository;
import my.unibudget.api.ApiResponse;
import my.unibudget.common.ApiException;
import my.unibudget.common.ConflictException;
import my.unibudget.common.NotFoundException;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.SummaryService;
import my.unibudget.ledger.SummaryService.Summary;
import my.unibudget.ledger.Vocabulary;
import my.unibudget.plans.PlanRepository.FinancialPlan;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Plans (contract v0.1 §07): reservations are allocations of existing cash, never transactions. Every change
 * checks {@code expectedRevision}, bumps the revision once and returns all plans (priority changes affect
 * several) plus the fresh summary.
 */
@Service
public class PlanService {

    private final PlanRepository plans;
    private final SummaryService summaries;
    private final RevisionGuard revisions;
    private final ProfileRepository profiles;

    public PlanService(PlanRepository plans, SummaryService summaries, RevisionGuard revisions,
                       ProfileRepository profiles) {
        this.plans = plans;
        this.summaries = summaries;
        this.revisions = revisions;
        this.profiles = profiles;
    }

    /** A plan with RC6's derived values. {@code queueRank} is 0 when paused or completed. */
    public record PlanView(UUID id, String name, String term, long targetSen, long priorSen, long reservedSen,
                           LocalDate date, boolean pinned, int rank, boolean paused,
                           long savedSen, long remainingSen, boolean done, int percent, int queueRank,
                           String status, long allocationLimitSen) {
    }

    public record PlansResult(List<PlanView> plans, Summary summary) {
    }

    public record RemovedResult(UUID removedId, List<PlanView> plans, Summary summary) {
    }

    /** Create/edit fields; on PATCH null = unchanged. */
    public record PlanInput(String name, String term, Long targetSen, Long priorSen, LocalDate date, Boolean pinned,
                            Long expectedRevision) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<List<PlanView>> list(UUID userId) {
        return ApiResponse.of(views(userId), revisions.current(userId));
    }

    /** POST /plans: the RC6 plan editor requires a name, positive target, prior <= target and a date. */
    @Transactional
    public ApiResponse<PlansResult> create(UUID userId, PlanInput in) {
        long expected = requireRevision(in.expectedRevision());
        String name = in.name() == null ? "" : in.name().strip();
        String term = in.term() == null ? "Short-term" : in.term();
        validate(name, term, in.targetSen(), in.priorSen() == null ? 0L : in.priorSen(), 0, in.date());
        start(userId, expected);
        FinancialPlan created = plans.insert(userId, name, term, in.targetSen(),
                in.priorSen() == null ? 0 : in.priorSen(), 0, in.date(), false, 0);
        if (Boolean.TRUE.equals(in.pinned())) {
            apply(userId, PlanRules.pin(created, true, plans.list(userId)));
        }
        return finish(userId);
    }

    /** PATCH /plans/{id}: changing the term unpins first (RC6 editor); then the pinned flag is applied. */
    @Transactional
    public ApiResponse<PlansResult> update(UUID userId, UUID id, PlanInput in) {
        long expected = requireRevision(in.expectedRevision());
        start(userId, expected);
        FinancialPlan p = planOr404(userId, id);
        String name = in.name() != null ? in.name().strip() : p.name();
        String term = in.term() != null ? in.term() : p.term();
        long target = in.targetSen() != null ? in.targetSen() : p.targetSen();
        long prior = in.priorSen() != null ? in.priorSen() : p.priorSen();
        LocalDate date = in.date() != null ? in.date() : p.date();
        validate(name, term, target, prior, p.reservedSen(), date);
        if (!term.equals(p.term()) && p.pinned()) {
            plans.setPin(userId, id, false, 0);
        }
        plans.updateDetails(userId, id, name, term, target, prior, date);
        boolean pin = in.pinned() != null ? in.pinned() : (p.pinned() && term.equals(p.term()));
        FinancialPlan current = planOr404(userId, id);
        apply(userId, PlanRules.pin(current, pin, plans.list(userId)));
        return finish(userId);
    }

    /** POST /plans/{id}/priority: pin | unpin | makeFirst | pause | resume. Never reallocates funds. */
    @Transactional
    public ApiResponse<PlansResult> priority(UUID userId, UUID id, String action, Long expectedRevision) {
        long expected = requireRevision(expectedRevision);
        start(userId, expected);
        FinancialPlan p = planOr404(userId, id);
        List<FinancialPlan> all = plans.list(userId);
        switch (action == null ? "" : action) {
            case "pin" -> apply(userId, PlanRules.pin(p, true, all));
            case "unpin" -> apply(userId, PlanRules.pin(p, false, all));
            case "makeFirst" -> apply(userId, PlanRules.makeFirst(p, all));
            case "pause" -> plans.setPaused(userId, id, true);
            case "resume" -> plans.setPaused(userId, id, false);
            default -> throw new ValidationException(Map.of("action", "Use pin, unpin, makeFirst, pause or resume."));
        }
        return finish(userId);
    }

    /** POST /plans/{id}/allocate: only the queue leader, 0 < amount <= min(remaining, flexible). */
    @Transactional
    public ApiResponse<PlansResult> allocate(UUID userId, UUID id, Long amountSen, Long expectedRevision) {
        long expected = requireRevision(expectedRevision);
        if (amountSen == null || amountSen <= 0) {
            throw new ValidationException(Map.of("amountSen", "Amount must be more than 0 sen."));
        }
        start(userId, expected);
        FinancialPlan p = planOr404(userId, id);
        long limit = PlanRules.allocationLimit(p, plans.list(userId), summaries.summary(userId).flexibleSen());
        if (amountSen > limit) {
            throw ApiException.unprocessable("ALLOCATION_LIMIT_EXCEEDED", limit == 0
                    ? "This plan cannot receive funds now: only the first plan in the queue can, and only from flexible funds."
                    : "You can allocate at most " + limit + " sen to this plan right now.");
        }
        plans.setReserved(userId, id, Math.addExact(p.reservedSen(), amountSen));
        return finish(userId);
    }

    /** POST /plans/{id}/release: returns all reserved funds to flexible. No cash movement. */
    @Transactional
    public ApiResponse<PlansResult> release(UUID userId, UUID id, Long expectedRevision) {
        long expected = requireRevision(expectedRevision);
        start(userId, expected);
        planOr404(userId, id);
        plans.setReserved(userId, id, 0);
        return finish(userId);
    }

    /** DELETE /plans/{id}: removes the plan and releases its reservation. No cash movement. */
    @Transactional
    public ApiResponse<RemovedResult> delete(UUID userId, UUID id, long expectedRevision) {
        start(userId, expectedRevision);
        planOr404(userId, id);
        plans.delete(userId, id);
        long revision = revisions.bump(userId);
        return ApiResponse.of(new RemovedResult(id, views(userId), summaries.summary(userId)), revision);
    }

    // ---- helpers ----

    /** All plans in funding order with derived values (also used by /bootstrap). */
    public List<PlanView> views(UUID userId) {
        List<FinancialPlan> all = plans.list(userId);
        long flexible = summaries.summary(userId).flexibleSen();
        return all.stream().sorted(PlanRules.ORDER).map(p -> new PlanView(p.id(), p.name(), p.term(), p.targetSen(),
                p.priorSen(), p.reservedSen(), p.date(), p.pinned(), p.rank(), p.paused(), PlanRules.saved(p),
                PlanRules.remaining(p), PlanRules.done(p), PlanRules.percent(p), PlanRules.rankOf(p, all),
                PlanRules.status(p, all), PlanRules.allocationLimit(p, all, flexible))).toList();
    }

    private void apply(UUID userId, List<PlanRules.PinChange> changes) {
        for (PlanRules.PinChange c : changes) {
            plans.setPin(userId, c.id(), c.pinned(), c.rank());
        }
    }

    private ApiResponse<PlansResult> finish(UUID userId) {
        long revision = revisions.bump(userId);
        return ApiResponse.of(new PlansResult(views(userId), summaries.summary(userId)), revision);
    }

    private void start(UUID userId, long expectedRevision) {
        revisions.lockAndCheck(userId, expectedRevision);
        if (!profiles.isOnboarded(userId)) {
            throw new ConflictException("ONBOARDING_REQUIRED", "Finish setting up your financial plan first.");
        }
    }

    private FinancialPlan planOr404(UUID userId, UUID id) {
        return plans.find(userId, id).orElseThrow(() -> new NotFoundException("Plan"));
    }

    private static long requireRevision(Long expected) {
        if (expected == null) {
            throw new ValidationException(Map.of("expectedRevision", "Send the revision your change is based on."));
        }
        return expected;
    }

    /** RC6 editor: name, positive target, prior + reserved <= target, date required. */
    private static void validate(String name, String term, Long target, long prior, long reserved, LocalDate date) {
        new ValidationException.Collector()
                .check(name != null && !name.isEmpty() && name.length() <= 80, "name", "Name must be 1-80 characters.")
                .check(Vocabulary.PLAN_TERMS.contains(term), "term", "Use Short-term or Long-term.")
                .check(target != null && target > 0 && target <= Vocabulary.MAX_ONBOARDING_SEN, "targetSen",
                        "Target must be more than 0 sen.")
                .check(prior >= 0, "priorSen", "Saved funds cannot be negative.")
                .check(target == null || prior + reserved <= target, "priorSen", "Saved funds cannot exceed the target.")
                .check(date != null, "date", "Choose a date.")
                .throwIfAny();
    }
}
