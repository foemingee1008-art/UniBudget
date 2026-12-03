package my.unibudget.subscriptions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import my.unibudget.common.ValidationException;
import org.junit.jupiter.api.Test;

/** PATCH /subscriptions/{id}: absent = unchanged, explicit null date = clear, no floats. */
class SubscriptionPatchParsingTest {

    @Test
    void absentFieldsStayUnchangedAndNullDateClears() {
        var p = SubscriptionApiController.patch(Map.of("active", false, "expectedRevision", 7));
        assertThat(p.hasName()).isFalse();
        assertThat(p.hasDate()).isFalse();
        assertThat(p.active()).isFalse();
        assertThat(p.expectedRevision()).isEqualTo(7L);

        Map<String, Object> clear = new HashMap<>();
        clear.put("date", null);
        clear.put("expectedRevision", 7);
        var c = SubscriptionApiController.patch(clear);
        assertThat(c.hasDate()).isTrue();
        assertThat(c.date()).isNull();

        var d = SubscriptionApiController.patch(Map.of("date", "2026-12-31", "amountSen", 1_590L, "expectedRevision", 7));
        assertThat(d.date()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(d.amountSen()).isEqualTo(1_590L);
    }

    @Test
    void rejectsFloatsBadDatesAndWrongTypes() {
        assertThatThrownBy(() -> SubscriptionApiController.patch(Map.of("amountSen", 15.9)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> SubscriptionApiController.patch(Map.of("date", "31/12/2026")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> SubscriptionApiController.patch(Map.of("active", "no")))
                .isInstanceOf(ValidationException.class);
    }
}
