package my.unibudget.account;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import my.unibudget.account.ProfileRepository.FinancialProfile;
import my.unibudget.api.ApiResponse;
import my.unibudget.auth.AppUser;
import my.unibudget.consistency.IdempotencyService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Account bootstrap, onboarding and profile (contract v0.1 §03, §06, §09). */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Account & onboarding")
public class AccountApiController {

    private final BootstrapService bootstrap;
    private final OnboardingService onboarding;
    private final ProfileService profiles;
    private final IdempotencyService idempotency;

    public AccountApiController(BootstrapService bootstrap, OnboardingService onboarding, ProfileService profiles,
                                IdempotencyService idempotency) {
        this.bootstrap = bootstrap;
        this.onboarding = onboarding;
        this.profiles = profiles;
        this.idempotency = idempotency;
    }

    public record RenameRequest(@Size(max = 80) String name) {
    }

    public record ProfilePatch(Long incomeSen, String incomeFrequency, Long essentialSen, Long reserveSen,
                               Long expectedRevision, Long essentialMonthlySen) {
    }

    /** Financial model v2: this month's essential budget and what it covers. */
    public record EssentialConfirm(java.time.LocalDate periodStart, String kind, Long periodBudgetSen,
                                   Long monthlyBudgetSen, Long expectedRevision) {
    }

    @GetMapping("/bootstrap")
    @Operation(summary = "Everything the app needs on start, from one consistent snapshot")
    public ApiResponse<BootstrapService.Snapshot> bootstrap(@AuthenticationPrincipal AppUser user) {
        return bootstrap.load(user.id());
    }

    @PatchMapping("/me")
    @Operation(summary = "Change display name")
    public ApiResponse<AccountService.UserView> rename(@AuthenticationPrincipal AppUser user,
                                                       @Valid @RequestBody RenameRequest body) {
        return ApiResponse.of(profiles.rename(user.id(), body.name()));
    }

    @GetMapping("/onboarding/draft")
    @Operation(summary = "Saved onboarding progress (null if none)")
    public ApiResponse<OnboardingService.DraftView> onboardingDraft(@AuthenticationPrincipal AppUser user) {
        return ApiResponse.of(onboarding.draft(user.id()));
    }

    @PutMapping("/onboarding/draft")
    @Operation(summary = "Save onboarding progress", description = "resumeStep 1-4 plus any JSON object. No ledger effect.")
    public ApiResponse<OnboardingService.DraftView> saveOnboardingDraft(@AuthenticationPrincipal AppUser user,
            @Valid @RequestBody OnboardingService.DraftRequest body) {
        return ApiResponse.of(onboarding.saveDraft(user.id(), body));
    }

    @PostMapping("/onboarding/complete")
    @Operation(summary = "Complete onboarding atomically",
            description = "Requires Idempotency-Key and expectedRevision. Returns the bootstrap snapshot. "
                    + "409 ALREADY_ONBOARDED if already complete.")
    public ResponseEntity<String> complete(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @Valid @RequestBody OnboardingService.CompleteRequest body) {
        return idempotency.execute(user.id(), key, "POST /onboarding/complete", body,
                () -> new IdempotencyService.Result(HttpStatus.OK, onboarding.complete(user.id(), body)));
    }

    @GetMapping("/financial-profile")
    @Operation(summary = "Balance anchor, income and planned settings")
    public ApiResponse<FinancialProfile> profile(@AuthenticationPrincipal AppUser user) {
        return profiles.get(user.id());
    }

    @PatchMapping("/financial-profile")
    @Operation(summary = "Update income, frequency, essentials, reserve", description = "Never changes cash. Needs expectedRevision.")
    public ApiResponse<ProfileService.ProfileResult> updateProfile(@AuthenticationPrincipal AppUser user,
                                                                   @RequestBody ProfilePatch body) {
        return profiles.update(user.id(), body.incomeSen(), body.incomeFrequency(), body.essentialSen(),
                body.reserveSen(), body.essentialMonthlySen(), body.expectedRevision());
    }

    @PostMapping("/essential-budget/confirm")
    @Operation(summary = "Confirm this month's essential budget (financial model v2)",
            description = "Requires Idempotency-Key and expectedRevision. kind FULL_PERIOD (the whole month: spending "
                    + "already recorded is subtracted) or REMAINING (still due from now). periodStart must be the "
                    + "current month. Never changes cash. 409 FEATURE_NOT_ACTIVE unless FINANCIAL_MODEL=v2.")
    public ResponseEntity<String> confirmEssential(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @RequestBody EssentialConfirm body) {
        return idempotency.execute(user.id(), key, "POST /essential-budget/confirm", body,
                () -> new IdempotencyService.Result(HttpStatus.OK, profiles.confirmEssentialBudget(user.id(),
                        body.periodStart(), body.kind(), body.periodBudgetSen(), body.monthlyBudgetSen(),
                        body.expectedRevision())));
    }
}
