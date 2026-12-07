package my.unibudget.account;

import java.time.Clock;
import java.time.LocalDate;

import java.util.UUID;
import my.unibudget.account.ProfileRepository.FinancialProfile;
import my.unibudget.api.ApiResponse;
import my.unibudget.common.ConflictException;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.Allocations;
import my.unibudget.ledger.SummaryService;
import my.unibudget.ledger.SummaryService.Summary;
import my.unibudget.ledger.Vocabulary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** GET/PATCH /financial-profile and PATCH /me (contract v0.1 §06, §09). Settings never change cash. */
@Service
public class ProfileService {

    private final ProfileRepository profiles;
    private final RevisionGuard revisions;
    private final SummaryService summaries;
    private final AccountService accounts;
    private final Clock clock;

    public ProfileService(ProfileRepository profiles, RevisionGuard revisions, SummaryService summaries,
                          AccountService accounts, Clock clock) {
        this.profiles = profiles;
        this.revisions = revisions;
        this.summaries = summaries;
        this.accounts = accounts;
        this.clock = clock;
    }

    public record ProfileResult(FinancialProfile profile, Summary summary) {
    }

    @Transactional(readOnly = true)
    public ApiResponse<FinancialProfile> get(UUID userId) {
        return ApiResponse.of(profiles.profile(userId), revisions.current(userId));
    }

    /** Partial update: null fields stay unchanged. Caps 0..99,999,999 sen (RC6 More settings). */
    @Transactional
    public ApiResponse<ProfileResult> update(UUID userId, Long incomeSen, String frequency, Long essentialSen,
                                             Long reserveSen, Long expectedRevision) {
        return update(userId, incomeSen, frequency, essentialSen, reserveSen, null, expectedRevision);
    }

    /** {@code essentialMonthlySen} (financial model v2) is the usual monthly essential budget; null = unchanged. */
    @Transactional
    public ApiResponse<ProfileResult> update(UUID userId, Long incomeSen, String frequency, Long essentialSen,
                                             Long reserveSen, Long essentialMonthlySen, Long expectedRevision) {
        new ValidationException.Collector()
                .check(essentialMonthlySen == null || inRange(essentialMonthlySen), "essentialMonthlySen",
                        "Must be between 0 and 99,999,999 sen.")
                .check(expectedRevision != null, "expectedRevision", "Send the revision your change is based on.")
                .check(incomeSen == null || inRange(incomeSen), "incomeSen", "Must be between 0 and 99,999,999 sen.")
                .check(essentialSen == null || inRange(essentialSen), "essentialSen", "Must be between 0 and 99,999,999 sen.")
                .check(reserveSen == null || inRange(reserveSen), "reserveSen", "Must be between 0 and 99,999,999 sen.")
                .check(frequency == null || Vocabulary.INCOME_FREQUENCIES.contains(frequency), "incomeFrequency",
                        "Use one of " + Vocabulary.INCOME_FREQUENCIES + ".")
                .throwIfAny();
        revisions.lockAndCheck(userId, expectedRevision);
        FinancialProfile p = profiles.profile(userId);
        if (!p.onboardingComplete()) {
            throw new ConflictException("ONBOARDING_REQUIRED", "Finish setting up your financial plan first.");
        }
        profiles.updateSettings(userId,
                incomeSen != null ? incomeSen : p.incomeSen(),
                frequency != null ? frequency : p.incomeFrequency(),
                essentialSen != null ? essentialSen : p.essentialSen(),
                reserveSen != null ? reserveSen : p.reserveSen(),
                LocalDate.now(clock).withDayOfMonth(1));
        if (essentialMonthlySen != null) {
            profiles.updateEssentialMonthly(userId, essentialMonthlySen);
        }
        long revision = revisions.bump(userId);
        return ApiResponse.of(new ProfileResult(profiles.profile(userId), summaries.summary(userId)), revision);
    }

    /**
     * POST /essential-budget/confirm (financial model v2 only, docs/FINANCIAL_MODEL_V2.md §2.3, §11.1). Sets this
     * month's essential budget and says whether it covers the whole month (FULL_PERIOD: spending already recorded
     * this month is subtracted) or only what is still due (REMAINING). Never changes cash.
     */
    @Transactional
    public ApiResponse<ProfileResult> confirmEssentialBudget(UUID userId, LocalDate periodStart, String kind,
                                                             Long periodBudgetSen, Long monthlyBudgetSen,
                                                             Long expectedRevision) {
        if (!summaries.model().v2()) {
            throw new ConflictException("FEATURE_NOT_ACTIVE", "The essential budget is not switched on yet.");
        }
        LocalDate currentStart = LocalDate.now(clock).withDayOfMonth(1);
        new ValidationException.Collector()
                .check(expectedRevision != null, "expectedRevision", "Send the revision your change is based on.")
                .check(periodStart != null && periodStart.equals(currentStart), "periodStart",
                        "Use the first day of the current month (" + currentStart + ").")
                .check(Allocations.FULL_PERIOD.equals(kind) || Allocations.REMAINING.equals(kind), "kind",
                        "Use FULL_PERIOD or REMAINING.")
                .check(periodBudgetSen != null && inRange(periodBudgetSen), "periodBudgetSen",
                        "Must be between 0 and 99,999,999 sen.")
                .check(monthlyBudgetSen == null || inRange(monthlyBudgetSen), "monthlyBudgetSen",
                        "Must be between 0 and 99,999,999 sen.")
                .throwIfAny();
        revisions.lockAndCheck(userId, expectedRevision);
        if (!profiles.profile(userId).onboardingComplete()) {
            throw new ConflictException("ONBOARDING_REQUIRED", "Finish setting up your financial plan first.");
        }
        profiles.confirmEssentialBudget(userId, periodBudgetSen, kind, currentStart, monthlyBudgetSen);
        long revision = revisions.bump(userId);
        return ApiResponse.of(new ProfileResult(profiles.profile(userId), summaries.summary(userId)), revision);
    }

    /** PATCH /me: name only (email changes need a verified flow). Not a financial write. */
    @Transactional
    public AccountService.UserView rename(UUID userId, String name) {
        String n = name == null ? "" : name.strip();
        new ValidationException.Collector()
                .check(!n.isEmpty() && n.length() <= 80, "name", "Name must be 1-80 characters.")
                .throwIfAny();
        profiles.updateName(userId, n);
        return accounts.view(userId);
    }

    private static boolean inRange(long v) {
        return v >= 0 && v <= Vocabulary.MAX_SETTINGS_SEN;
    }
}
