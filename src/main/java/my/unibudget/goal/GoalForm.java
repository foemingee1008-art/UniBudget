package my.unibudget.goal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import my.unibudget.common.Money;
import org.springframework.format.annotation.DateTimeFormat;

/** Create/edit goal form, also used for the optional goal step of onboarding. */
public class GoalForm {

    @NotBlank
    @Size(max = 80)
    private String name;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 1500.00")
    private String target;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 200.00")
    private String reserved = "0.00";

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate targetDate;

    public static GoalForm from(Goal g) {
        GoalForm f = new GoalForm();
        f.name = g.name();
        f.target = g.target().toInputString();
        f.reserved = g.reserved().toInputString();
        f.targetDate = g.targetDate();
        return f;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getTarget() { return target; }
    public void setTarget(String target) { this.target = target; }
    public String getReserved() { return reserved; }
    public void setReserved(String reserved) { this.reserved = reserved; }
    public LocalDate getTargetDate() { return targetDate; }
    public void setTargetDate(LocalDate targetDate) { this.targetDate = targetDate; }
}
