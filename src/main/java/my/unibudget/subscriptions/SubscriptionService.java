package my.unibudget.subscriptions;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import my.unibudget.account.ProfileRepository;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.V2Field;
import my.unibudget.common.ConflictException;
import my.unibudget.common.NotFoundException;
import my.unibudget.common.ValidationException;
import my.unibudget.config.FinancialModel;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.SummaryService;
import my.unibudget.ledger.SummaryService.Summary;
import my.unibudget.subscriptions.SubscriptionRepository.Candidate;
import my.unibudget.subscriptions.SubscriptionRepository.Subscription;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Subscriptions (contract v0.1 §07). Tracking never pays, charges or cancels a real service; a reserved
 * renewal only counts toward planned funds. Every change checks {@code expectedRevision} and bumps it once.
 */
@Service
public class SubscriptionService {

    private final SubscriptionRepository subs;
    private final SummaryService summaries;
    private final RevisionGuard revisions;
    private final ProfileRepository profiles;
    private final Clock clock;
    private final boolean phaseA;
    private final boolean v2;

    @Autowired
    public SubscriptionService(SubscriptionRepository subs, SummaryService summaries, RevisionGuard revisions,
                               ProfileRepository profiles, Clock clock, FinancialModel model) {
        this.subs = subs;
        this.summaries = summaries;
        this.revisions = revisions;
        this.profiles = profiles;
        this.clock = clock;
        this.phaseA = model.phaseA();
        this.v2 = model.v2();
    }

    /** Phase A detection on (tests and tools). */
    public SubscriptionService(SubscriptionRepository subs, SummaryService summaries, RevisionGuard revisions,
                               ProfileRepository profiles, Clock clock) {
        this(subs, summaries, revisions, profiles, clock,
                FinancialModel.of(FinancialModel.Mode.V1, true));
    }

    /** A tracked subscription plus derived values. {@code annualSen} is null for Unknown cycles. */
    public record SubscriptionView(UUID id, String name, long amountSen, String cycle, LocalDate date,
                                   boolean reminder, boolean reserve, boolean active, Long annualSen,
                                   boolean reserveCounted) {
    }

    /** A detected payment awaiting a decision; {@code id} is the payment's transaction id. */
    /**
     * {@code reason} (NAME or CATEGORY) and {@code possibleMatches} are subscription phase A fields, shown from
     * FINANCIAL_MODEL=fields. Matches are never linked automatically.
     */
    public record SuggestionView(UUID id, String name, long amountSen, LocalDate date, UUID existingSubscriptionId,
                                 @V2Field String reason, @V2Field List<PossibleMatch> possibleMatches) {
    }

    /** An active subscription this payment may belong to: SAME_NAME or SAME_SERVICE_FAMILY_AND_AMOUNT. */
    public record PossibleMatch(UUID subscriptionId, String name, long amountSen, LocalDate nextRenewalDate,
                                String matchReason) {
    }

    public record Overview(List<SubscriptionView> subscriptions, List<SuggestionView> suggestions,
                           List<UUID> upcomingIds, int activeCount, int unknownCycleCount, long monthlySen,
                           long annualSen, long reservedSen, boolean renewalReminders) {
    }

    public record SubscriptionResult(SubscriptionView subscription, Summary summary) {
    }

    public record ResolveResult(Overview subscriptions, Summary summary) {
    }

    /** Create fields. */
    public record SubscriptionInput(String name, Long amountSen, String cycle, LocalDate date, Boolean reminder,
                                    Boolean reserve, Long expectedRevision) {
    }

    /** PATCH: a field that is absent stays unchanged; {@code date: null} clears the date. */
    public record SubscriptionPatch(boolean hasName, String name, boolean hasAmount, Long amountSen,
                                    boolean hasCycle, String cycle, boolean hasDate, LocalDate date,
                                    Boolean reminder, Boolean reserve, Boolean active, Long expectedRevision) {
    }

    public record ResolveRequest(String action, SubscriptionInput details, Long expectedRevision) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<Overview> list(UUID userId) {
        return ApiResponse.of(overview(userId), revisions.current(userId));
    }

    /** POST /subscriptions. RC6 form: name, amount 1..99,999,999 sen, cycle, renewal not in the past, unique name. */
    @Transactional
    public ApiResponse<SubscriptionResult> create(UUID userId, SubscriptionInput in) {
        long expected = requireRevision(in.expectedRevision());
        Subscription s = new Subscription(null, in.name() == null ? "" : in.name().strip(), orZero(in.amountSen()),
                in.cycle() == null ? "Monthly" : in.cycle(), in.date(), Boolean.TRUE.equals(in.reminder()),
                Boolean.TRUE.equals(in.reserve()), true);
        validate(s, in.amountSen(), true);
        start(userId, expected);
        requireUniqueName(userId, s.name(), null);
        Subscription saved = subs.insert(userId, s);
        return finish(userId, saved);
    }

