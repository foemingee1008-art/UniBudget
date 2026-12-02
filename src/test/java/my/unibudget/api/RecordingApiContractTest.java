package my.unibudget.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import my.unibudget.auth.AppUser;
import my.unibudget.auth.SessionAuthenticator;
import my.unibudget.common.DomainException;
import my.unibudget.common.Money;
import my.unibudget.common.NotFoundException;
import my.unibudget.config.SecurityConfig;
import my.unibudget.draft.DraftApiController;
import my.unibudget.draft.DraftService;
import my.unibudget.draft.TransactionDraft;
import my.unibudget.finance.DashboardService;
import my.unibudget.profile.FinancialProfile;
import my.unibudget.profile.OnboardingInterceptor;
import my.unibudget.profile.ProfileService;
import my.unibudget.transaction.Category;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;
import my.unibudget.transaction.Transaction;
import my.unibudget.transaction.TransactionApiController;
import my.unibudget.transaction.TransactionFilter;
import my.unibudget.transaction.TransactionKind;
import my.unibudget.transaction.TransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** HTTP contract of the drafts and transactions endpoints. Services are mocked. */
@WebMvcTest(controllers = {DraftApiController.class, TransactionApiController.class})
@Import({SecurityConfig.class, SessionAuthenticator.class, OnboardingInterceptor.class})
class RecordingApiContractTest {

    static final UUID USER_ID = UUID.randomUUID();
    static final LocalDate AS_OF = LocalDate.of(2026, 12, 2);

    @Autowired MockMvc mvc;
    @MockitoBean DraftService drafts;
    @MockitoBean TransactionService transactions;
    @MockitoBean ProfileService profiles;
    @MockitoBean DashboardService dashboard;

    static RequestPostProcessor signedIn() {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                new AppUser(USER_ID, "student@example.com"), null, List.of()));
    }

    static EntryDetails lunch(LocalDate on) {
        return new EntryDetails("Lunch", Money.parse("12.50"), Category.FOOD_AND_BEVERAGE, TransactionKind.EXPENSE,
                on, false);
    }

    @BeforeEach
    void onboarded() {
        when(profiles.requireOnboarded(USER_ID)).thenReturn(new FinancialProfile(USER_ID, "Darren", true,
                Money.parse("850"), AS_OF, Money.parse("1200"), Money.parse("280"), Money.parse("100")));
    }

    @Test
    void textCreatesDraftsAndSaysWhichParserRan() throws Exception {
        UUID batch = UUID.randomUUID();
        when(drafts.addFromText(USER_ID, "Lunch RM12.50"))
                .thenReturn(new DraftService.TextResult(batch, EntrySource.TEXT_RULES, List.of()));
        when(drafts.pending(USER_ID)).thenReturn(List.of(
                new TransactionDraft(UUID.randomUUID(), USER_ID, batch, lunch(AS_OF), EntrySource.TEXT_RULES),
                new TransactionDraft(UUID.randomUUID(), USER_ID, UUID.randomUUID(), lunch(AS_OF), EntrySource.MANUAL)));

        mvc.perform(post("/api/drafts/text").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"Lunch RM12.50\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.created.length()").value(1))
                .andExpect(jsonPath("$.data.created[0].amount.sen").value(1250))
                .andExpect(jsonPath("$.data.created[0].category.code").value("food_and_beverage"))
                .andExpect(jsonPath("$.data.created[0].willCountTowardBalance").value(true))
                .andExpect(jsonPath("$.data.parser.code").value("text_rules"));
    }

    @Test
    void draftDatedBeforeBalanceDateIsFlaggedHistoryOnly() throws Exception {
        when(drafts.pending(USER_ID)).thenReturn(List.of(new TransactionDraft(UUID.randomUUID(), USER_ID,
                UUID.randomUUID(), lunch(AS_OF.minusDays(1)), EntrySource.MANUAL)));
        mvc.perform(get("/api/drafts").with(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].willCountTowardBalance").value(false));
    }

    @Test
    void manualDraftValidatesCodesAndAmount() throws Exception {
        mvc.perform(post("/api/drafts").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"X\",\"amount\":\"0\",\"category\":\"food_and_beverage\","
                                + "\"kind\":\"expense\",\"occurredOn\":\"2026-12-02\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_AMOUNT"));
        mvc.perform(post("/api/drafts").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"X\",\"amount\":\"5\",\"category\":\"pets\","
                                + "\"kind\":\"expense\",\"occurredOn\":\"2026-12-02\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_CATEGORY"));
        verifyNoInteractions(drafts);
    }

    @Test
    void confirmingStaleDraftsIs400AndAllOrNothing() throws Exception {
        doThrow(new DomainException("Some drafts were already confirmed or removed. Refresh and try again."))
                .when(drafts).confirm(eq(USER_ID), any());
        mvc.perform(post("/api/drafts/confirm").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[\"" + UUID.randomUUID() + "\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    }

    @Test
    void confirmRequiresIds() throws Exception {
        mvc.perform(post("/api/drafts/confirm").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    void anotherUsersTransactionIs404() throws Exception {
        UUID foreign = UUID.randomUUID();
        when(transactions.get(USER_ID, foreign)).thenThrow(new NotFoundException("Transaction"));
        doThrow(new NotFoundException("Transaction")).when(transactions).delete(USER_ID, foreign);
        mvc.perform(get("/api/transactions/" + foreign).with(signedIn()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        mvc.perform(delete("/api/transactions/" + foreign).with(signedIn()).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void listParsesFiltersAndFlagsHistoryOnly() throws Exception {
        when(transactions.list(USER_ID, new TransactionFilter(Category.FOOD_AND_BEVERAGE, YearMonth.of(2026, 12))))
                .thenReturn(List.of(
                        new Transaction(UUID.randomUUID(), USER_ID, lunch(AS_OF), EntrySource.TEXT_RULES, Instant.now()),
                        new Transaction(UUID.randomUUID(), USER_ID, lunch(AS_OF.minusDays(1)), EntrySource.MANUAL,
                                Instant.now())));
        mvc.perform(get("/api/transactions?category=food_and_beverage&month=2026-12").with(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].countsTowardBalance").value(true))
                .andExpect(jsonPath("$.data[1].countsTowardBalance").value(false))
                .andExpect(jsonPath("$.data[0].balanceSign").value(-1));
        mvc.perform(get("/api/transactions?month=Dec").with(signedIn()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_MONTH"));
    }

    @Test
    void editRequiresCsrfAndValidBody() throws Exception {
        UUID id = UUID.randomUUID();
        String body = "{\"name\":\"Lunch\",\"amount\":\"40.50\",\"category\":\"food_and_beverage\","
                + "\"kind\":\"expense\",\"occurredOn\":\"2026-12-02\"}";
        mvc.perform(put("/api/transactions/" + id).with(signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        when(transactions.get(USER_ID, id)).thenReturn(new Transaction(id, USER_ID,
                new EntryDetails("Lunch", Money.parse("40.50"), Category.FOOD_AND_BEVERAGE, TransactionKind.EXPENSE,
                        AS_OF, false), EntrySource.MANUAL, Instant.now()));
        mvc.perform(put("/api/transactions/" + id).with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.amount.formatted").value("RM40.50"));
        verify(transactions).update(eq(USER_ID), eq(id), any());
    }

    @Test
    void optionsListCodes() throws Exception {
        mvc.perform(get("/api/options").with(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories[0].code").value("food_and_beverage"))
                .andExpect(jsonPath("$.data.kinds[3].code").value("transfer"))
                .andExpect(jsonPath("$.data.kinds[3].balanceSign").value(0));
    }
}
