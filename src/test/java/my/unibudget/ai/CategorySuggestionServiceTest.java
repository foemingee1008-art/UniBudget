package my.unibudget.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** ILMU spec §05: local rules first; strict, review-only AI suggestion; Transfer/Income guards. */
class CategorySuggestionServiceTest {

    final JsonMapper json = JsonMapper.builder().build();

    CategorySuggestionService with(FakeAi ai) {
        return new CategorySuggestionService(ai, json);
    }

    @Test
    void localRulesAnswerWithoutCallingAi() {
        FakeAi ai = new FakeAi("{\"category\":\"Shopping\"}");
        var s = with(ai).suggest("Campus cafe", "Expense", "req_1");
        assertThat(s.category()).isEqualTo("Food & Beverage");
        assertThat(s.source()).isEqualTo("rules");
        assertThat(s.requestId()).isEqualTo("req_1");
        assertThat(ai.userContents).isEmpty();
        assertThat(CategorySuggestionService.localCategory("Grab", "Expense")).isEqualTo("Transport");
        assertThat(CategorySuggestionService.localCategory("Spotify Premium", "Expense")).isEqualTo("Subscriptions");
        // two rules match → unresolved locally (RC6 is conservative)
        assertThat(CategorySuggestionService.localCategory("cafe at the cinema", "Expense")).isNull();
    }

    @Test
    void transferIsNeverClassifiedAndIncomeOnlyAllowance() {
        FakeAi ai = new FakeAi("{\"category\":\"Other\"}");
        assertThat(with(ai).suggest("To savings", "Transfer", null).category()).isNull();
        assertThat(with(ai).suggest("PTPTN allowance", "Income", null).category()).isEqualTo("Allowance");
        assertThat(with(ai).suggest("Part-time pay", "Income", null).category()).isNull();
        assertThat(ai.userContents).isEmpty();
    }

    @Test
    void aiSuggestionMustBeAnExactRc6Category() {
        assertThat(with(new FakeAi("{\"category\":\"Daily Essentials\"}")).suggest("99 Speedmart", "Expense", null))
                .extracting(CategorySuggestionService.Suggestion::category, CategorySuggestionService.Suggestion::source)
                .containsExactly("Daily Essentials", "ilmu");
        assertThat(with(new FakeAi("```json\n{\"category\":\"Shopping\"}\n```")).suggest("Uniqlo", "Expense", null).category())
                .isEqualTo("Shopping");
        // not allowed / unresolved / malformed / extra fields → null
        for (String bad : new String[] {"{\"category\":\"Utilities\"}", "{\"category\":\"Uncategorised\"}",
                "{\"category\":null}", "Shopping", "{\"category\":\"Shopping\",\"confidence\":0.9}", "[]"}) {
            assertThat(with(new FakeAi(bad)).suggest("Mystery shop", "Expense", null))
                    .extracting(CategorySuggestionService.Suggestion::category, CategorySuggestionService.Suggestion::source)
                    .containsExactly(null, "none");
        }
    }

    @Test
    void aiFailureLeavesItUnresolved() {
        FakeAi ai = new FakeAi("{}");
        ai.fail = true;
        assertThat(with(ai).suggest("Mystery shop", "Refund", null).source()).isEqualTo("none");
        ai.enabled = false;
        ai.fail = false;
        assertThat(with(ai).suggest("Mystery shop", "Expense", null).category()).isNull();
    }

    @Test
    void descriptionIsSanitizedBeforeLeavingTheServer() {
        FakeAi ai = new FakeAi("{\"category\":null}");
        with(ai).suggest("Transfer ref 1234567890123 \n\t Kedai   Runcit", "Expense", null);
        assertThat(ai.userContents.getFirst()).contains("Transfer ref # Kedai Runcit").doesNotContain("1234567890123");
    }
}
