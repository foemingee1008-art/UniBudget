package my.unibudget.account;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import my.unibudget.account.ProfileRepository.OnboardingDraft;
import my.unibudget.api.ApiResponse;
import my.unibudget.common.ConflictException;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.ledger.LedgerRepository;
import my.unibudget.ledger.Vocabulary;
import my.unibudget.plans.PlanRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Financial onboarding (contract v0.1 §03, §06; schema §03). The draft lets the app resume at steps 1–4.
 * Completion is ONE atomic write: opening anchor, settings, optional goal plan and optional history rows, then
 * the draft is removed and the revision bumped. A second completion is rejected (409 ALREADY_ONBOARDED); a
 * retried identical request with the same Idempotency-Key replays the first result.
 */
@Service
public class OnboardingService {

    static final String HISTORY_SOURCE = "TNG History Import";
    static final int MAX_DRAFT_PAYLOAD_CHARS = 64_000;

    private final ProfileRepository profiles;
    private final PlanRepository plans;
    private final LedgerRepository ledger;
    private final RevisionGuard revisions;
    private final BootstrapService bootstrap;
    private final JsonMapper json;
    private final Clock clock;

    public OnboardingService(ProfileRepository profiles, PlanRepository plans, LedgerRepository ledger,
                             RevisionGuard revisions, BootstrapService bootstrap, JsonMapper json, Clock clock) {
        this.profiles = profiles;
        this.plans = plans;
        this.ledger = ledger;
        this.revisions = revisions;
        this.bootstrap = bootstrap;
        this.json = json;
        this.clock = clock;
    }

    public record DraftRequest(@NotNull @Min(1) @Max(4) Integer resumeStep, JsonNode payload) {
    }

    public record DraftView(int resumeStep, JsonNode payload, String updatedAt) {
    }

    /** One reviewed history row (RC6 HistoricalRecord). Saved as confirmed, history=true: never changes cash. */
    public record HistoryRow(
            @NotBlank @Size(max = 120) String name,
            @NotNull Long amountSen,
            String type,
            @NotBlank String category,
            LocalDate date,
            @Size(max = 500) String note,
            @Size(max = 200) String importFingerprint) {
    }

    /** RC6 FinancialSetup. All amounts integer sen. */
    public record CompleteRequest(
            @NotBlank @Size(max = 80) String name,
            @NotNull Long balanceSen,
            @NotNull Long incomeSen,
            String incomeFrequency,
            @NotNull Long essentialSen,
            @NotNull Long reserveSen,
            @Size(max = 80) String goalName,
            String goalTerm,
            Long goalTargetSen,
            Long goalAllocationSen,
            LocalDate goalDate,
            @Size(max = 500) List<@Valid HistoryRow> history,
            @NotNull Long expectedRevision,
            Long essentialMonthlySen) {

        /** Without the optional monthly essential budget (financial model v2). */
        public CompleteRequest(String name, Long balanceSen, Long incomeSen, String incomeFrequency, Long essentialSen,
                               Long reserveSen, String goalName, String goalTerm, Long goalTargetSen,
                               Long goalAllocationSen, LocalDate goalDate, List<HistoryRow> history,
                               Long expectedRevision) {
            this(name, balanceSen, incomeSen, incomeFrequency, essentialSen, reserveSen, goalName, goalTerm,
                    goalTargetSen, goalAllocationSen, goalDate, history, expectedRevision, null);
        }
    }

    @Transactional(readOnly = true)
    public DraftView draft(UUID userId) {
        return profiles.onboardingDraft(userId).map(this::view).orElse(null);
    }

    @Transactional
    public DraftView saveDraft(UUID userId, DraftRequest req) {
        if (profiles.isOnboarded(userId)) {
            throw new ConflictException("ALREADY_ONBOARDED", "Onboarding is already complete.");
        }
        String payload = req.payload() == null || req.payload().isNull() ? "{}" : json.writeValueAsString(req.payload());
        if (req.payload() != null && !req.payload().isNull() && !req.payload().isObject()) {
            throw new ValidationException(java.util.Map.of("payload", "payload must be a JSON object."));
        }
        if (payload.length() > MAX_DRAFT_PAYLOAD_CHARS) {
            throw new ValidationException(java.util.Map.of("payload", "payload is too large."));
        }
        return view(profiles.saveOnboardingDraft(userId, req.resumeStep(), payload));
    }

