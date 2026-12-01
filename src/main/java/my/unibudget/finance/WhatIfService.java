package my.unibudget.finance;

import java.util.List;
import java.util.UUID;
import my.unibudget.common.Money;
import my.unibudget.goal.Goal;
import my.unibudget.goal.GoalRepository;
import org.springframework.stereotype.Service;

/**
 * Read-only purchase simulation. This class has no write dependencies at all: it cannot create a
 * transaction or change a goal, by construction.
 */
@Service
public class WhatIfService {

    private final SummaryService summaries;
    private final GoalRepository goals;
    private final ExplanationService explanations;

    public WhatIfService(SummaryService summaries, GoalRepository goals, ExplanationService explanations) {
        this.summaries = summaries;
        this.goals = goals;
        this.explanations = explanations;
    }

    public record Simulation(WhatIfResult result, Explanation explanation) {
    }

    public Simulation simulate(UUID userId, String item, Money price) {
        WhatIfResult result = FinanceCalculator.whatIf(summaries.summaryFor(userId), item.strip(), price);
        List<Goal> active = goals.findAll(userId).stream().filter(Goal::isActive).toList();
        return new Simulation(result, explanations.explain(result, active));
    }
}