    /** PATCH /subscriptions/{id}. {@code active=false} stops tracking; it never cancels a real service. */
    @Transactional
    public ApiResponse<SubscriptionResult> update(UUID userId, UUID id, SubscriptionPatch in) {
        long expected = requireRevision(in.expectedRevision());
        start(userId, expected);
        Subscription old = subs.find(userId, id).orElseThrow(() -> new NotFoundException("Subscription"));
        Subscription s = new Subscription(id,
                in.hasName() ? (in.name() == null ? "" : in.name().strip()) : old.name(),
                in.hasAmount() ? orZero(in.amountSen()) : old.amountSen(),
                in.hasCycle() ? (in.cycle() == null ? "" : in.cycle()) : old.cycle(),
                in.hasDate() ? in.date() : old.date(),
                in.reminder() != null ? in.reminder() : old.reminder(),
                in.reserve() != null ? in.reserve() : old.reserve(),
                in.active() != null ? in.active() : old.active());
        validate(s, in.hasAmount() ? in.amountSen() : old.amountSen(), in.hasDate());
        requireUniqueName(userId, s.name(), id);
        return finish(userId, subs.update(userId, s));
    }

    /**
     * POST /subscription-suggestions/{id}/resolve: track (save the reviewed details, upserting by name),
     * ordinary (not a subscription) or dismiss. The decision is remembered so the suggestion never returns.
     */
    @Transactional
    public ApiResponse<ResolveResult> resolve(UUID userId, UUID transactionId, ResolveRequest in) {
        long expected = requireRevision(in.expectedRevision());
        String action = in.action() == null ? "" : in.action();
        if (!List.of("track", "ordinary", "dismiss").contains(action)) {
            throw new ValidationException(Map.of("action", "Use track, ordinary or dismiss."));
        }
        if ("track".equals(action) && in.details() == null) {
            throw new ValidationException(Map.of("details", "Confirm the billing information before tracking."));
        }
        start(userId, expected);
        List<Candidate> candidates = subs.unresolvedCandidates(userId, LocalDate.now(clock), phaseA);
        Candidate target = suggestions(candidates).stream().filter(c -> c.transactionId().equals(transactionId))
                .findFirst().orElseThrow(() -> new NotFoundException("Suggestion"));
        if ("track".equals(action)) {
            SubscriptionInput d = in.details();
            UUID existingId = subs.findByNameKey(userId, SubscriptionRules.nameKey(target.name()))
                    .map(Subscription::id).orElse(null);
            Subscription s = new Subscription(existingId, d.name() == null ? "" : d.name().strip(),
                    orZero(d.amountSen()), d.cycle() == null ? "Monthly" : d.cycle(), d.date(),
                    Boolean.TRUE.equals(d.reminder()), Boolean.TRUE.equals(d.reserve()), true);
            validate(s, d.amountSen(), true);
            requireUniqueName(userId, s.name(), existingId);
            if (existingId == null) {
                subs.insert(userId, s);
            } else {
                subs.update(userId, s);
            }
        }
        // RC6 shows one suggestion per name: payments with the same name seen so far are resolved together.
        String key = SubscriptionRules.nameKey(target.name());
        List<UUID> sameName = candidates.stream().filter(c -> SubscriptionRules.nameKey(c.name()).equals(key))
                .map(Candidate::transactionId).filter(t -> !t.equals(transactionId)).toList();
        subs.markResolved(userId, List.of(transactionId), action);
        subs.markResolved(userId, sameName, "seen");
        long revision = revisions.bump(userId);
        return ApiResponse.of(new ResolveResult(overview(userId), summaries.summary(userId)), revision);
    }

    // ---- views (also used by /bootstrap and the copilot) ----

    public Overview overview(UUID userId) {
        LocalDate today = LocalDate.now(clock);
        List<Subscription> all = subs.list(userId);
        List<SubscriptionRules.Payment> payments = subs.expensesBetween(userId, today,
                today.plusDays(SubscriptionRules.RESERVE_WINDOW_DAYS));
        List<SubscriptionView> views = all.stream().map(s -> new SubscriptionView(s.id(), s.name(), s.amountSen(),
                s.cycle(), s.date(), s.reminder(), s.reserve(), s.active(),
                SubscriptionRules.annualSen(s.cycle(), s.amountSen()),
                SubscriptionRules.reserveCounts(s, payments, today, v2))).toList();
        List<SuggestionView> suggestions = new ArrayList<>();
        for (Candidate c : suggestions(subs.unresolvedCandidates(userId, today, phaseA))) {
            String key = SubscriptionRules.nameKey(c.name());
            UUID existing = all.stream().filter(s -> SubscriptionRules.nameKey(s.name()).equals(key))
                    .map(Subscription::id).findFirst().orElse(null);
            suggestions.add(new SuggestionView(c.transactionId(), c.name(), c.amountSen(), c.date(), existing,
                    c.reason(), possibleMatches(c, all)));
        }
        long annual = SubscriptionRules.annualSen(all);
        boolean reminders = subs.renewalReminders(userId);
        int active = (int) all.stream().filter(Subscription::active).count();
        int unknown = (int) all.stream().filter(s -> s.active() && "Unknown".equals(s.cycle())).count();
        return new Overview(views, suggestions,
                SubscriptionRules.upcoming(all, today, reminders).stream().map(Subscription::id).toList(),
                active, unknown, SubscriptionRules.monthlySen(annual), annual,
                SubscriptionRules.reserveSen(all, payments, today, v2), reminders);
    }

