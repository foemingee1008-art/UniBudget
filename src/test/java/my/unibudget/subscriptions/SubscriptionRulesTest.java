package my.unibudget.subscriptions;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import my.unibudget.subscriptions.SubscriptionRepository.Subscription;
import org.junit.jupiter.api.Test;

/** RC6 planning_store.dart subscription rules (contract §07, schema §06–07). */
class SubscriptionRulesTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    static Subscription sub(String name, long sen, String cycle, LocalDate date, boolean reserve, boolean active) {
        return new Subscription(null, name, sen, cycle, date, true, reserve, active);
    }

    @Test
    void nameKeyTrimsLowercasesAndCollapsesWhitespace() {
        assertThat(SubscriptionRules.nameKey("  Google   One ")).isEqualTo("google one");
        assertThat(SubscriptionRules.nameKey("Google\tONE")).isEqualTo("google one");
    }

    @Test
    void annualAndMonthlyEstimates() {
        assertThat(SubscriptionRules.annualSen("Weekly", 1_000)).isEqualTo(52_000);
        assertThat(SubscriptionRules.annualSen("Monthly", 850)).isEqualTo(10_200);
        assertThat(SubscriptionRules.annualSen("Quarterly", 3_000)).isEqualTo(12_000);
        assertThat(SubscriptionRules.annualSen("Yearly", 9_900)).isEqualTo(9_900);
        assertThat(SubscriptionRules.annualSen("Unknown", 500)).isNull();
        // Unknown and inactive contribute nothing; monthly = round(annual / 12)
        long annual = SubscriptionRules.annualSen(List.of(sub("A", 850, "Monthly", null, false, true),
                sub("B", 9_900, "Yearly", null, false, true), sub("C", 500, "Unknown", null, false, true),
                sub("D", 1_000, "Monthly", null, false, false)));
        assertThat(annual).isEqualTo(20_100);
        assertThat(SubscriptionRules.monthlySen(annual)).isEqualTo(1_675);
        assertThat(SubscriptionRules.monthlySen(9_900)).isEqualTo(825);
        assertThat(SubscriptionRules.monthlySen(18)).isEqualTo(2);   // 1.5 rounds up, as Dart round()
    }

    @Test
    void reserveCountsOnlyActiveReservedRenewalsDueWithin30Days() {
        List<Subscription> subs = List.of(
                sub("Netflix", 5_500, "Monthly", TODAY, true, true),                 // due today: counts
                sub("Spotify", 1_590, "Monthly", TODAY.plusDays(30), true, true),    // day 30: counts
                sub("Canva Pro", 5_000, "Monthly", TODAY.plusDays(31), true, true),  // too far
                sub("iCloud", 450, "Monthly", TODAY.minusDays(1), true, true),       // past
                sub("Gym", 8_000, "Monthly", TODAY.plusDays(5), false, true),        // no reserve
                sub("Old", 2_000, "Monthly", TODAY.plusDays(5), true, false));       // stopped tracking
        assertThat(SubscriptionRules.reserveSen(subs, List.of(), TODAY)).isEqualTo(7_090);
    }

    @Test
    void anExactRecordedPaymentIsNotReservedTwice() {
        Subscription netflix = sub("Netflix", 5_500, "Monthly", TODAY.plusDays(2), true, true);
        var paid = new SubscriptionRules.Payment("  NETFLIX ", 5_500, TODAY.plusDays(2));
        assertThat(SubscriptionRules.reserveSen(List.of(netflix), List.of(paid), TODAY)).isZero();
        // different amount or date: still reserved
        assertThat(SubscriptionRules.reserveSen(List.of(netflix),
                List.of(new SubscriptionRules.Payment("Netflix", 5_000, TODAY.plusDays(2)),
                        new SubscriptionRules.Payment("Netflix", 5_500, TODAY.plusDays(3))), TODAY)).isEqualTo(5_500);
    }

    @Test
    void upcomingRemindersWithinThreeDaysSoonestFirst() {
        Subscription later = sub("Cloud Storage", 1_200, "Monthly", TODAY.plusDays(3), false, true);
        Subscription sooner = sub("Google One", 850, "Monthly", TODAY.plusDays(1), false, true);
        Subscription far = sub("Spotify", 1_590, "Monthly", TODAY.plusDays(4), false, true);
        assertThat(SubscriptionRules.upcoming(List.of(later, far, sooner), TODAY, true)).containsExactly(sooner, later);
        assertThat(SubscriptionRules.upcoming(List.of(later, sooner), TODAY, false)).isEmpty();
    }

    @Test
    void detectionMatchesRc6Keywords() {
        assertThat(SubscriptionRules.potential("Spotify Premium")).isTrue();
        assertThat(SubscriptionRules.potential("Canva  Pro yearly")).isTrue();
        assertThat(SubscriptionRules.potential("Gym membership")).isTrue();
        assertThat(SubscriptionRules.potential("Microsoft 365")).isTrue();
        assertThat(SubscriptionRules.potential("Google Maps parking")).isFalse();
        assertThat(SubscriptionRules.potential("Lunch")).isFalse();
    }
}
