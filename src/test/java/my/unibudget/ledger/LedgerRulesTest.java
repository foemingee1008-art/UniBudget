package my.unibudget.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** RC6 TransactionLedger rules (valid / same / match / status / cashDelta / netExpense), ported 1:1. */
class LedgerRulesTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    static LedgerRecord rec(String name, Long amount, String type, String category, LocalDate date, boolean history,
                            boolean resolved) {
        return new LedgerRecord(UUID.randomUUID(), "draft", name, amount, "MYR", type, category, "Manual Entry", date,
                "", history, resolved, null, null, false, 1L, Instant.now(), Instant.now());
    }

    static LedgerRecord ok(String name, long amount) {
        return rec(name, amount, "Expense", "Food & Beverage", TODAY, false, false);
    }

    @Test
    void validRequiresNameAmountCategoryTypeAndPastDate() {
        assertThat(LedgerRules.valid(ok("Lunch", 1250), TODAY)).isTrue();
        assertThat(LedgerRules.valid(ok("  ", 1250), TODAY)).isFalse();
        assertThat(LedgerRules.valid(ok("Lunch", 0), TODAY)).isFalse();
        assertThat(LedgerRules.valid(ok("Lunch", 100_000_000), TODAY)).isFalse();
        assertThat(LedgerRules.valid(rec("Lunch", 100L, "Expense", "Uncategorised", TODAY, false, false), TODAY)).isFalse();
        assertThat(LedgerRules.valid(rec("Lunch", 100L, "Gift", "Other", TODAY, false, false), TODAY)).isFalse();
        assertThat(LedgerRules.valid(rec("Lunch", 100L, "Expense", "Other", null, false, false), TODAY)).isFalse();
        assertThat(LedgerRules.valid(rec("Lunch", 100L, "Expense", "Other", TODAY.plusDays(1), false, false), TODAY)).isFalse();
        // history may have no date
        assertThat(LedgerRules.valid(rec("Old", 100L, "Expense", "Other", null, true, false), TODAY)).isTrue();
    }

    @Test
    void sameMatchesTrimmedCaseInsensitiveNameAmountTypeAndDay() {
        LedgerRecord a = ok("Campus Cafe", 850);
        assertThat(LedgerRules.same(a, ok("  campus cafe ", 850))).isTrue();
        assertThat(LedgerRules.same(a, ok("Campus Cafe", 851))).isFalse();
        assertThat(LedgerRules.same(a, rec("Campus Cafe", 850L, "Refund", "Other", TODAY, false, false))).isFalse();
        assertThat(LedgerRules.same(a, rec("Campus Cafe", 850L, "Expense", "Other", TODAY.minusDays(1), false, false))).isFalse();
        assertThat(LedgerRules.same(a, rec("Campus Cafe", 850L, "Expense", "Other", null, false, false))).isFalse();
        assertThat(LedgerRules.same(a, a)).isFalse();   // same id is not a duplicate of itself
    }

    @Test
    void draftOnlyMatchesDraftsThatArrivedBeforeIt() {
        LedgerRecord first = ok("Grab", 1000);
        LedgerRecord second = ok("Grab", 1000);
        List<LedgerRecord> order = List.of(first, second);
        assertThat(LedgerRules.hasMatch(first, List.of(), order)).isFalse();
        assertThat(LedgerRules.hasMatch(second, List.of(), order)).isTrue();
    }

    @Test
    void reviewStatusOrder() {
        LedgerRecord confirmed = ok("Nasi Lemak", 550);
        LedgerRecord dup = ok("Nasi Lemak", 550);
        assertThat(LedgerRules.reviewStatus(dup, TODAY, List.of(confirmed), List.of(dup))).isEqualTo("POSSIBLE_DUPLICATE");
        LedgerRecord resolved = rec("Nasi Lemak", 550L, "Expense", "Food & Beverage", TODAY, false, true);
        assertThat(LedgerRules.reviewStatus(resolved, TODAY, List.of(confirmed), List.of(resolved))).isEqualTo("READY");
        LedgerRecord incomplete = rec("Digital Services", 1290L, "Expense", "Uncategorised", TODAY, false, true);
        assertThat(LedgerRules.reviewStatus(incomplete, TODAY, List.of(), List.of(incomplete))).isEqualTo("NEEDS_REVIEW");
    }

    @Test
    void cashDeltaAndNetExpense() {
        assertThat(ok("x", 1250).cashDelta()).isEqualTo(-1250);
        assertThat(rec("x", 500L, "Refund", "Other", TODAY, false, false).cashDelta()).isEqualTo(500);
        assertThat(rec("x", 500L, "Income", "Allowance", TODAY, false, false).cashDelta()).isEqualTo(500);
        assertThat(rec("x", 1000L, "Transfer", "Other", TODAY, false, false).cashDelta()).isZero();
        assertThat(rec("x", 2000L, "Expense", "Other", TODAY, true, false).cashDelta()).isZero();   // history
        assertThat(rec("x", 500L, "Refund", "Other", TODAY, false, false).netExpense()).isEqualTo(-500);
        assertThat(rec("x", 500L, "Income", "Allowance", TODAY, false, false).netExpense()).isZero();
    }
}
