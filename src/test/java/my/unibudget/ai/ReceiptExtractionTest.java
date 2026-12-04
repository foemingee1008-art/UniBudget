package my.unibudget.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import my.unibudget.common.ApiException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Supplement 09 option B receipt flow, using the V01–V05 fixture situations. */
class ReceiptExtractionTest {

    static final LocalDate TODAY = VoiceExtractionTest.TODAY;

    static String answer(Boolean valid, String date, Long subtotal, Long tax, Long discount, Long total,
                         String category, Double confidence) {
        return """
                {"is_valid_transaction_document": %s, "document_type": "receipt", "merchant_name": "Kedai Runcit Ali",
                 "transaction_date": %s, "transaction_time": "13:05", "receipt_reference": "INV-1001",
                 "currency": "MYR", "payment_method": "cash", "subtotal_sen": %s, "tax_sen": %s,
                 "discount_sen": %s, "total_amount_sen": %s,
                 "items": [{"name": "Milo", "amount_sen": 600}, {"name": null, "amount_sen": null}],
                 "suggested_category": %s, "confidence": %s, "manual_review_required": false,
                 "uncertain_fields": [], "limitations": [], "requires_user_confirmation": true}""".formatted(
                valid, VoiceExtractionTest.q(date), subtotal, tax, discount, total, VoiceExtractionTest.q(category),
                confidence);
    }

    static ReceiptExtractionService service(FakeAi ai) {
        return new ReceiptExtractionService(ai, JsonMapper.builder().build(), VoiceExtractionTest.CLOCK);
    }

    static ReceiptExtractionService.ReceiptReview run(String reply) {
        return service(new FakeAi(reply)).extract(new byte[] {1}, "image/jpeg", "Receipt Scan", "req");
    }

    @Test
    void v03ComplexReceiptGivesOneReviewableDraft() {
        var r = run(answer(true, "2026-11-20", 2_600L, 144L, 200L, 2_544L, "Shopping", 0.92));
        assertThat(r.validDocument()).isTrue();
        assertThat(r.batchBlocked()).isFalse();
        assertThat(r.manualReviewRequired()).isFalse();
        assertThat(r.draft().amountSen()).isEqualTo(2_544);
        assertThat(r.draft().name()).isEqualTo("Kedai Runcit Ali");
        assertThat(r.draft().type()).isNull();
        assertThat(r.draft().category()).isEqualTo("Shopping");
        assertThat(r.draft().source()).isEqualTo("Receipt Scan");
        assertThat(r.draft().date()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(r.items()).hasSize(1);                         // the empty template item is dropped
        assertThat(r.requiresUserConfirmation()).isTrue();
    }

    @Test
    void v05NonFinancialDocumentIsRejectedWithoutADraft() {
        var r = run(answer(false, null, null, null, null, null, null, 0.95));
        assertThat(r.validDocument()).isFalse();
        assertThat(r.draft()).isNull();
        assertThat(r.blockReasons()).containsExactly("NOT_A_TRANSACTION_DOCUMENT");
    }

    @Test
    void v01AmbiguousNumericDateNeedsReview() {
        // Printed 02/12/2026 but read as 12 February; 2 December is also a recent past date.
        var r = run(answer(true, "2026-02-12", null, null, null, 1_120L, "Food & Beverage", 0.9));
        assertThat(r.uncertainFields()).contains("transaction_date");
        assertThat(r.manualReviewRequired()).isTrue();
        assertThat(r.batchBlocked()).isFalse();
        assertThat(ExtractionRules.dayMonthAmbiguous(LocalDate.of(2026, 12, 2), TODAY)).isFalse();
    }

    @Test
    void v04MissingTotalStaysNullAndBlocks() {
        var r = run(answer(true, "2026-12-01", null, null, null, null, "Food & Beverage", 0.5));
        assertThat(r.draft().amountSen()).isNull();               // never 0
        assertThat(r.blockReasons()).contains("AMOUNT_UNRESOLVED");
        assertThat(r.manualReviewRequired()).isTrue();
    }

    @Test
    void arithmeticIsCheckedWhenComponentsArePrinted() {
        var r = run(answer(true, "2026-12-01", 2_600L, 144L, null, 2_544L, "Shopping", 0.9));
        assertThat(r.blockReasons()).containsExactly("ARITHMETIC_MISMATCH");
        assertThat(r.uncertainFields()).contains("total_amount_sen");
    }

    @Test
    void unmappedCategoriesFutureDatesAndOtherCurrencies() {
        var r = run(answer(true, "2026-12-30", null, null, null, 1_000L, "Health", 0.9)
                .replace("\"currency\": \"MYR\"", "\"currency\": \"SGD\""));
        assertThat(r.draft().category()).isEqualTo("Uncategorised");
        assertThat(r.draft().date()).isNull();
        assertThat(r.draft().amountSen()).isNull();
        assertThat(r.blockReasons()).contains("UNSUPPORTED_CURRENCY", "AMOUNT_UNRESOLVED");
    }

    @Test
    void malformedOrFailedAnswersMeanManualEntry() {
        for (String bad : new String[] {
                "sorry, I cannot read this",
                answer(true, "2026-12-01", null, null, null, 1_000L, "Shopping", 0.9).replace("\"tax_sen\": null,", ""),
                answer(true, "2026-12-01", null, null, null, 1_000L, "Shopping", 0.9)
                        .replace("\"total_amount_sen\": 1000", "\"total_amount_sen\": 10.5"),
                answer(true, "2026-12-01", null, null, null, 1_000L, "Shopping", 1.7)}) {
            assertThatThrownBy(() -> run(bad)).as(bad).isInstanceOf(ApiException.class)
                    .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("AI_UNAVAILABLE"));
        }
        FakeAi down = new FakeAi(null);
        down.fail = true;
        assertThatThrownBy(() -> service(down).extract(new byte[] {1}, "image/png", "Screenshot Scan", null))
                .isInstanceOf(ApiException.class);
        assertThat(down.imageTypes).containsExactly("image/png");
    }
}
