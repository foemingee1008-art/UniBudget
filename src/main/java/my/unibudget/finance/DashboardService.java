package my.unibudget.finance;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.common.ConflictException;
import my.unibudget.common.Money;
import my.unibudget.draft.DraftRepository;
import my.unibudget.goal.Goal;
import my.unibudget.goal.GoalRepository;
import my.unibudget.profile.FinancialProfile;
import my.unibudget.profile.ProfileService;
import my.unibudget.transaction.Transaction;
import my.unibudget.transaction.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Everything the home screen needs, read in one transaction so all figures are consistent. Used by both the
 * JSON API and the test-only page, so they always show the same numbers.
 */
@Service
public class DashboardService {

    public static final int RECENT_COUNT = 5;

    private final ProfileService profiles;
    private final TransactionRepository transactions;
    private final GoalRepository goals;
    private final DraftRepository drafts;
    private final Clock clock;

    public DashboardService(ProfileService profiles, TransactionRepository transactions, GoalRepository goals,
                            DraftRepository drafts, Clock clock) {
        this.profiles = profiles;
        this.transactions = transactions;
        this.goals = goals;
        this.drafts = drafts;
        this.clock = clock;
    }

    public record DashboardView(
            FinancialProfile profile,
            FinancialSummary summary,
            List<GoalProgress> goals,
            List<Transaction> recentTransactions,
            int pendingDraftCount) {
    }

    /** @throws ConflictException ONBOARDING_REQUIRED if the user has not finished setup */
    @Transactional(readOnly = true)
    public DashboardView load(UUID userId) {
        FinancialProfile profile = profiles.find(userId)
                .filter(FinancialProfile::onboardingComplete)
                .orElseThrow(() -> new ConflictException("ONBOARDING_REQUIRED", "Finish setting up your plan first."));
        List<Goal> allGoals = goals.findAll(userId);
        FinancialSummary summary = FinanceCalculator.summarize(
                profile, transactions.findOnOrAfter(userId, profile.balanceAsOf()), allGoals);
        LocalDate today = LocalDate.now(clock);
        List<GoalProgress> progress = allGoals.stream()
                .map(g -> new GoalProgress(
                        g,
                        Money.max(Money.ZERO, g.target().minus(g.reserved())),
                        FinanceCalculator.perDayToTarget(g, today).orElse(null),
                        FinanceCalculator.daysLeft(g, today).orElse(null)))
                .toList();
        return new DashboardView(profile, summary, progress,
                transactions.findRecent(userId, RECENT_COUNT), drafts.findPending(userId).size());
    }
}
