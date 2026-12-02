package my.unibudget.finance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import my.unibudget.common.Money;
import my.unibudget.goal.Goal;
import my.unibudget.goal.GoalStatus;
import my.unibudget.profile.FinancialProfile;
import my.unibudget.transaction.Category;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;
import my.unibudget.transaction.Transaction;
import my.unibudget.transaction.TransactionKind;
import org.junit.jupiter.api.Test;

/** The demo story from the product spec, plus the edge rules. */
class FinanceCalculatorTest {

    static final UUID USER = UUID.randomUUID();
    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    // Darren: RM850 available, RM280 essentials left, RM100 reserve, travel goal reserving RM200.
    static final FinancialProfile DARREN = new FinancialProfile(USER, "Darren", true,
            Money.parse("850"), TODAY, Money.parse("1200"), Money.parse("280"), Money.parse("100"));
    static final Goal TRAVEL = goal("Langkawi trip", "200", GoalStatus.ACTIVE);

    @Test
    void onboardingTotals() {
        FinancialSummary s = FinanceCalculator.summarize(DARREN, List.of(), List.of(TRAVEL));
        assertThat(s.plannedFunds()).isEqualTo(Money.parse("580"));
        assertThat(s.flexibleBalance()).isEqualTo(Money.parse("270"));
        assertThat(s.currentBalance()).isEqualTo(Money.parse("850"));
    }

    @Test
    void confirmedExpensesReduceBalanceExactlyOnce() {
        List<Transaction> txs = List.of(
                tx("Lunch", "12.50", TransactionKind.EXPENSE, false, TODAY),
                tx("Dinner", "20", TransactionKind.EXPENSE, false, TODAY),
                tx("Grab", "8", TransactionKind.EXPENSE, false, TODAY));
        FinancialSummary s = FinanceCalculator.summarize(DARREN, txs, List.of(TRAVEL));
        assertThat(s.currentBalance()).isEqualTo(Money.parse("809.50"));
        assertThat(s.flexibleBalance()).isEqualTo(Money.parse("229.50"));
    }

    @Test
    void expectedIncomeIsNeverCash() {
        FinancialSummary s = FinanceCalculator.summarize(DARREN, List.of(), List.of());
        assertThat(s.currentBalance()).isEqualTo(DARREN.openingBalance());
    }

    @Test
    void transfersAndTopUpsDoNotChangeBalance_incomeAndRefundsDo() {
        List<Transaction> txs = List.of(
                tx("To savings", "100", TransactionKind.TRANSFER, false, TODAY),
                tx("TNG reload", "50", TransactionKind.TOP_UP, false, TODAY),
                tx("Part-time pay", "60", TransactionKind.INCOME, false, TODAY),
                tx("Shopee refund", "15", TransactionKind.REFUND, false, TODAY));
        FinancialSummary s = FinanceCalculator.summarize(DARREN, txs, List.of());
        assertThat(s.currentBalance()).isEqualTo(Money.parse("925"));
    }

    @Test
    void essentialExpenseIsNotDoubleCounted() {
        List<Transaction> txs = List.of(tx("Hostel fee", "200", TransactionKind.EXPENSE, true, TODAY));
        FinancialSummary s = FinanceCalculator.summarize(DARREN, txs, List.of(TRAVEL));
        assertThat(s.currentBalance()).isEqualTo(Money.parse("650"));
        assertThat(s.remainingEssential()).isEqualTo(Money.parse("80"));
        // Flexible is unchanged: the rent was already planned for.
        assertThat(s.flexibleBalance()).isEqualTo(Money.parse("270"));
    }

    @Test
    void remainingEssentialNeverGoesBelowZero() {
        List<Transaction> txs = List.of(tx("Rent", "400", TransactionKind.EXPENSE, true, TODAY));
        FinancialSummary s = FinanceCalculator.summarize(DARREN, txs, List.of());
        assertThat(s.remainingEssential()).isEqualTo(Money.ZERO);
        assertThat(s.flexibleBalance()).isEqualTo(Money.parse("350"));
    }

    @Test
    void transactionsBeforeBalanceDateAreAlreadyReflected() {
        List<Transaction> txs = List.of(tx("Old lunch", "30", TransactionKind.EXPENSE, false, TODAY.minusDays(1)));
        FinancialSummary s = FinanceCalculator.summarize(DARREN, txs, List.of());
        assertThat(s.currentBalance()).isEqualTo(Money.parse("850"));
    }

