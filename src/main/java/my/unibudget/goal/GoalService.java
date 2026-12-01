package my.unibudget.goal;

import java.util.List;
import java.util.UUID;
import my.unibudget.common.DomainException;
import my.unibudget.common.Money;
import my.unibudget.common.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Goal management. Reserving money never creates a transaction; it only changes planned funds. */
@Service
public class GoalService {

    private final GoalRepository goals;

    public GoalService(GoalRepository goals) {
        this.goals = goals;
    }

    @Transactional(readOnly = true)
    public List<Goal> list(UUID userId) {
        return goals.findAll(userId);
    }

    @Transactional(readOnly = true)
    public Goal get(UUID userId, UUID id) {
        return goals.find(userId, id).orElseThrow(() -> new NotFoundException("Goal"));
    }

    @Transactional
    public void create(UUID userId, GoalForm form) {
        Parsed p = parse(form);
        goals.insert(userId, p.name, p.target, p.reserved, form.getTargetDate());
    }

    @Transactional
    public void update(UUID userId, UUID id, GoalForm form) {
        Parsed p = parse(form);
        if (!goals.update(userId, id, p.name, p.target, p.reserved, form.getTargetDate())) {
            throw new NotFoundException("Goal");
        }
    }

    @Transactional
    public void setStatus(UUID userId, UUID id, GoalStatus status) {
        if (!goals.updateStatus(userId, id, status)) {
            throw new NotFoundException("Goal");
        }
    }

    @Transactional
    public void delete(UUID userId, UUID id) {
        if (!goals.delete(userId, id)) {
            throw new NotFoundException("Goal");
        }
    }

    private record Parsed(String name, Money target, Money reserved) {
    }

    private static Parsed parse(GoalForm form) {
        Money target = Money.parse(form.getTarget());
        Money reserved = Money.parse(form.getReserved());
        if (!target.isPositive()) {
            throw new DomainException("A goal target must be more than RM0.00.");
        }
        return new Parsed(form.getName().strip(), target, reserved);
    }
}
