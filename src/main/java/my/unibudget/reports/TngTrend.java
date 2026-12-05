package my.unibudget.reports;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Imported TNG source only: never added to ledger totals, cash or plans. */
public record TngTrend(Totals totals, List<Week> weekly, LocalDate firstRecordDate, LocalDate lastRecordDate) {
    public record Row(LocalDate date, long signedSen, String kind) {}
    public record Totals(long inflowSen, long outflowSen, long expensesSen, long incomeSen, long cashFlowSen, int count) {}
    public record Week(LocalDate start, LocalDate endExclusive, Totals totals) {}

    static Totals totals(List<Row> rows) {
        long in = 0, out = 0, gross = 0, refund = 0, income = 0;
        for (Row r : rows) {
            long v = r.signedSen();
            if (v > 0) in += v; else out -= v;
            switch (r.kind()) {
                case "Expense" -> gross -= v;
                case "Refund" -> refund += v;
                case "Income" -> income += v;
                default -> { }
            }
        }
        return new Totals(in, out, gross - refund, income, in - out, rows.size());
    }

    public static TngTrend of(List<Row> rows, LocalDate from, LocalDate end) {
        var dated = rows.stream().filter(r -> !r.date().isBefore(from) && r.date().isBefore(end)).toList();
        var weeks = new ArrayList<Week>();
        for (LocalDate start = from; start.isBefore(end); start = start.plusDays(7)) {
            LocalDate a = start;
            LocalDate b = start.plusDays(7).isBefore(end) ? start.plusDays(7) : end;
            weeks.add(new Week(a, b, totals(dated.stream().filter(r -> !r.date().isBefore(a) && r.date().isBefore(b)).toList())));
        }
        return new TngTrend(totals(dated), List.copyOf(weeks),
                dated.stream().map(Row::date).min(LocalDate::compareTo).orElse(null),
                dated.stream().map(Row::date).max(LocalDate::compareTo).orElse(null));
    }
}
