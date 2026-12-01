package my.unibudget.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import my.unibudget.ai.AiChatClient;
import my.unibudget.ai.AiUnavailableException;
import my.unibudget.common.Money;
import my.unibudget.transaction.Category;
import my.unibudget.transaction.EntrySource;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The model's output is untrusted: every field is validated and bad items are dropped, not guessed. */
class AiDraftExtractorTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    static AiDraftExtractor withReply(String reply) {
        AiChatClient fake = new AiChatClient() {
            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public String complete(String systemPrompt, String userContent, int maxTokens) {
                return reply;
            }
        };
        return new AiDraftExtractor(fake, JsonMapper.builder().build());
    }

    @Test
    void acceptsValidEntriesAndConvertsAmountsDeterministically() {
        ParseOutcome out = withReply("""
                ```json
                {"entries":[{"name":"Lunch","amount":"12.50","category":"Food & Beverage","kind":"expense","occurred_on":null,"essential":false}]}
                ```""").extract("Lunch RM12.50", TODAY);
        assertThat(out.source()).isEqualTo(EntrySource.TEXT_AI);
        assertThat(out.entries()).hasSize(1);
        assertThat(out.entries().getFirst().amount()).isEqualTo(Money.parse("12.50"));
        assertThat(out.entries().getFirst().category()).isEqualTo(Category.FOOD_AND_BEVERAGE);
        assertThat(out.entries().getFirst().occurredOn()).isEqualTo(TODAY);
    }

    @Test
    void dropsInvalidItemsAndClampsImplausibleData() {
        ParseOutcome out = withReply("""
                {"entries":[
                  {"name":"Bad","amount":"12.345","category":"Food & Beverage","kind":"expense"},
                  {"name":"Negative","amount":"-5","kind":"expense"},
                  {"name":"Future","amount":"8","category":"Made up","kind":"teleport","occurred_on":"2030-01-01"}
                ]}""").extract("x", TODAY);
        assertThat(out.entries()).hasSize(1);
        assertThat(out.entries().getFirst().name()).isEqualTo("Future");
        assertThat(out.entries().getFirst().category()).isEqualTo(Category.UNCATEGORIZED);
        assertThat(out.entries().getFirst().occurredOn()).isEqualTo(TODAY);
        assertThat(out.notes()).hasSize(2);
    }

    @Test
    void nonJsonReplyIsTreatedAsUnavailable() {
        assertThatThrownBy(() -> withReply("Sure! Here are your expenses...").extract("x", TODAY))
                .isInstanceOf(AiUnavailableException.class);
    }
}
