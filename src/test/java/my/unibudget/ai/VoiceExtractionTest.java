package my.unibudget.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import my.unibudget.common.ApiException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Supplement 09 option B voice flow: strict validation, recomputed totals and the batch-blocking gate. */
class VoiceExtractionTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);
    static final Clock CLOCK = Clock.fixed(TODAY.atTime(12, 0).toInstant(ZoneOffset.ofHours(8)),
            ZoneId.of("Asia/Kuala_Lumpur"));

    static String tx(String merchant, String date, String currency, Object amount, String candidates, String category,
                     boolean review, String uncertain) {
        return """
                {"merchant_name": %s, "description": null, "transaction_date": %s, "currency": %s,
                 "amount_sen": %s, "candidate_amounts_sen": [%s], "category": %s, "payment_method": null,
                 "manual_review_required": %s, "uncertain_fields": [%s]}""".formatted(
                q(merchant), q(date), q(currency), amount, candidates, q(category), review, uncertain);
    }

    static String batch(int count, long total, boolean unresolved, String... txs) {
        return """
                {"transactions": [%s], "transaction_count": %d, "known_total_sen": %d,
                 "has_unresolved_amounts": %s, "requires_user_confirmation": true}""".formatted(
                String.join(",", txs), count, total, unresolved);
    }

    static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    static VoiceExtractionService service(FakeAi ai) {
        return new VoiceExtractionService(ai, JsonMapper.builder().build(), CLOCK);
    }

    @Test
    void cleanBatchBecomesReviewableDraftsWithoutAType() {
        FakeAi ai = new FakeAi(batch(2, 980, false,
                tx("Nasi lemak stall", null, "MYR", 750, "", "Food & Beverage", false, ""),
                tx("Grab", "2026-12-02", null, 230, "", "Transport", false, "")));
        var r = service(ai).extract("Nasi lemak RM7.50 and Grab yesterday RM2.30", "req-1");

        assertThat(r.provider()).isEqualTo("ilmu");
        assertThat(r.batchBlocked()).isFalse();
        assertThat(r.knownTotalSen()).isEqualTo(980);
        assertThat(r.transactionCount()).isEqualTo(2);
        assertThat(r.requiresUserConfirmation()).isTrue();
        assertThat(r.drafts()).extracting(VoiceExtractionService.VoiceDraft::amountSen).containsExactly(750L, 230L);
        assertThat(r.drafts()).allSatisfy(d -> {
            assertThat(d.type()).isNull();                       // the user chooses the type explicitly
            assertThat(d.source()).isEqualTo("Smart Voice Recorder");
        });
        assertThat(r.drafts().get(0).date()).isEqualTo(TODAY);  // RC6: no date said = the day it was recorded
        assertThat(r.drafts().get(1).date()).isEqualTo(LocalDate.of(2026, 12, 2));
        // The server's MYT date goes in the prompt; the transcript travels separately as untrusted data.
        assertThat(ai.systemPrompts.getFirst()).contains("Current date: 2026-12-03").doesNotContain("Nasi lemak");
        assertThat(ai.userContents.getFirst()).contains("Nasi lemak RM7.50");
    }

    @Test
    void i04AmbiguousAmountBlocksTheWholeBatchAndNoCandidateIsChosen() {
        // The benchmark failure: the model picked 1,500 from "15 or 50" and reported a total of 1,900.
        FakeAi ai = new FakeAi(batch(2, 1_900, true,
                tx(null, null, "MYR", 1_500, "1500, 5000", "Food & Beverage", true, "\"amount_sen\""),
                tx(null, null, "MYR", 400, "", "Transport", false, "")));
        var r = service(ai).extract("Dinner RM15 or RM50, I forgot. Bus RM4.", null);

        assertThat(r.batchBlocked()).isTrue();
        assertThat(r.blockReasons()).contains("AMBIGUOUS_AMOUNT", "TOTAL_MISMATCH", "GROUPING_REVIEW");
        var dinner = r.drafts().getFirst();
        assertThat(dinner.amountSen()).isNull();                 // never 1,500, never 0
        assertThat(dinner.candidateAmountsSen()).containsExactly(1_500L, 5_000L);
        assertThat(dinner.manualReviewRequired()).isTrue();
        assertThat(dinner.uncertainFields()).contains("amount_sen");
        assertThat(r.knownTotalSen()).isEqualTo(400);            // recomputed, candidates excluded
        assertThat(r.hasUnresolvedAmounts()).isTrue();
    }

    @Test
    void cleanControlKeepsNullAndBothCandidates() {
        FakeAi ai = new FakeAi(batch(2, 400, true,
                tx(null, null, "MYR", null, "1500, 5000", "Food & Beverage", true, "\"amount_sen\""),
                tx(null, null, "MYR", 400, "", "Transport", false, "")));
        var r = service(ai).extract("Dinner was RM15 or RM50. Bus RM4.", null);
        assertThat(r.drafts().getFirst().amountSen()).isNull();
        assertThat(r.drafts().getFirst().candidateAmountsSen()).containsExactly(1_500L, 5_000L);
        assertThat(r.knownTotalSen()).isEqualTo(400);
        assertThat(r.batchBlocked()).isTrue();
        assertThat(r.blockReasons()).contains("AMBIGUOUS_AMOUNT").doesNotContain("TOTAL_MISMATCH");
    }

    @Test
    void countAndFlagMismatchesAreGroupingErrors() {
        FakeAi ai = new FakeAi(batch(3, 500, false, tx("Cafe", null, "MYR", 500, "", "Food & Beverage", false, "")));
        var r = service(ai).extract("Cafe RM5", null);
        assertThat(r.batchBlocked()).isTrue();
        assertThat(r.blockReasons()).containsExactly("COUNT_MISMATCH");
        assertThat(r.transactionCount()).isEqualTo(1);
    }

    @Test
    void currencyDateAndCategoryRules() {
        FakeAi ai = new FakeAi(batch(3, 1_000, false,
                tx("Steam", null, "USD", 1_000, "", "Entertainment", false, ""),
                tx("Clinic", "2026-12-25", "MYR", 3_000, "", "Health", false, ""),
                tx("Bill", null, "RM", 2_000, "", "Utilities", false, "")));
        var r = service(ai).extract("Steam 10 dollars, clinic RM30 on Christmas, electric bill RM20", null);
        var steam = r.drafts().get(0);
        var clinic = r.drafts().get(1);
        var bill = r.drafts().get(2);
        assertThat(steam.amountSen()).isNull();
        assertThat(steam.uncertainFields()).contains("currency", "amount_sen");
        assertThat(clinic.date()).isNull();                      // future dates never pass
        assertThat(clinic.category()).isEqualTo("Uncategorised"); // Health is not an RC6 category
        assertThat(bill.category()).isEqualTo("Uncategorised");
        assertThat(bill.amountSen()).isEqualTo(2_000);           // "RM" is MYR
        assertThat(r.blockReasons()).contains("UNSUPPORTED_CURRENCY", "DATE_UNRESOLVED", "TOTAL_MISMATCH");
        assertThat(r.knownTotalSen()).isEqualTo(5_000);
    }

    @Test
    void malformedAnswersFallBackToTheRc6LocalParser() {
        List<String> bad = List.of(
                "not json",
                batch(1, 550, false, tx("Nasi", null, "MYR", "550.5", "", "Food & Beverage", false, "")),
                batch(1, 550, false, tx("Nasi", null, "MYR", "\"550\"", "", "Food & Beverage", false, "")),
                batch(1, 550, false, tx("Nasi", null, "MYR", 550, "0", "Food & Beverage", false, "")),
                batch(1, 550, false, tx("Nasi", null, "MYR", 550, "", "Food & Beverage", false, ""))
                        .replace("\"requires_user_confirmation\": true", "\"requires_user_confirmation\": true, \"x\": 1"),
                batch(1, 550, false, tx("Nasi", null, "MYR", 550, "", "Food & Beverage", false, "")
                        .replace("\"payment_method\": null,", "")));
        for (String reply : bad) {
            var r = service(new FakeAi(reply)).extract("Nasi lemak RM5.50", null);
            assertThat(r.provider()).as(reply).isEqualTo("local");
        }
    }

    @Test
    void localParserMatchesRc6SampleTranscript() {
        FakeAi ai = new FakeAi(null);
        ai.fail = true;
        var r = service(ai).extract("Nasi lemak RM5.50, Grab RM10, teh ais RM2.50", null);
        assertThat(r.provider()).isEqualTo("local");
        assertThat(r.drafts()).extracting(VoiceExtractionService.VoiceDraft::name)
                .containsExactly("Nasi lemak", "Grab", "teh ais");
        assertThat(r.drafts()).extracting(VoiceExtractionService.VoiceDraft::amountSen)
                .containsExactly(550L, 1_000L, 250L);
        assertThat(r.drafts()).extracting(VoiceExtractionService.VoiceDraft::category)
                .containsExactly("Food & Beverage", "Transport", "Food & Beverage");
        assertThat(r.batchBlocked()).isFalse();
        assertThat(r.knownTotalSen()).isEqualTo(1_800);

        ai.enabled = false;
        assertThat(service(ai).extract("no amounts here", null).blockReasons()).containsExactly("NO_TRANSACTIONS");
    }

    @Test
    void transcriptionReturnsRawTextOrFallsBackToManualEntry() {
        FakeAi ai = new FakeAi("  Nasi lemak lima ringgit  ");
        var t = service(ai).transcribe(new byte[] {1}, "clip.m4a", "ms", "r");
        assertThat(t.transcript()).isEqualTo("Nasi lemak lima ringgit");
        assertThat(t.provider()).isEqualTo("ilmu");
        assertThat(ai.languages).containsExactly("ms");

        ai.fail = true;
        assertThatThrownBy(() -> service(ai).transcribe(new byte[] {1}, "clip.m4a", null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).status()).isEqualTo(503));
    }

    @Test
    void audioFormatsAreDetectedFromContent() {
        assertThat(AudioFiles.detect("fLaC....".getBytes())).isEqualTo("flac");
        assertThat(AudioFiles.detect("RIFF0000WAVEfmt ".getBytes())).isEqualTo("wav");
        assertThat(AudioFiles.detect("OggS....".getBytes())).isEqualTo("ogg");
        assertThat(AudioFiles.detect(new byte[] {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3})).isEqualTo("webm");
        assertThat(AudioFiles.detect("\0\0\0\u0018ftypM4A ".getBytes())).isEqualTo("m4a");
        assertThat(AudioFiles.detect("ID3.....".getBytes())).isEqualTo("mp3");
        assertThat(AudioFiles.detect("%PDF-1.7".getBytes())).isNull();
        assertThat(AudioFiles.validLanguage("zh")).isTrue();
        assertThat(AudioFiles.validLanguage("fr")).isFalse();
    }
}
