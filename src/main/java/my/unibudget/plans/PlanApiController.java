package my.unibudget.plans;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.auth.AppUser;
import my.unibudget.consistency.IdempotencyService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Plans (contract v0.1 §07). Reservations are allocations, not transactions. */
@RestController
@RequestMapping("/api/v1/plans")
@Tag(name = "Plans")
public class PlanApiController {

    private final PlanService plans;
    private final IdempotencyService idempotency;

    public PlanApiController(PlanService plans, IdempotencyService idempotency) {
        this.plans = plans;
        this.idempotency = idempotency;
    }

    public record PriorityRequest(@NotNull String action, @NotNull Long expectedRevision) {
    }

    public record AllocateRequest(@NotNull Long amountSen, @NotNull Long expectedRevision) {
    }

    public record RevisionOnly(@NotNull Long expectedRevision) {
    }

    @GetMapping
    @Operation(summary = "Plans in funding order, with RC6 derived values",
            description = "queueRank (0 = not in queue), status COMPLETED | PAUSED | FUNDING_NEXT | WAITING, allocationLimitSen.")
    public ApiResponse<List<PlanService.PlanView>> list(@AuthenticationPrincipal AppUser user) {
        return plans.list(user.id());
    }

    @PostMapping
    @Operation(summary = "Create a plan", description = "Idempotency-Key + expectedRevision required. Date required.")
    public ResponseEntity<String> create(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @RequestBody PlanService.PlanInput body) {
        return idempotency.execute(user.id(), key, "POST /plans", body,
                () -> new IdempotencyService.Result(HttpStatus.CREATED, plans.create(user.id(), body)));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Edit a plan", description = "prior + reserved must not exceed target.")
    public ApiResponse<PlanService.PlansResult> update(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                       @RequestBody PlanService.PlanInput body) {
        return plans.update(user.id(), id, body);
    }

    @PostMapping("/{id}/priority")
    @Operation(summary = "pin | unpin | makeFirst | pause | resume", description = "Never reallocates funds.")
    public ApiResponse<PlanService.PlansResult> priority(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                         @Valid @RequestBody PriorityRequest body) {
        return plans.priority(user.id(), id, body.action(), body.expectedRevision());
    }

    @PostMapping("/{id}/allocate")
    @Operation(summary = "Reserve flexible funds for the queue leader",
            description = "Idempotency-Key + expectedRevision required. 422 ALLOCATION_LIMIT_EXCEEDED above the limit.")
    public ResponseEntity<String> allocate(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @Valid @RequestBody AllocateRequest body) {
        return idempotency.execute(user.id(), key, "POST /plans/" + id + "/allocate", body,
                () -> new IdempotencyService.Result(HttpStatus.OK,
                        plans.allocate(user.id(), id, body.amountSen(), body.expectedRevision())));
    }

    @PostMapping("/{id}/release")
    @Operation(summary = "Release all reserved funds back to flexible")
    public ApiResponse<PlanService.PlansResult> release(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                        @Valid @RequestBody RevisionOnly body) {
        return plans.release(user.id(), id, body.expectedRevision());
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete a plan (releases its reservation)", description = "?expectedRevision= required.")
    public ApiResponse<PlanService.RemovedResult> delete(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                                         @RequestParam long expectedRevision) {
        return plans.delete(user.id(), id, expectedRevision);
    }
}