    /**
     * Active subscriptions a payment may belong to: the same name, or the same service family with the identical
     * amount ("Google" RM8.90 may be YouTube Premium or Google One RM8.90). The user always chooses.
     */
    static List<PossibleMatch> possibleMatches(Candidate c, List<Subscription> all) {
        String key = SubscriptionRules.nameKey(c.name());
        String family = SubscriptionRules.family(c.name());
        List<PossibleMatch> out = new ArrayList<>();
        for (Subscription s : all) {
            if (!s.active()) {
                continue;
            }
            String reason = SubscriptionRules.nameKey(s.name()).equals(key) ? "SAME_NAME"
                    : family != null && family.equals(SubscriptionRules.family(s.name())) && s.amountSen() == c.amountSen()
                            ? "SAME_SERVICE_FAMILY_AND_AMOUNT" : null;
            if (reason != null) {
                out.add(new PossibleMatch(s.id(), s.name(), s.amountSen(), s.date(), reason));
            }
        }
        return List.copyOf(out);
    }

    /** One suggestion per name key: the oldest unresolved payment. */
    static List<Candidate> suggestions(List<Candidate> candidates) {
        Set<String> keys = new HashSet<>();
        return candidates.stream().filter(c -> keys.add(SubscriptionRules.nameKey(c.name()))).toList();
    }

    // ---- helpers ----

    private ApiResponse<SubscriptionResult> finish(UUID userId, Subscription saved) {
        long revision = revisions.bump(userId);
        LocalDate today = LocalDate.now(clock);
        boolean counted = SubscriptionRules.reserveCounts(saved, subs.expensesBetween(userId, today,
                today.plusDays(SubscriptionRules.RESERVE_WINDOW_DAYS)), today, v2);
        SubscriptionView view = new SubscriptionView(saved.id(), saved.name(), saved.amountSen(), saved.cycle(),
                saved.date(), saved.reminder(), saved.reserve(), saved.active(),
                SubscriptionRules.annualSen(saved.cycle(), saved.amountSen()), counted);
        return ApiResponse.of(new SubscriptionResult(view, summaries.summary(userId)), revision);
    }

    private void start(UUID userId, long expectedRevision) {
        revisions.lockAndCheck(userId, expectedRevision);
        if (!profiles.isOnboarded(userId)) {
            throw new ConflictException("ONBOARDING_REQUIRED", "Finish setting up your financial plan first.");
        }
    }

    private void requireUniqueName(UUID userId, String name, UUID selfId) {
        subs.findByNameKey(userId, SubscriptionRules.nameKey(name))
                .filter(other -> !other.id().equals(selfId))
                .ifPresent(other -> {
                    throw new ValidationException(Map.of("name",
                            "This service is already tracked. Edit its existing record."));
                });
    }

    /**
     * RC6 rules. The renewal date may not be in the past when it is being set (an existing past date is kept
     * when only other fields change, as RC6's tracking switch does).
     */
    private void validate(Subscription s, Long rawAmount, boolean dateBeingSet) {
        LocalDate today = LocalDate.now(clock);
        new ValidationException.Collector()
                .check(!s.name().isEmpty() && s.name().length() <= SubscriptionRules.MAX_NAME, "name",
                        "Name must be 1-80 characters.")
                .check(rawAmount != null && rawAmount > 0 && rawAmount <= SubscriptionRules.MAX_SEN, "amountSen",
                        "Amount must be 1-99,999,999 sen.")
                .check(SubscriptionRules.CYCLES.contains(s.cycle()), "cycle",
                        "Use Weekly, Monthly, Quarterly, Yearly or Unknown.")
                .check(!dateBeingSet || s.date() == null || !s.date().isBefore(today), "date",
                        "The renewal date cannot be in the past.")
                .check(s.date() != null || !(s.reminder() || s.reserve()), "date",
                        "A renewal date is required for a reminder or reserve.")
                .throwIfAny();
    }

    private static long orZero(Long v) {
        return v == null ? 0 : v;
    }

    private static long requireRevision(Long expected) {
        if (expected == null) {
            throw new ValidationException(Map.of("expectedRevision", "Send the revision your change is based on."));
        }
        return expected;
    }
}
