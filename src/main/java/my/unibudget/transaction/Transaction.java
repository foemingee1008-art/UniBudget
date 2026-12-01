package my.unibudget.transaction;

import java.time.Instant;
import java.util.UUID;

/** A confirmed transaction. Only these affect balances and reports. */
public record Transaction(UUID id, UUID userId, EntryDetails details, EntrySource source, Instant createdAt) {
}
