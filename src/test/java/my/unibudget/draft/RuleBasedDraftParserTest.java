package my.unibudget.draft;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import my.unibudget.common.Money;
import my.unibudget.transaction.Category;
import my.unibudget.transaction.EntrySource;
import my.unibudget.transaction.TransactionKind;
import org.junit.jupiter.api.Test;

class RuleBasedDraftParserTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    final RuleBasedDraftParser parser = new RuleBasedDraftParser();

    @Test
    void parsesDemoSentenceIntoThreeEntries() {
        ParseOutcome out = parser.parse("Lunch RM12.50, dinner RM20, Grab RM8", TODAY);
        assertThat(out.source()).isEqualTo(EntrySource.TEXT_RULES);
        assertThat(out.entries()).hasSize(3);
        assertThat(out.entries().get(0).name()).isEqualTo("Lunch");
        assertThat(out.entries().get(0).amount()).isEqualTo(Money.parse("12.50"));
        assertThat(out.entries().get(0).category()).isEqualTo(Category.FOOD_AND_BEVERAGE);
        assertThat(out.entries().get(1).amount()).isEqualTo(Money.parse("20"));
        assertThat(out.entries().get(2).category()).isEqualTo(Category.TRANSPORT);
        assertThat(out.entries()).allMatch(e -> e.kind() == TransactionKind.EXPENSE && e.occurredOn().equals(TODAY));
        assertThat(out.notes()).isEmpty();
    }

    @Test
    void handlesTrailingAmountsAndAnd() {
        ParseOutcome out = parser.parse("nasi lemak 6.50 and teh tarik 2.20", TODAY);
        assertThat(out.entries()).extracting(e -> e.amount().sen()).containsExactly(650L, 220L);
    }

    @Test
    void reportsItemsWithoutAmount() {
        ParseOutcome out = parser.parse("coffee, bus RM2", TODAY);
        assertThat(out.entries()).hasSize(1);
        assertThat(out.notes()).anyMatch(n -> n.contains("coffee"));
    }

    @Test
    void recognisesIncomeAndEssentials() {
        ParseOutcome out = parser.parse("allowance RM300; hostel rent RM250", TODAY);
        assertThat(out.entries().get(0).kind()).isEqualTo(TransactionKind.INCOME);
        assertThat(out.entries().get(1).category()).isEqualTo(Category.HOUSING_AND_BILLS);
        assertThat(out.entries().get(1).essential()).isTrue();
    }
}
