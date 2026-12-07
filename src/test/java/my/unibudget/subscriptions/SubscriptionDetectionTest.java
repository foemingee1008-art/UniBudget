package my.unibudget.subscriptions;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.subscriptions.SubscriptionRepository.Candidate;
import my.unibudget.subscriptions.SubscriptionRepository.Subscription;
import org.junit.jupiter.api.Test;

/** Subscription detection phase A (docs/FINANCIAL_MODEL_V2.md §6, §11.5): pure rules. */
class SubscriptionDetectionTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    @Test
    void theReportedGooglePaymentIsNowASuggestion() {
        // The RC6 rule needed the exact phrase "Google One"; a confirmed "Google" Subscriptions payment was dropped.
        assertThat(SubscriptionRules.potential("Google")).isFalse();
        assertThat(SubscriptionRules.suggestionReason("Google", "Subscriptions", TODAY, TODAY)).isEqualTo("CATEGORY");
        assertThat(SubscriptionRules.suggestionReason("Google", "Other", TODAY, TODAY)).isEqualTo("NAME");
    }

    @Test
    void newRulesLookBackSixtyDaysButRc6PhrasesStayUnbounded() {
        LocalDate edge = TODAY.minusDays(60);
        LocalDate old = TODAY.minusDays(61);
        assertThat(SubscriptionRules.suggestionReason("Kedai", "Subscriptions", edge, TODAY)).isEqualTo("CATEGORY");
        assertThat(SubscriptionRules.suggestionReason("Kedai", "Subscriptions", old, TODAY)).isNull();
        assertThat(SubscriptionRules.suggestionReason("YouTube Premium", "Entertainment", old, TODAY)).isNull();
        assertThat(SubscriptionRules.suggestionReason("Apple", "Shopping", old, TODAY)).isNull();
        assertThat(SubscriptionRules.suggestionReason("Spotify", "Entertainment", old, TODAY)).isEqualTo("NAME");
        assertThat(SubscriptionRules.suggestionReason("Gym membership", "Other", null, TODAY)).isEqualTo("NAME");
        assertThat(SubscriptionRules.suggestionReason("Nasi lemak", "Food & Beverage", TODAY, TODAY)).isNull();
    }

    @Test
    void withPhaseAOffOnlyTheRc6RuleApplies() {
        assertThat(SubscriptionRules.suggestionReason("Google", "Subscriptions", TODAY, TODAY, false)).isNull();
        assertThat(SubscriptionRules.suggestionReason("YouTube", "Other", TODAY, TODAY, false)).isNull();
        assertThat(SubscriptionRules.suggestionReason("Netflix", "Other", TODAY, TODAY, false)).isEqualTo("NAME");
    }

    @Test
    void aliasFamiliesUseWholeWords() {
        assertThat(SubscriptionRules.family("GOOGLE *YouTube")).isEqualTo("google");
        assertThat(SubscriptionRules.family("YouTube Premium")).isEqualTo("google");
        assertThat(SubscriptionRules.family("Google  One 100GB")).isEqualTo("google");
        assertThat(SubscriptionRules.family("iCloud+")).isEqualTo("apple");
        assertThat(SubscriptionRules.family("Office 365")).isEqualTo("microsoft");
        assertThat(SubscriptionRules.family("ChatGPT Plus")).isEqualTo("openai");
        assertThat(SubscriptionRules.family("Pineapple juice")).isNull();      // "apple" inside another word
        assertThat(SubscriptionRules.family("Previously")).isNull();           // "viu" inside another word
        assertThat(SubscriptionRules.family(null)).isNull();
    }

    static Subscription sub(String name, long sen, boolean active) {
        return new Subscription(UUID.randomUUID(), name, sen, "Monthly", TODAY.plusDays(4), true, true, active);
    }

    static Candidate payment(String name, long sen) {
        return new Candidate(UUID.randomUUID(), name, sen, TODAY, "Subscriptions", "CATEGORY");
    }

    @Test
    void possibleMatchesNeverChooseForTheUser() {
        Subscription youtube = sub("YouTube Premium", 890, true);
        Subscription googleOne = sub("Google One", 890, true);
        Subscription googleOther = sub("Google Play Pass", 1_290, true);
        Subscription spotify = sub("Spotify", 890, true);
        Subscription inactive = sub("YouTube Music", 890, false);
        var matches = SubscriptionService.possibleMatches(payment("Google", 890),
                List.of(youtube, googleOne, googleOther, spotify, inactive));
        // Both Google services with the identical amount are offered; a different amount, another service and an
        // inactive subscription are not.
        assertThat(matches).extracting(SubscriptionService.PossibleMatch::subscriptionId)
                .containsExactly(youtube.id(), googleOne.id());
        assertThat(matches).allSatisfy(m -> assertThat(m.matchReason()).isEqualTo("SAME_SERVICE_FAMILY_AND_AMOUNT"));

        var sameName = SubscriptionService.possibleMatches(payment("  spotify ", 1_590), List.of(spotify));
        assertThat(sameName).singleElement().satisfies(m -> assertThat(m.matchReason()).isEqualTo("SAME_NAME"));
        assertThat(SubscriptionService.possibleMatches(payment("Kedai Runcit", 890), List.of(youtube))).isEmpty();
    }
}
