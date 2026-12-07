package my.unibudget.account;

import java.util.List;
import java.util.UUID;
import my.unibudget.account.AccountService.UserView;
import my.unibudget.account.ProfileRepository.FinancialProfile;
import my.unibudget.api.ApiResponse;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.ledger.LedgerRepository;
import my.unibudget.ledger.LedgerService;
import my.unibudget.ledger.LedgerService.AdjustmentView;
import my.unibudget.ledger.LedgerService.DraftView;
import my.unibudget.ledger.SummaryService;
import my.unibudget.ledger.SummaryService.Summary;
import my.unibudget.more.PreferenceService;
import my.unibudget.subscriptions.SubscriptionService;
import my.unibudget.plans.PlanService;
import my.unibudget.plans.PlanService.PlanView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * GET /bootstrap (contract v0.1 §03): everything the app needs on start, read from ONE consistent snapshot
 * (REPEATABLE READ) so every part refers to the same revision.
 */
@Service
public class BootstrapService {

    /** Records are returned in full up to this many; beyond it, page with GET /transactions. */
    static final int MAX_RECORDS = 2000;

    private final AccountService accounts;
    private final ProfileRepository profiles;
    private final LedgerRepository ledger;
    private final LedgerService ledgerService;
    private final PlanService plans;
    private final SummaryService summaries;
    private final RevisionGuard revisions;
    private final JsonMapper json;
    private final SubscriptionService subscriptions;
    private final PreferenceService preferences;

    public BootstrapService(AccountService accounts, ProfileRepository profiles, LedgerRepository ledger,
                            LedgerService ledgerService, PlanService plans, SummaryService summaries,
                            RevisionGuard revisions, JsonMapper json, SubscriptionService subscriptions,
                            PreferenceService preferences) {
        this.json = json;
        this.preferences = preferences;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.profiles = profiles;
        this.ledger = ledger;
        this.ledgerService = ledgerService;
        this.plans = plans;
        this.summaries = summaries;
        this.revisions = revisions;
    }

    /**
     * @param recordsTruncated true when more than {@link #MAX_RECORDS} confirmed records exist
     * @param subscriptions    tracked subscriptions, suggestions and estimates (GET /subscriptions)
     * @param preferences      GET /preferences (RC6 defaults if never saved)
     */
    public record Snapshot(UserView user, FinancialProfile financialProfile,
                           OnboardingService.DraftView onboardingDraft, Summary summary,
                           List<LedgerRecord> records, boolean recordsTruncated, List<DraftView> drafts,
                           List<PlanView> plans, List<AdjustmentView> adjustments,
                           SubscriptionService.Overview subscriptions, PreferenceService.Preferences preferences) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<Snapshot> load(UUID userId) {
        return ApiResponse.of(snapshot(userId), revisions.current(userId));
    }

    /** Joins the caller's transaction (onboarding completion returns this snapshot). */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot snapshot(UUID userId) {
        List<LedgerRecord> records = ledger.list(userId,
                new LedgerRepository.Filter(LedgerRecord.CONFIRMED, null, null, null, null, true), 0, MAX_RECORDS + 1);
        boolean truncated = records.size() > MAX_RECORDS;
        OnboardingService.DraftView draft = profiles.onboardingDraft(userId)
                .map(d -> new OnboardingService.DraftView(d.resumeStep(),
                        json.readTree(d.payload()),
                        d.updatedAt().toString()))
                .orElse(null);
        return new Snapshot(
                accounts.view(userId),
                profiles.profile(userId),
                draft,
                summaries.summary(userId),
                ledgerService.withEffects(userId, truncated ? records.subList(0, MAX_RECORDS) : records),
                truncated,
                ledgerService.draftViews(userId),
                plans.views(userId),
                profiles.adjustments(userId, 0, 200),
                subscriptions.overview(userId),
                preferences.view(userId));
    }
}
