package my.unibudget.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.config.FinancialModel;
import my.unibudget.config.FinancialModel.Mode;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.subscriptions.SubscriptionService.PossibleMatch;
import my.unibudget.subscriptions.SubscriptionService.SuggestionView;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** FINANCIAL_MODEL flag, capabilities and hidden v2 fields (docs/FINANCIAL_MODEL_V2.md §11.6). */
class FinancialModelFlagTest {

    static String json(Mode mode, Object value) {
        return JsonMapper.builder().addModule(V2FieldsModule.module(FinancialModel.of(mode))).build()
                .writeValueAsString(value);
    }

    static final LedgerRecord RECORD = new LedgerRecord(UUID.randomUUID(), "confirmed", "Lunch", 1_200L, "MYR",
            "Expense", "Food & Beverage", "Manual Entry", LocalDate.of(2026, 12, 3), "", false, false, null,
            null, false, null, Instant.EPOCH, Instant.EPOCH, "ESSENTIAL");

    static final SuggestionView SUGGESTION = new SuggestionView(UUID.randomUUID(), "Google", 890,
            LocalDate.of(2026, 12, 3), null, "CATEGORY",
            List.of(new PossibleMatch(UUID.randomUUID(), "YouTube Premium", 890, LocalDate.of(2026, 12, 7),
                    "SAME_SERVICE_FAMILY_AND_AMOUNT")));

    @Test
    void v1ResponsesKeepTodaysShape() {
        assertThat(json(Mode.V1, RECORD)).doesNotContain("fundingSource").contains("\"hasImportFingerprint\"");
        assertThat(json(Mode.V1, SUGGESTION)).doesNotContain("reason").doesNotContain("possibleMatches")
                .contains("\"existingSubscriptionId\"");
    }

    @Test
    void fieldsAndV2ShowTheNewFields() {
        for (Mode mode : new Mode[] {Mode.FIELDS, Mode.V2}) {
            assertThat(json(mode, RECORD)).contains("\"fundingSource\":\"ESSENTIAL\"");
            assertThat(json(mode, SUGGESTION)).contains("\"reason\":\"CATEGORY\"")
                    .contains("\"matchReason\":\"SAME_SERVICE_FAMILY_AND_AMOUNT\"");
        }
    }

    @Test
    void flagValuesAndSafeFallback() {
        assertThat(new FinancialModel("v2").mode()).isEqualTo(Mode.V2);
        assertThat(new FinancialModel(" Fields ").mode()).isEqualTo(Mode.FIELDS);
        assertThat(new FinancialModel("").mode()).isEqualTo(Mode.V1);
        assertThat(new FinancialModel(null).mode()).isEqualTo(Mode.V1);
        assertThat(new FinancialModel("v3").mode()).isEqualTo(Mode.V1);   // unknown → the safe default
        assertThat(new FinancialModel("v2").name()).isEqualTo("v2");
        assertThat(new FinancialModel("v1", "phase-a").phaseA()).isTrue();
        assertThat(new FinancialModel("v1", null).phaseA()).isFalse();         // default: RC6 detection
        assertThat(new FinancialModel("v1", "yes").phaseA()).isFalse();
    }

    @Test
    void capabilitiesNeverClaimUnbuiltFeatures() {
        var v1 = CapabilitiesController.view(FinancialModel.of(Mode.V1));
        assertThat(v1.financialModel()).isEqualTo("v1");
        assertThat(v1.capabilities()).isEqualTo(new CapabilitiesController.Capabilities(false, false, false, false));
        var fields = CapabilitiesController.view(FinancialModel.of(Mode.FIELDS, true));
        assertThat(fields.capabilities().subscriptionSuggestionMatches()).isTrue();   // phase A values are real
        assertThat(CapabilitiesController.view(FinancialModel.of(Mode.FIELDS)).capabilities()
                .subscriptionSuggestionMatches()).isFalse();                         // phase A switched off
        assertThat(fields.capabilities().essentialBudget()).isFalse();
        var v2 = CapabilitiesController.view(FinancialModel.of(Mode.V2));
        assertThat(v2.capabilities().fundingSource()).isTrue();       // live from rollout step 2
        assertThat(v2.capabilities().essentialBudget()).isTrue();
        assertThat(fields.capabilities().fundingSource()).isFalse();  // fields mode keeps v1 numbers
        assertThat(v2.capabilities().subscriptionSettlement()).isFalse();   // step 3
        assertThat(v2.minimumClientVersion()).isNull();
    }
}