    @Transactional
    public ApiResponse<BootstrapService.Snapshot> complete(UUID userId, CompleteRequest req) {
        String frequency = req.incomeFrequency() == null ? "Monthly" : req.incomeFrequency();
        String goalName = req.goalName() == null ? "" : req.goalName().strip();
        long target = req.goalTargetSen() == null ? 0 : req.goalTargetSen();
        long allocation = req.goalAllocationSen() == null ? 0 : req.goalAllocationSen();
        boolean hasGoal = !goalName.isEmpty() && target > 0;   // RC6 FinancialSetup.hasGoal
        String term = req.goalTerm() == null ? "Short-term" : req.goalTerm();
        LocalDate today = LocalDate.now(clock);

        ValidationException.Collector c = new ValidationException.Collector();
        for (var f : List.of(new Object[] {"balanceSen", req.balanceSen()}, new Object[] {"incomeSen", req.incomeSen()},
                new Object[] {"essentialSen", req.essentialSen()}, new Object[] {"reserveSen", req.reserveSen()},
                new Object[] {"goalTargetSen", target}, new Object[] {"goalAllocationSen", allocation})) {
            long v = (Long) f[1];
            c.check(v >= 0 && v <= Vocabulary.MAX_ONBOARDING_SEN, (String) f[0],
                    "Must be between 0 and 99,999,999,999 sen.");
        }
        c.check(req.essentialMonthlySen() == null || (req.essentialMonthlySen() >= 0
                        && req.essentialMonthlySen() <= Vocabulary.MAX_SETTINGS_SEN), "essentialMonthlySen",
                "Must be between 0 and 99,999,999 sen.");
        c.check(Vocabulary.INCOME_FREQUENCIES.contains(frequency), "incomeFrequency",
                "Use one of " + Vocabulary.INCOME_FREQUENCIES + ".");
        if (hasGoal) {
            c.check(Vocabulary.PLAN_TERMS.contains(term), "goalTerm", "Use Short-term or Long-term.");
            c.check(allocation <= target, "goalAllocationSen", "Allocation cannot exceed the goal target.");
        }
        List<HistoryRow> history = req.history() == null ? List.of() : req.history();
        Set<String> fingerprints = new HashSet<>();
        for (int i = 0; i < history.size(); i++) {
            HistoryRow h = history.get(i);
            String p = "history[" + i + "].";
            c.check(h.amountSen() > 0 && h.amountSen() <= Vocabulary.MAX_LEDGER_SEN, p + "amountSen",
                    "Amount must be between 1 and 99,999,999 sen.");
            c.check(h.type() == null || Vocabulary.TYPES.contains(h.type()), p + "type", "Use an RC6 type.");
            c.check(Vocabulary.CATEGORIES.contains(h.category()) && !Vocabulary.UNCATEGORISED.equals(h.category()),
                    p + "category", "Choose a category before saving history.");
            c.check(h.date() == null || !h.date().isAfter(today), p + "date", "Date cannot be in the future.");
            c.check(h.importFingerprint() == null || fingerprints.add(h.importFingerprint()), p + "importFingerprint",
                    "Duplicate row in this import.");
        }
        c.throwIfAny();

        revisions.lockAndCheck(userId, req.expectedRevision());
        if (profiles.isOnboarded(userId)) {
            throw new ConflictException("ALREADY_ONBOARDED", "Onboarding is already complete.");
        }
        profiles.updateName(userId, req.name().strip());
        profiles.completeOnboarding(userId, req.balanceSen(), req.incomeSen(), frequency, req.essentialSen(),
                req.reserveSen(), LocalDate.now(clock).withDayOfMonth(1));
        if (req.essentialMonthlySen() != null) {
            profiles.updateEssentialMonthly(userId, req.essentialMonthlySen());
        }
        if (hasGoal) {
            // RC6 PlanningStore: the onboarding goal becomes a pinned plan with the allocation reserved.
            plans.insert(userId, goalName, term, target, 0, allocation, req.goalDate(), true, 1);
        }
        for (HistoryRow h : history) {
            ledger.insert(userId, LedgerRecord.CONFIRMED,
                    new LedgerRepository.Fields(h.name().strip(), h.amountSen(), h.type() == null ? "Expense" : h.type(),
                            h.category(), h.date(), h.note() == null ? "" : h.note(), null, false),
                    HISTORY_SOURCE, true, h.importFingerprint());
        }
        profiles.deleteOnboardingDraft(userId);
        long revision = revisions.bump(userId);
        return ApiResponse.of(bootstrap.snapshot(userId), revision);
    }

    private DraftView view(OnboardingDraft d) {
        return new DraftView(d.resumeStep(), json.readTree(d.payload()), d.updatedAt().toString());
    }
}
