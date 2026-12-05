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

    private static String batch(boolean complete, String... rows) {
        return "{\"complete\":" + complete + ",\"transactions\":[" + String.join(",", rows)
                + "],\"limitations\":[]}";
    }

    @Test
    void screenshotThreeTransactionsStayIndependent() {
        String first = answer(true, "2026-12-01", null, null, null, 1250L, "Food & Beverage", 0.9);
        String second = answer(true, "2026-12-01", null, null, null, 800L, "Transport", 0.9)
                .replace("INV-1001", "TEST-1002");
        String third = answer(true, "2026-12-01", null, null, null, 540L, "Shopping", 0.9)
                .replace("INV-1001", "TEST-1003");
        FakeAi ai = new FakeAi(batch(true, first, second, third));
        var result = service(ai).extractScreenshotBatch(new byte[] {1}, "image/png", "batch-test");
        assertThat(result.complete()).isTrue();
        assertThat(result.batchBlocked()).isFalse();
        assertThat(result.transactionCount()).isEqualTo(3);
        assertThat(result.reviews()).extracting(r -> r.draft().amountSen()).containsExactly(1250L, 800L, 540L);
        assertThat(result.reviews()).allSatisfy(r -> {
            assertThat(r.draft().source()).isEqualTo("Screenshot Scan");
            assertThat(r.draft().type()).isNull();
            assertThat(r.requiresUserConfirmation()).isTrue();
        });
        assertThat(ai.imageTypes).containsExactly("image/png");
    }

    @Test
    void screenshotReceiptLineItemsDoNotBecomeTransactions() {
        String receipt = answer(true, "2026-12-01", 2600L, 144L, 200L, 2544L, "Shopping", 0.9);
        var result = service(new FakeAi(batch(true, receipt)))
                .extractScreenshotBatch(new byte[] {1}, "image/jpeg", null);
        assertThat(result.transactionCount()).isEqualTo(1);
        assertThat(result.reviews().getFirst().draft().amountSen()).isEqualTo(2544L);
    }

    @Test
    void incompleteEmptyOrUnsafeScreenshotCannotBeSaved() {
        String valid = answer(true, "2026-12-01", null, null, null, 1250L, "Shopping", 0.9);
        String missing = answer(true, "2026-12-01", null, null, null, null, "Shopping", 0.9)
                .replace("INV-1001", "TEST-1002");
        String foreign = valid.replace("\"currency\": \"MYR\"", "\"currency\": \"SGD\"")
                .replace("INV-1001", "TEST-1003");
        String noCurrency = valid.replace("\"currency\": \"MYR\"", "\"currency\": null");
        for (String response : new String[] {batch(false, valid), batch(true), batch(true, valid, missing),
                batch(true, valid, foreign), batch(true, noCurrency), batch(true, valid, valid)}) {
            assertThat(service(new FakeAi(response)).extractScreenshotBatch(new byte[] {1}, "image/png", null)
                    .batchBlocked()).isTrue();
        }
    }

    @Test
    void screenshotRejectsMalformedOrOversizedBatchInsteadOfTruncating() {
        String row = answer(true, "2026-12-01", null, null, null, 1250L, "Shopping", 0.9);
        String[] tooMany = new String[ReceiptExtractionService.SCREENSHOT_MAX_ROWS + 1];
        java.util.Arrays.fill(tooMany, row);
        for (String response : new String[] {"{}", batch(true, tooMany), batch(true, row.replace(
                "\"total_amount_sen\": 1250", "\"total_amount_sen\": 12.5"))}) {
            assertThatThrownBy(() -> service(new FakeAi(response))
                    .extractScreenshotBatch(new byte[] {1}, "image/png", null)).isInstanceOf(ApiException.class);
        }
    }


    @Test
    void rejectedScreenshotAnswerNamesTheFailedCheckButNoContent() {
        String valid = answer(true, "2026-12-01", null, null, null, 1250L, "Food & Beverage", 0.9);
        String noTax = valid.replace("INV-1001", "TEST-2").replace("\"tax_sen\": null,", "\"secret_note\": \"x\",");
        var service = service(new FakeAi(null));
        assertThatThrownBy(() -> service.validateScreenshotBatch(batch(true, valid, noTax), TODAY, null))
                .isInstanceOf(StrictJson.Malformed.class)
                .hasMessage("transaction 2: answer keys differ from the schema (missing: tax_sen; unexpected: 1)");
        assertThatThrownBy(() -> service.validateScreenshotBatch(
                "{\"complete\":true,\"transactions\":[],\"limitations\":[],\"transaction_count\":0}", TODAY, null))
                .hasMessage("screenshot batch keys differ from the schema (missing: none; unexpected: 1)");
    }

    @Test
    void unknownBooleanStringsAreRejectedAndTheLogNamesTheTypeNotTheValue() {
        // Exact true/false strings are normalized for screenshot rows; unknown strings still fail.
        String quoted = answer(true, "2026-12-01", null, null, null, 1250L, "Food & Beverage", 0.9)
                .replace("\"is_valid_transaction_document\": true", "\"is_valid_transaction_document\": \"yes\"");
        assertThatThrownBy(() -> service(new FakeAi(null)).validateScreenshotBatch(batch(true, quoted), TODAY, null))
                .hasMessage("transaction 1: is_valid_transaction_document is not a boolean (got string)");
        String decimal = answer(true, "2026-12-01", null, null, null, 1250L, "Food & Beverage", 0.9)
                .replace("\"total_amount_sen\": 1250", "\"total_amount_sen\": 12.5");
        assertThatThrownBy(() -> service(new FakeAi(null)).validateScreenshotBatch(batch(true, decimal), TODAY, null))
                .hasMessage("transaction 1: total_amount_sen is not an integer (got decimal)");
    }

    @Test
    void screenshotPromptSpellsOutStrictJsonTypes() {
        String prompt = ReceiptExtractionService.screenshotPrompt(TODAY);
        assertThat(prompt).contains("(\"true\", \"1250\" and \"0.9\" are wrong)", "never \"null\", \"\" or 0",
                "set is_valid_transaction_document and manual_review_required to true or false");
    }
    @Test
    void screenshotQuotedBooleansAreLosslesslyNormalized() {
        String row = answer(true, "2026-12-01", null, null, null, 1250L, "Shopping", 0.9)
                .replace("\"is_valid_transaction_document\": true", "\"is_valid_transaction_document\": \"true\"")
                .replace("\"manual_review_required\": false", "\"manual_review_required\": \"False\"")
                .replace("\"requires_user_confirmation\": true", "\"requires_user_confirmation\": \"true\"");
        var result = service(new FakeAi(batch(true, row)))
                .extractScreenshotBatch(new byte[] {1}, "image/png", null);
        assertThat(result.batchBlocked()).isFalse();
        assertThat(result.reviews().getFirst().draft().amountSen()).isEqualTo(1250L);
        assertThat(result.reviews().getFirst().draft().type()).isNull();
        assertThat(result.requiresUserConfirmation()).isTrue();
    }

    @Test
    void screenshotQuotedFalseCannotBecomeValid() {
        String row = answer(true, "2026-12-01", null, null, null, 1250L, "Shopping", 0.9)
                .replace("\"is_valid_transaction_document\": true", "\"is_valid_transaction_document\": \"false\"");
        var result = service(new FakeAi(batch(true, row)))
                .extractScreenshotBatch(new byte[] {1}, "image/png", null);
        assertThat(result.batchBlocked()).isTrue();
        assertThat(result.reviews().getFirst().draft()).isNull();
    }

    @Test
    void screenshotUnknownBooleanValuesAndQuotedMoneyAreRejected() {
        String row = answer(true, "2026-12-01", null, null, null, 1250L, "Shopping", 0.9);
        for (String invalid : new String[] {"1", "0", "\"yes\"", "\"valid\"", "{}", "[]"}) {
            String bad = row.replace("\"is_valid_transaction_document\": true", "\"is_valid_transaction_document\": " + invalid);
            assertThatThrownBy(() -> service(new FakeAi(batch(true, bad)))
                    .extractScreenshotBatch(new byte[] {1}, "image/png", null))
                    .isInstanceOf(ApiException.class);
        }
        String badMoney = row.replace("\"total_amount_sen\": 1250", "\"total_amount_sen\": \"1250\"");
        assertThatThrownBy(() -> service(new FakeAi(batch(true, badMoney)))
                .extractScreenshotBatch(new byte[] {1}, "image/png", null)).isInstanceOf(ApiException.class);
    }

    @Test
    void screenshotNullValidityIsBlockedAndMissingValidityIsRejected() {
        String row = answer(null, "2026-12-01", null, null, null, 1250L, "Shopping", 0.9);
        var result = service(new FakeAi(batch(true, row)))
                .extractScreenshotBatch(new byte[] {1}, "image/png", null);
        assertThat(result.batchBlocked()).isTrue();
        assertThat(result.reviews().getFirst().draft()).isNull();
        String missing = row.replace("\"is_valid_transaction_document\": null,", "");
        assertThatThrownBy(() -> service(new FakeAi(batch(true, missing)))
                .extractScreenshotBatch(new byte[] {1}, "image/png", null)).isInstanceOf(ApiException.class);
    }

    @Test
    void receiptStillRejectsQuotedBooleanAndPromptIsUnchanged() {
        String row = answer(true, "2026-12-01", null, null, null, 1250L, "Shopping", 0.9)
                .replace("\"is_valid_transaction_document\": true", "\"is_valid_transaction_document\": \"true\"");
        assertThatThrownBy(() -> run(row)).isInstanceOf(ApiException.class);
        assertThat(ReceiptExtractionService.systemPrompt(TODAY)).contains("\"is_valid_transaction_document\": null");
        assertThat(ReceiptExtractionService.screenshotPrompt(TODAY))
                .contains("\"is_valid_transaction_document\": true", "MUST be native JSON booleans");
    }

}
