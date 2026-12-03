package my.unibudget.plans;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import my.unibudget.plans.PlanRepository.FinancialPlan;

/**
 * Pure RC6 planning rules, ported 1:1 from {@code PlanningStore} (lib/features/planning/planning_store.dart):
 * saved/remaining/done/percent, the funding queue order, status, pin/makeFirst rank changes and the
 * allocation limit. No I/O; covered by unit tests.
 */
public final class PlanRules {

    private PlanRules() {
    }

    public static final String COMPLETED = "COMPLETED";
    public static final String PAUSED = "PAUSED";
    public static final String FUNDING_NEXT = "FUNDING_NEXT";
    public static final String WAITING = "WAITING";

    private static final LocalDate NO_DATE = LocalDate.of(9999, 1, 1);

    public static long saved(FinancialPlan p) {
        return p.priorSen() + p.reservedSen();
    }

    public static long remaining(FinancialPlan p) {
        return Math.max(0, p.targetSen() - saved(p));
    }

    public static boolean done(FinancialPlan p) {
        return saved(p) >= p.targetSen();
    }

    /** RC6: round(100 × saved / target), clamped to 0..100. */
    public static int percent(FinancialPlan p) {
        if (p.targetSen() <= 0) {
            return 0;
        }
        long pct = Math.round(100.0 * saved(p) / p.targetSen());
        return (int) Math.max(0, Math.min(100, pct));
    }

    /** RC6 compare: active before paused/done; pinned first; pinned by rank; then date (none last); then id. */
    public static final Comparator<FinancialPlan> ORDER = (a, b) -> {
        int state = Integer.compare(a.paused() || done(a) ? 1 : 0, b.paused() || done(b) ? 1 : 0);
        if (state != 0) {
            return state;
        }
        if (a.pinned() != b.pinned()) {
            return a.pinned() ? -1 : 1;
        }
        if (a.pinned() && b.pinned() && a.rank() != b.rank()) {
            return Integer.compare(a.rank(), b.rank());
        }
        int date = (a.date() == null ? NO_DATE : a.date()).compareTo(b.date() == null ? NO_DATE : b.date());
        return date != 0 ? date : a.id().toString().compareTo(b.id().toString());
    };

    /** RC6 queue: plans that are neither paused nor done, in funding order. */
    public static List<FinancialPlan> queue(List<FinancialPlan> plans) {
        return plans.stream().filter(p -> !p.paused() && !done(p)).sorted(ORDER).toList();
    }

    /** 1-based queue position, or 0 when the plan is not in the queue (paused or done). */
    public static int rankOf(FinancialPlan p, List<FinancialPlan> plans) {
        List<FinancialPlan> q = queue(plans);
        for (int i = 0; i < q.size(); i++) {
            if (q.get(i).id().equals(p.id())) {
                return i + 1;
            }
        }
        return 0;
    }

    public static String status(FinancialPlan p, List<FinancialPlan> plans) {
        if (done(p)) {
            return COMPLETED;
        }
        if (p.paused()) {
            return PAUSED;
        }
        return rankOf(p, plans) == 1 ? FUNDING_NEXT : WAITING;
    }

    /** RC6 allocationLimit: only the queue leader, max(0, min(remaining, flexible)). */
    public static long allocationLimit(FinancialPlan p, List<FinancialPlan> plans, long flexibleSen) {
        return rankOf(p, plans) != 1 ? 0 : Math.max(0, Math.min(remaining(p), flexibleSen));
    }

    /** A pin/rank change to apply to one plan. */
    public record PinChange(UUID id, boolean pinned, int rank) {
    }

    /**
     * RC6 {@code pin(p, value)}: unpinning clears the rank. Pinning takes max(rank)+1, unless another plan of the
     * same term is pinned: that one is unpinned and its rank is taken over (one pinned plan per term).
     * Changes are returned in the order to apply them (unpins first).
     */
    public static List<PinChange> pin(FinancialPlan p, boolean value, List<FinancialPlan> plans) {
        List<PinChange> changes = new ArrayList<>();
        if (!value) {
            changes.add(new PinChange(p.id(), false, 0));
            return changes;
        }
        if (p.pinned()) {
            return changes;
        }
        int rank = plans.stream().mapToInt(FinancialPlan::rank).max().orElse(0) + 1;
        for (FinancialPlan x : plans) {
            if (!x.id().equals(p.id()) && x.pinned() && x.term().equals(p.term())) {
                rank = x.rank();
                changes.add(new PinChange(x.id(), false, 0));
            }
        }
        changes.add(new PinChange(p.id(), true, rank));
        return changes;
    }

    /**
     * RC6 {@code makeFirst}: only for a pinned, active plan. It gets rank 1; the other pinned plans follow in their
     * current order with ranks 2, 3, ...
     */
    public static List<PinChange> makeFirst(FinancialPlan p, List<FinancialPlan> plans) {
        List<PinChange> changes = new ArrayList<>();
        if (!p.pinned() || done(p) || p.paused()) {
            return changes;
        }
        List<FinancialPlan> others = plans.stream()
                .filter(x -> !x.id().equals(p.id()) && x.pinned()).sorted(ORDER).toList();
        changes.add(new PinChange(p.id(), true, 1));
        for (int i = 0; i < others.size(); i++) {
            changes.add(new PinChange(others.get(i).id(), true, i + 2));
        }
        return changes;
    }
}
