package my.unibudget.profile;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import my.unibudget.common.ConflictException;
import my.unibudget.common.Money;
import my.unibudget.common.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the financial profile. Saving a profile re-bases the balance: the entered balance becomes the
 * opening balance as of today, and only transactions dated today or later adjust it from then on.
 * Earlier transactions stay visible in Activity but are treated as already reflected in that balance,
 * so they are never deducted twice.
 */
@Service
public class ProfileService {

    private final ProfileRepository profiles;
    private final Clock clock;

    public ProfileService(ProfileRepository profiles, Clock clock) {
        this.profiles = profiles;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<FinancialProfile> find(UUID userId) {
        return profiles.find(userId);
    }

    @Transactional(readOnly = true)
    public FinancialProfile get(UUID userId) {
        return profiles.find(userId).orElseThrow(() -> new NotFoundException("Profile"));
    }

    /** @throws ConflictException ONBOARDING_REQUIRED if setup is not finished */
    @Transactional(readOnly = true)
    public FinancialProfile requireOnboarded(UUID userId) {
        return profiles.find(userId)
                .filter(FinancialProfile::onboardingComplete)
                .orElseThrow(() -> new ConflictException("ONBOARDING_REQUIRED", "Finish setting up your plan first."));
    }

    @Transactional(readOnly = true)
    public boolean isOnboarded(UUID userId) {
        return profiles.find(userId).map(FinancialProfile::onboardingComplete).orElse(false);
    }

    /** Saves onboarding or settings input. Call only with a form that passed bean validation. */
    @Transactional
    public FinancialProfile save(UUID userId, ProfileForm form) {
        FinancialProfile profile = new FinancialProfile(
                userId,
                form.getDisplayName() == null ? "" : form.getDisplayName().strip(),
                true,
                Money.parse(form.getCurrentBalance()),
                LocalDate.now(clock),
                Money.parse(form.getExpectedMonthlyIncome()),
                Money.parse(form.getEssentialBudget()),
                Money.parse(form.getEmergencyReserve()));
        profiles.upsert(profile);
        return profile;
    }
}
