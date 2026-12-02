package my.unibudget.profile;

import jakarta.validation.Valid;
import my.unibudget.goal.GoalForm;

/** JSON body of {@code POST /api/onboarding}: the profile fields plus an optional {@code goal}. */
public class OnboardingRequest extends ProfileForm {

    @Valid
    private GoalForm goal;

    public GoalForm getGoal() { return goal; }
    public void setGoal(GoalForm goal) { this.goal = goal; }
}
