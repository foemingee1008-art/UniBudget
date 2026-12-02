package my.unibudget.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.auth.AppUser;
import my.unibudget.auth.AuthApiController;
import my.unibudget.auth.SessionAuthenticator;
import my.unibudget.auth.SupabaseAuthClient;
import my.unibudget.auth.SupabaseAuthException;
import my.unibudget.common.ConflictException;
import my.unibudget.common.Money;
import my.unibudget.config.SecurityConfig;
import my.unibudget.finance.DashboardApiController;
import my.unibudget.finance.DashboardService;
import my.unibudget.finance.DashboardService.DashboardView;
import my.unibudget.finance.FinanceCalculator;
import my.unibudget.finance.GoalProgress;
import my.unibudget.goal.Goal;
import my.unibudget.goal.GoalStatus;
import my.unibudget.profile.FinancialProfile;
import my.unibudget.profile.OnboardingApiController;
import my.unibudget.profile.OnboardingInterceptor;
import my.unibudget.profile.OnboardingService;
import my.unibudget.profile.ProfileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** HTTP contract of the JSON API: security, CSRF, error envelope and money/date shapes. Services are mocked. */
@WebMvcTest(controllers = {AuthApiController.class, OnboardingApiController.class, DashboardApiController.class})
@Import({SecurityConfig.class, SessionAuthenticator.class, OnboardingInterceptor.class})
class ApiContractTest {

    static final UUID USER_ID = UUID.randomUUID();
    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    @Autowired MockMvc mvc;
    @MockitoBean DashboardService dashboard;
    @MockitoBean OnboardingService onboarding;
    @MockitoBean ProfileService profiles;
    @MockitoBean SupabaseAuthClient supabase;

    static RequestPostProcessor signedIn() {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                new AppUser(USER_ID, "student@example.com"), null, List.of()));
    }

    static DashboardView negativeFlexibleView() {
        FinancialProfile p = new FinancialProfile(USER_ID, "MingEe", true, Money.parse("850"), TODAY,
                Money.parse("6000"), Money.parse("1200"), Money.parse("500"));
        Goal g = new Goal(UUID.randomUUID(), USER_ID, "Trip", Money.parse("1500"), Money.parse("200"),
                TODAY.plusDays(90), GoalStatus.ACTIVE);
        return new DashboardView(p, FinanceCalculator.summarize(p, List.of(), List.of(g)),
                List.of(new GoalProgress(g, Money.parse("1300"), Money.ofSen(1445), 90L)), List.of(), 2);
    }

    @Test
    void signedOutRequestsGet401Json() throws Exception {
        mvc.perform(get("/api/dashboard"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    }

    @Test
    void csrfEndpointIsPublic() throws Exception {
        mvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                // MockMvc's security support swaps in a test token repository, so the header name differs here;
                // the running app returns X-XSRF-TOKEN (checked against the live server).
                .andExpect(jsonPath("$.data.headerName").isNotEmpty())
                .andExpect(jsonPath("$.data.token").isNotEmpty());
    }

    @Test
    void dashboardShapesMoneyAndDates() throws Exception {
        when(dashboard.load(USER_ID)).thenReturn(negativeFlexibleView());
        mvc.perform(get("/api/dashboard").with(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("MingEe"))
                .andExpect(jsonPath("$.data.summary.currentBalance.sen").value(85000))
                .andExpect(jsonPath("$.data.summary.plannedFunds.sen").value(190000))
                .andExpect(jsonPath("$.data.summary.flexibleBalance.sen").value(-105000))
                .andExpect(jsonPath("$.data.summary.flexibleBalance.formatted").value("-RM1,050.00"))
                .andExpect(jsonPath("$.data.summary.flexibleIsNegative").value(true))
                .andExpect(jsonPath("$.data.summary.breakdown.activeGoalReserved.sen").value(20000))
                .andExpect(jsonPath("$.data.summary.balanceAsOf").value("2026-12-01"))
                .andExpect(jsonPath("$.data.goals[0].perDayToTarget.formatted").value("RM14.45"))
                .andExpect(jsonPath("$.data.goals[0].daysLeft").value(90))
                .andExpect(jsonPath("$.data.goals[0].status").value("active"))
                .andExpect(jsonPath("$.data.pendingDraftCount").value(2));
    }

    @Test
    void dashboardBeforeOnboardingIs409() throws Exception {
        when(dashboard.load(USER_ID)).thenThrow(new ConflictException("ONBOARDING_REQUIRED", "Finish setup."));
        mvc.perform(get("/api/dashboard").with(signedIn()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ONBOARDING_REQUIRED"));
    }

    static final String VALID_ONBOARDING = """
            {"displayName":"Darren","currentBalance":"850.00","expectedMonthlyIncome":"1200",
             "essentialBudget":"280","emergencyReserve":"100",
             "goal":{"name":"Langkawi trip","target":"1500","reserved":"200","targetDate":"2027-03-01"}}""";

    @Test
    void postWithoutCsrfIsRejected() throws Exception {
        mvc.perform(post("/api/onboarding").with(signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_ONBOARDING))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verifyNoInteractions(onboarding);
    }

    @Test
    void onboardingSavesProfileAndGoalTogether() throws Exception {
        when(dashboard.load(USER_ID)).thenReturn(negativeFlexibleView());
        mvc.perform(post("/api/onboarding").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_ONBOARDING))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.summary.currentBalance.sen").value(85000));
        verify(onboarding).complete(eq(USER_ID), any(), isNotNull());
    }

    @Test
    void onboardingValidationErrorsNameEachField() throws Exception {
        mvc.perform(post("/api/onboarding").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentBalance":"12.345","expectedMonthlyIncome":"0","essentialBudget":"-5",
                                 "emergencyReserve":"0","goal":{"name":"","target":"abc"}}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.fields.currentBalance").exists())
                .andExpect(jsonPath("$.error.fields.essentialBudget").exists())
                .andExpect(jsonPath("$.error.fields['goal.target']").exists())
                .andExpect(jsonPath("$.error.fields['goal.name']").exists());
        verifyNoInteractions(onboarding);
    }

    @Test
    void onboardingTwiceIs409() throws Exception {
        doThrow(new ConflictException("ALREADY_ONBOARDED", "Already set up."))
                .when(onboarding).complete(any(), any(), any());
        mvc.perform(post("/api/onboarding").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_ONBOARDING))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ALREADY_ONBOARDED"));
    }

    @Test
    void malformedJsonIs400() throws Exception {
        mvc.perform(post("/api/onboarding").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MALFORMED_JSON"));
    }

    @Test
    void wrongPasswordIs401WithFriendlyMessage() throws Exception {
        when(supabase.signIn(any(), any())).thenThrow(new SupabaseAuthException("Incorrect email or password."));
        mvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@b.com\",\"password\":\"wrongpass\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("AUTH_FAILED"))
                .andExpect(jsonPath("$.error.message").value("Incorrect email or password."));
    }

    @Test
    void loginStartsSessionAndReportsOnboarding() throws Exception {
        when(supabase.signIn(any(), any())).thenReturn(new AppUser(USER_ID, "a@b.com"));
        when(profiles.isOnboarded(USER_ID)).thenReturn(true);
        mvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@b.com\",\"password\":\"correct-horse\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.onboarded").value(true))
                .andExpect(jsonPath("$.data.email").value("a@b.com"));
    }
}
