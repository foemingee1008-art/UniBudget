package my.unibudget.draft;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.JsonViews.CodeLabel;
import my.unibudget.api.JsonViews.ConfirmResultJson;
import my.unibudget.api.JsonViews.DraftJson;
import my.unibudget.api.JsonViews.ParseResultJson;
import my.unibudget.api.JsonViews.SummaryJson;
import my.unibudget.auth.AppUser;
import my.unibudget.finance.DashboardService;
import my.unibudget.profile.ProfileService;
import my.unibudget.transaction.EntryRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Provisional draft endpoints (for testing until the real frontend arrives). Drafts never affect totals;
 * {@code POST /api/drafts/confirm} is the only way entries reach the ledger.
 */
@RestController
@RequestMapping("/api/drafts")
public class DraftApiController {

    private final DraftService drafts;
    private final ProfileService profiles;
    private final DashboardService dashboard;

    public DraftApiController(DraftService drafts, ProfileService profiles, DashboardService dashboard) {
        this.drafts = drafts;
        this.profiles = profiles;
        this.dashboard = dashboard;
    }

    public record TextBody(@NotBlank @Size(max = 1000) String text) {
    }

    public record IdsBody(@NotEmpty List<UUID> ids) {
    }

    @GetMapping
    public ApiResponse<List<DraftJson>> pending(@AuthenticationPrincipal AppUser user) {
        LocalDate asOf = profiles.requireOnboarded(user.id()).balanceAsOf();
        return ApiResponse.of(drafts.pending(user.id()).stream().map(d -> DraftJson.of(d, asOf)).toList());
    }

    @PostMapping("/text")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ParseResultJson> fromText(@AuthenticationPrincipal AppUser user,
                                                 @Valid @RequestBody TextBody body) {
        LocalDate asOf = profiles.requireOnboarded(user.id()).balanceAsOf();
        DraftService.TextResult r = drafts.addFromText(user.id(), body.text());
        List<DraftJson> created = drafts.pending(user.id()).stream()
                .filter(d -> d.batchId().equals(r.batchId()))
                .map(d -> DraftJson.of(d, asOf))
                .toList();
        return ApiResponse.of(new ParseResultJson(created,
                new CodeLabel(r.source().dbValue(), r.source().label()), r.notes()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<DraftJson> manual(@AuthenticationPrincipal AppUser user,
                                         @Valid @RequestBody EntryRequest body) {
        LocalDate asOf = profiles.requireOnboarded(user.id()).balanceAsOf();
        UUID batchId = drafts.addManual(user.id(), body.toDetails());
        return ApiResponse.of(drafts.pending(user.id()).stream()
                .filter(d -> d.batchId().equals(batchId))
                .map(d -> DraftJson.of(d, asOf))
                .findFirst().orElseThrow());
    }

    @PutMapping("/{id}")
    public ApiResponse<DraftJson> update(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                         @Valid @RequestBody EntryRequest body) {
        LocalDate asOf = profiles.requireOnboarded(user.id()).balanceAsOf();
        drafts.update(user.id(), id, body.toDetails());
        return ApiResponse.of(DraftJson.of(drafts.get(user.id(), id), asOf));
    }

    /** Confirms exactly these drafts. If any is gone (already confirmed), nothing is saved: 400. */
    @PostMapping("/confirm")
    public ApiResponse<ConfirmResultJson> confirm(@AuthenticationPrincipal AppUser user,
                                                  @Valid @RequestBody IdsBody body) {
        profiles.requireOnboarded(user.id());
        int n = drafts.confirm(user.id(), body.ids());
        DashboardService.DashboardView v = dashboard.load(user.id());
        return ApiResponse.of(new ConfirmResultJson(n, SummaryJson.of(v.summary(), v.profile().balanceAsOf())));
    }

    @PostMapping("/discard")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void discard(@AuthenticationPrincipal AppUser user, @Valid @RequestBody IdsBody body) {
        drafts.discard(user.id(), body.ids());
    }
}
