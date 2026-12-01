package my.unibudget.transaction;

import java.time.YearMonth;

/** Activity screen filters. Null means "all". */
public record TransactionFilter(Category category, YearMonth month) {

    public static TransactionFilter none() {
        return new TransactionFilter(null, null);
    }
}
