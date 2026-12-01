package my.unibudget.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void parsesRinggitIntoExactSen() {
        assertThat(Money.parse("12.50").sen()).isEqualTo(1250);
        assertThat(Money.parse("RM 8").sen()).isEqualTo(800);
        assertThat(Money.parse("rm20.5").sen()).isEqualTo(2050);
        assertThat(Money.parse("40.50").sen()).isEqualTo(4050);
        assertThat(Money.parse("0.10").plus(Money.parse("0.20")).sen()).isEqualTo(30);
    }

    @Test
    void rejectsInvalidInput() {
        for (String bad : new String[] {"", "abc", "1.234", "-5", "12,50", "RM", "99999999"}) {
            assertThatThrownBy(() -> Money.parse(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void formatsPositiveAndNegative() {
        assertThat(Money.ofSen(123450).format()).isEqualTo("RM1,234.50");
        assertThat(Money.ofSen(-7050).format()).isEqualTo("-RM70.50");
        assertThat(Money.ofSen(5).format()).isEqualTo("RM0.05");
        assertThat(Money.ofSen(1250).toInputString()).isEqualTo("12.50");
    }
}