    @Test
    void pausedGoalsDoNotReserveFunds() {
        FinancialSummary s = FinanceCalculator.summarize(DARREN, List.of(),
                List.of(TRAVEL, goal("Laptop", "500", GoalStatus.PAUSED)));
        assertThat(s.activeGoalReserved()).isEqualTo(Money.parse("200"));
    }

    @Test
    void negativeFlexibleBalanceStaysNegative() {
        FinancialSummary s = FinanceCalculator.summarize(DARREN, List.of(), List.of(goal("Big", "900", GoalStatus.ACTIVE)));
        assertThat(s.flexibleBalance()).isEqualTo(Money.parse("850").minus(Money.parse("1280")));
        assertThat(s.flexibleBalance().isNegative()).isTrue();
    }

    @Test
    void whatIfFitsAndDoesNotTouchSummary() {
        FinancialSummary before = afterDemoExpenses();
        WhatIfResult r = FinanceCalculator.whatIf(before, "Concert ticket", Money.parse("180"));
        assertThat(r.flexibleAfter()).isEqualTo(Money.parse("49.50"));
        assertThat(r.fitsFlexible()).isTrue();
        assertThat(r.shortfall()).isEqualTo(Money.ZERO);
        assertThat(r.before()).isEqualTo(before);
        assertThat(afterDemoExpenses()).isEqualTo(before);
    }

    @Test
    void whatIfBeyondFlexibleReportsShortfall() {
        WhatIfResult r = FinanceCalculator.whatIf(afterDemoExpenses(), "Concert ticket", Money.parse("300"));
        assertThat(r.flexibleAfter()).isEqualTo(Money.ofSen(-7050));
        assertThat(r.shortfall()).isEqualTo(Money.parse("70.50"));
    }

    @Test
    void perDayToTargetRoundsUpToTheNextSen() {
        Goal g = new Goal(UUID.randomUUID(), USER, "Trip", Money.parse("1500"), Money.parse("200"),
                TODAY.plusDays(90), GoalStatus.ACTIVE);
        // RM1,300 remaining / 90 days = 1444.44 sen → 1445 sen
        assertThat(FinanceCalculator.perDayToTarget(g, TODAY)).contains(Money.ofSen(1445));
        assertThat(FinanceCalculator.daysLeft(g, TODAY)).contains(90L);
    }

    @Test
    void perDayToTargetEdgeCases() {
        Goal noDate = goal("A", "200", GoalStatus.ACTIVE);
        Goal today = new Goal(UUID.randomUUID(), USER, "B", Money.parse("100"), Money.ZERO, TODAY, GoalStatus.ACTIVE);
        Goal past = new Goal(UUID.randomUUID(), USER, "C", Money.parse("100"), Money.ZERO, TODAY.minusDays(3), GoalStatus.ACTIVE);
        Goal funded = new Goal(UUID.randomUUID(), USER, "D", Money.parse("100"), Money.parse("150"), TODAY.plusDays(10), GoalStatus.ACTIVE);
        assertThat(FinanceCalculator.perDayToTarget(noDate, TODAY)).isEmpty();
        assertThat(FinanceCalculator.daysLeft(noDate, TODAY)).isEmpty();
        assertThat(FinanceCalculator.perDayToTarget(today, TODAY)).isEmpty();
        assertThat(FinanceCalculator.perDayToTarget(past, TODAY)).isEmpty();
        assertThat(FinanceCalculator.daysLeft(past, TODAY)).contains(-3L);
        assertThat(FinanceCalculator.perDayToTarget(funded, TODAY)).contains(Money.ZERO);
    }

    private static FinancialSummary afterDemoExpenses() {
        List<Transaction> txs = new ArrayList<>();
        txs.add(tx("Lunch", "12.50", TransactionKind.EXPENSE, false, TODAY));
        txs.add(tx("Dinner", "20", TransactionKind.EXPENSE, false, TODAY));
        txs.add(tx("Grab", "8", TransactionKind.EXPENSE, false, TODAY));
        return FinanceCalculator.summarize(DARREN, txs, List.of(TRAVEL));
    }

    static Transaction tx(String name, String amount, TransactionKind kind, boolean essential, LocalDate on) {
        return new Transaction(UUID.randomUUID(), USER,
                new EntryDetails(name, Money.parse(amount), Category.UNCATEGORIZED, kind, on, essential),
                EntrySource.MANUAL, Instant.now());
    }

    static Goal goal(String name, String reserved, GoalStatus status) {
        return new Goal(UUID.randomUUID(), USER, name, Money.parse("1500"), Money.parse(reserved), null, status);
    }
}
