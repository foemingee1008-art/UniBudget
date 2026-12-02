package my.unibudget.transaction;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.JsonViews.CodeLabel;
import my.unibudget.api.JsonViews.KindOption;
import my.unibudget.api.JsonViews.OptionsJson;
import my.unibudget.api.JsonViews.TransactionJson;
import my.unibudget.auth.AppUser;
import my.unibudget.common.DomainException;
import my.unibudget.profile.ProfileService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Provisional Activity endpoints for confirmed transactions. There is deliberately no "create" endpoint:
 * new transactions only come from confirming drafts. Another user's id always yields 404.
 */
@RestController
public class TransactionApiController {

    private final TransactionService transactions;
    private final ProfileService profiles;

    public TransactionApiController(TransactionService transactions, ProfileService profiles) {
        this.transactions = transactions;
        this.profiles = profiles;
    }

    /** Dropdown values for forms. */
    @GetMapping("/api/options")
    public ApiResponse<OptionsJson> options() {
        return ApiResponse.of(new OptionsJson(
                Arrays.stream(Category.values()).map(c -> new CodeLabel(c.dbValue(), c.label())).toList(),
                Arrays.stream(TransactionKind.values())
                        .map(k -> new KindOption(k.dbValue(), k.label(), k.balanceSign())).toList()));
    }

    /** @param month optional "YYYY-MM"; @param category optional category code */
    @GetMapping("/api/transactions")
    public ApiResponse<List<TransactionJson>> list(@AuthenticationPrincipal AppUser user,
                                                   @RequestParam(required = false) String category,
                                                   @RequestParam(required = false) String month) {
        LocalDate asOf = profiles.requireOnboarded(user.id()).balanceAsOf();
        TransactionFilter filter = new TransactionFilter(parseCategory(category), parseMonth(month));
        return ApiResponse.of(transactions.list(user.id(), filter).stream()
                .map(t -> TransactionJson.of(t, asOf)).toList());
    }

    @GetMapping("/api/transactions/{id}")
    public ApiResponse<TransactionJson> get(@AuthenticationPrincipal AppUser user, @PathVariable UUID id) {
        LocalDate asOf = profiles.requireOnboarded(user.id()).balanceAsOf();
        return ApiResponse.of(TransactionJson.of(transactions.get(user.id(), id), asOf));
    }

    @PutMapping("/api/transactions/{id}")
    public ApiResponse<TransactionJson> update(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                                               @Valid @RequestBody EntryRequest body) {
        LocalDate asOf = profiles.requireOnboarded(user.id()).balanceAsOf();
        transactions.update(user.id(), id, body.toDetails());
        return ApiResponse.of(TransactionJson.of(transactions.get(user.id(), id), asOf));
    }

    @DeleteMapping("/api/transactions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal AppUser user, @PathVariable UUID id) {
        transactions.delete(user.id(), id);
    }

    private static Category parseCategory(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        try {
            return Category.fromDb(code);
        } catch (IllegalArgumentException e) {
            throw new DomainException("INVALID_CATEGORY", "Unknown category: " + code);
        }
    }

    private static YearMonth parseMonth(String month) {
        if (month == null || month.isBlank()) {
            return null;
        }
        try {
            return YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new DomainException("INVALID_MONTH", "Use the format YYYY-MM for month.");
        }
    }
}
