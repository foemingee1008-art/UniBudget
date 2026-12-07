package my.unibudget.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import my.unibudget.config.FinancialModel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public. Tells the app which financial model is active and which new features work, so it never shows a
 * feature the server is not running (docs/FINANCIAL_MODEL_V2.md §11.6). Reveals no data.
 */
@RestController
@Tag(name = "Health")
public class CapabilitiesController {

    private final FinancialModel model;

    public CapabilitiesController(FinancialModel model) {
        this.model = model;
    }

    /**
     * Each flag is true only when the feature is live. Suggestion matches (subscription phase A) are real values in
     * both fields and v2 mode, so they are independent of the v2 calculation.
     */
    public record Capabilities(boolean fundingSource, boolean essentialBudget, boolean subscriptionSettlement,
                               boolean subscriptionSuggestionMatches) {
    }

    public record CapabilitiesView(String financialModel, Capabilities capabilities, String minimumClientVersion) {
    }

    @GetMapping("/api/v1/capabilities")
    @SecurityRequirements
    @Operation(summary = "Active financial model and supported features",
            description = "financialModel is v1, fields or v2. A capability is true only when it is live.")
    public ApiResponse<CapabilitiesView> capabilities() {
        return ApiResponse.of(view(model));
    }

    public static CapabilitiesView view(FinancialModel model) {
        // fundingSource and essentialBudget go live with rollout step 2, subscriptionSettlement with step 3.
        return new CapabilitiesView(model.name(),
                new Capabilities(false, false, false, model.showsNewFields() && model.phaseA()), null);
    }
}
