package my.unibudget.finance;

import java.util.UUID;
import my.unibudget.goal.GoalRepository;
import my.unibudget.profile.FinancialProfile;
import my.unibudget.profile.ProfileService;
import my.unibudget.transaction.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Loads persisted data and hands it to {@link FinanceCalculator}. Dashboard and What-if both use this. */
@Service
public class SummaryService {

    private final ProfileService profiles;
    private final TransactionRepository transactions;
    private final GoalRepository goals;

    public SummaryService(ProfileService profiles, TransactionRepository transactions, GoalRepository goals) {
        this.profiles = profiles;
        this.transactions = transactions;
        this.goals = goals;
    }

    @Transactional(readOnly = true)
    public FinancialSummary summaryFor(UUID userId) {
        FinancialProfile profile = profiles.get(userId);
        return FinanceCalculator.summarize(
                profile,
                transactions.findOnOrAfter(userId, profile.balanceAsOf()),
                goals.findAll(userId));
    }
}
