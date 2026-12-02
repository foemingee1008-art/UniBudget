package my.unibudget.profile;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import my.unibudget.common.ConflictException;
import my.unibudget.goal.GoalForm;
import my.unibudget.goal.GoalService;
import org.junit.jupiter.api.Test;

class OnboardingServiceTest {

    final ProfileService profiles = mock(ProfileService.class);
    final GoalService goals = mock(GoalService.class);
    final OnboardingService service = new OnboardingService(profiles, goals);
    final UUID user = UUID.randomUUID();

    @Test
    void savesProfileAndGoal() {
        GoalForm goal = new GoalForm();
        service.complete(user, new ProfileForm(), goal);
        verify(profiles).save(any(), any());
        verify(goals).create(user, goal);
    }

    @Test
    void goalIsOptional() {
        service.complete(user, new ProfileForm(), null);
        verify(profiles).save(any(), any());
        verify(goals, never()).create(any(), any());
    }

    @Test
    void cannotOnboardTwice() {
        when(profiles.isOnboarded(user)).thenReturn(true);
        assertThatThrownBy(() -> service.complete(user, new ProfileForm(), null))
                .isInstanceOf(ConflictException.class);
        verify(profiles, never()).save(any(), any());
    }
}
