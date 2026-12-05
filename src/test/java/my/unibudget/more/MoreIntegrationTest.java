package my.unibudget.more;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import my.unibudget.auth.AppUser;
import my.unibudget.common.ApiException;
import my.unibudget.common.NotFoundException;
import my.unibudget.common.ValidationException;
import my.unibudget.support.TestDatabase;
import my.unibudget.subscriptions.SubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

/** Preferences, profile picture and support tickets (contract §09, RC6 more_logic.dart). */
class MoreIntegrationTest {

    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};
    static final byte[] JPG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16};

    JdbcClient jdbc;
    PreferenceService prefs;
    SupportService support;
    MoreApiController more;

    @BeforeEach
    void wire() {
        jdbc = TestDatabase.jdbc();
        prefs = new PreferenceService(jdbc);
        support = new SupportService(jdbc);
        more = new MoreApiController(prefs, support, jdbc);
    }

    static MockMultipartFile file(String name, byte[] data) {
        return new MockMultipartFile("images", name, "application/octet-stream", data);
    }

    @Test
    void preferencesDefaultToRc6AndValidate() {
        UUID u = TestDatabase.newAccount();
        assertThat(prefs.view(u)).isEqualTo(new PreferenceService.Preferences(
                List.of("Voice", "Scan", "What-if", "Import"), "English", true, false, false));
        var saved = prefs.update(u, new PreferenceService.PreferencesPatch(
                List.of("Copilot", "Manual", "Plans"), "中文", false, null, true)).data();
        assertThat(saved.quickActions()).containsExactly("Copilot", "Manual", "Plans");
        assertThat(prefs.view(u)).isEqualTo(saved);
        // Only the fields sent change.
        assertThat(prefs.update(u, new PreferenceService.PreferencesPatch(null, "Bahasa Melayu", null, null, null))
                .data().quickActions()).containsExactly("Copilot", "Manual", "Plans");
        // The renewal switch feeds subscription reminders.
        assertThat(new SubscriptionRepository(jdbc).renewalReminders(u)).isFalse();

        for (var bad : List.of(
                new PreferenceService.PreferencesPatch(List.of("Voice", "Voice"), null, null, null, null),
                new PreferenceService.PreferencesPatch(List.of("Voice", "Scan", "What-if", "Import", "Manual", "Plans"), null, null, null, null),
                new PreferenceService.PreferencesPatch(List.of("Teleport"), null, null, null, null),
                new PreferenceService.PreferencesPatch(null, "Klingon", null, null, null))) {
            assertThatThrownBy(() -> prefs.update(u, bad)).isInstanceOf(ValidationException.class);
        }
    }

    @Test
    void detectorQuickActionCanBeSavedWithoutChangingDefaultsOrSlotLimit() {
        UUID u = TestDatabase.newAccount();
        var defaults = List.of("Voice", "Scan", "What-if", "Import");
        assertThat(prefs.view(u).quickActions()).isEqualTo(defaults);
        var selected = List.of("Voice", "Scan", "What-if", "Import", "Detector");
        assertThat(prefs.update(u, new PreferenceService.PreferencesPatch(selected, null, null, null, null))
                .data().quickActions()).isEqualTo(selected);
        assertThat(prefs.view(u).quickActions()).isEqualTo(selected);
        assertThat(prefs.view(TestDatabase.newAccount()).quickActions()).isEqualTo(defaults);
        for (var invalid : List.of(List.of("Detector", "Detector"),
                List.of("Voice", "Scan", "What-if", "Import", "Detector", "Inbox"))) {
            assertThatThrownBy(() -> prefs.update(u, new PreferenceService.PreferencesPatch(invalid, null, null, null, null)))
                    .isInstanceOf(ValidationException.class);
        }
        assertThat(prefs.view(u).quickActions()).isEqualTo(selected);
    }

    @Test
    void avatarAcceptsOnlyRealJpgOrPng() {
        UUID u = TestDatabase.newAccount();
        AppUser me = new AppUser(u, "x@test.invalid");
        assertThatThrownBy(() -> more.getAvatar(me)).isInstanceOf(NotFoundException.class);
        var v = more.putAvatar(me, new MockMultipartFile("image", "me.png", "image/png", PNG)).data();
        assertThat(v.contentType()).isEqualTo("image/png");
        assertThat(more.getAvatar(me).getBody()).isEqualTo(PNG);
        more.putAvatar(me, new MockMultipartFile("image", "me.JPEG", "image/jpeg", JPG));
        assertThat(more.getAvatar(me).getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
        // A text file renamed to .png is rejected by content; wrong extension, empty and oversize too.
        for (MultipartFile bad : List.of(new MockMultipartFile("image", "evil.png", "image/png", "<script>".getBytes()),
                new MockMultipartFile("image", "me.gif", "image/gif", PNG),
                new MockMultipartFile("image", "me.png", "image/png", new byte[0]),
                new MockMultipartFile("image", "big.png", "image/png", Arrays.copyOf(PNG, Images.MAX_BYTES + 1)))) {
            assertThatThrownBy(() -> more.putAvatar(me, bad)).isInstanceOf(ValidationException.class);
        }
        // Another user never sees it.
        assertThatThrownBy(() -> more.getAvatar(new AppUser(TestDatabase.newAccount(), "y@test.invalid")))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void ticketsFollowRc6RulesAndStayPrivate() {
        UUID u = TestDatabase.newAccount();
        var t = support.create(u, "Report an issue", " Crash on Reports ", "Tapping weekly bars closes the app.",
                List.of(file("a.png", PNG), file("b.jpg", JPG))).data();
        assertThat(t.ticketId()).matches("UB-\\d{6}");
        assertThat(t.status()).isEqualTo("received");
        assertThat(t.subject()).isEqualTo("Crash on Reports");
        assertThat(t.attachmentCount()).isEqualTo(2);
        support.create(u, "Suggestion", "Dark mode", "Please add it.", List.of());

        var mine = support.list(u, new my.unibudget.api.Page.Request(0, 50)).data();
        assertThat(mine.items()).extracting(SupportService.TicketView::subject).containsExactly("Dark mode", "Crash on Reports");
        assertThat(support.list(TestDatabase.newAccount(), new my.unibudget.api.Page.Request(0, 50)).data().items()).isEmpty();

        assertThatThrownBy(() -> support.create(u, "Complaint", "x", "y", List.of())).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> support.create(u, "Suggestion", "x".repeat(101), "y", List.of())).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> support.create(u, "Suggestion", "x", "y".repeat(1001), List.of())).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> support.create(u, "Suggestion", "x", "y",
                List.of(file("1.png", PNG), file("2.png", PNG), file("3.png", PNG), file("4.png", PNG))))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> support.create(u, "Suggestion", "x", "y", List.of(file("fake.jpg", "hello".getBytes()))))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void ticketsAreRateLimitedPerDay() {
        UUID u = TestDatabase.newAccount();
        for (int i = 0; i < SupportService.MAX_TICKETS_PER_DAY; i++) {
            support.create(u, "Suggestion", "Idea " + i, "Text", List.of());
        }
        assertThatThrownBy(() -> support.create(u, "Suggestion", "One more", "Text", List.of()))
                .isInstanceOf(ApiException.class).hasMessageContaining("many tickets");
    }
}
