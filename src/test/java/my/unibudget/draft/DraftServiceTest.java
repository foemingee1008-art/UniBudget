package my.unibudget.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import my.unibudget.common.DomainException;
import my.unibudget.common.Money;
import my.unibudget.transaction.Category;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;
import my.unibudget.transaction.TransactionKind;
import my.unibudget.transaction.TransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/** Confirming is the only way money enters the ledger; it must apply each draft exactly once. */
class DraftServiceTest {

    final DraftRepository drafts = mock(DraftRepository.class);
    final TransactionRepository transactions = mock(TransactionRepository.class);
    final DraftService service = new DraftService(drafts, transactions, mock(DraftParserService.class),
            mock(TransactionTemplate.class));
    final UUID user = UUID.randomUUID();

    TransactionDraft draft(String name, String amount) {
        return new TransactionDraft(UUID.randomUUID(), user, UUID.randomUUID(),
                new EntryDetails(name, Money.parse(amount), Category.FOOD_AND_BEVERAGE, TransactionKind.EXPENSE,
                        LocalDate.of(2026, 12, 2), false),
                EntrySource.TEXT_RULES);
    }

    @Test
    void confirmCopiesEachDraftOnceThenDeletesThem() {
        TransactionDraft a = draft("Lunch", "12.50");
        TransactionDraft b = draft("Grab", "8");
        when(drafts.lockForConfirm(eq(user), anyCollection())).thenReturn(List.of(a, b));

        int n = service.confirm(user, List.of(a.id(), b.id(), a.id()));

        assertThat(n).isEqualTo(2);
        verify(transactions).insert(user, a.details(), EntrySource.TEXT_RULES);
        verify(transactions).insert(user, b.details(), EntrySource.TEXT_RULES);
        verify(transactions, times(2)).insert(any(), any(), any());
        verify(drafts).delete(user, Set.of(a.id(), b.id()));
    }

    @Test
    void alreadyConfirmedOrForeignDraftsAbortWithoutSavingAnything() {
        TransactionDraft a = draft("Lunch", "12.50");
        UUID goneOrOtherUsers = UUID.randomUUID();
        when(drafts.lockForConfirm(eq(user), anyCollection())).thenReturn(List.of(a));

        assertThatThrownBy(() -> service.confirm(user, List.of(a.id(), goneOrOtherUsers)))
                .isInstanceOf(DomainException.class);
        verify(transactions, never()).insert(any(), any(), any());
        verify(drafts, never()).delete(any(), anyCollection());
    }

    @Test
    void confirmingNothingIsRejected() {
        assertThatThrownBy(() -> service.confirm(user, List.of())).isInstanceOf(DomainException.class);
        verify(transactions, never()).insert(any(), any(), any());
    }
}
