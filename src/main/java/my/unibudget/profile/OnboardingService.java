package my.unibudget.profile;

import java.util.UUID;
import my.unibudget.common.ConflictException;
import my.unibudget.goal.GoalForm;
import my.unibudget.goal.GoalService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Completes first-run setup: the financial profile and an optional first goal are saved in one database
 * transaction, so a failure leaves neither behind. Later changes go through Settings and Goals instead.
 */
@Service
public class OnboardingService {

    private final ProfileService profiles;
    private final GoalService goals;

    public OnboardingService(ProfileService profiles, GoalService goals) {
        this.profiles = profiles;
        this.goals = goals;
    }

    /**
     * @param firstGoal validated goal form, or {@code null} to skip the goal step
     * @throws ConflictException if the user has already completed onboarding
     */
    @Transactional
    public FinancialProfile complete(UUID userId, ProfileForm profile, GoalForm firstGoal) {
        if (profiles.isOnboarded(userId)) {
            throw new ConflictException("ALREADY_ONBOARDED",
                    "You have already set up your plan. Use Settings to change it.");
        }
        FinancialProfile saved = profiles.save(userId, profile);
        if (firstGoal != null) {
            goals.create(userId, firstGoal);
        }
        return saved;
    }
}
