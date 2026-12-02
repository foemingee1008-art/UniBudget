package my.unibudget.transaction;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import my.unibudget.common.Money;
import org.springframework.format.annotation.DateTimeFormat;

/** Form backing manual entry, draft editing and transaction editing. */
public class TransactionForm {

    @NotBlank
    @Size(max = EntryDetails.MAX_NAME_LENGTH)
    private String name;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 12.50")
    private String amount;

    @NotNull
    private Category category = Category.UNCATEGORIZED;

    @NotNull
    private TransactionKind kind = TransactionKind.EXPENSE;

    @NotNull
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate occurredOn;

    private boolean essential;

    /** Call only after bean validation passed. */
    public EntryDetails toDetails() {
        Money m = Money.parse(amount);
        if (!m.isPositive()) {
            throw new my.unibudget.common.DomainException("INVALID_AMOUNT", "Amount must be more than RM0.00.");
        }
        return new EntryDetails(name, m, category, kind, occurredOn, essential);
    }

    public static TransactionForm from(EntryDetails d) {
        TransactionForm f = new TransactionForm();
        f.name = d.name();
        f.amount = d.amount().toInputString();
        f.category = d.category();
        f.kind = d.kind();
        f.occurredOn = d.occurredOn();
        f.essential = d.essential();
        return f;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getAmount() { return amount; }
    public void setAmount(String amount) { this.amount = amount; }
    public Category getCategory() { return category; }
    public void setCategory(Category category) { this.category = category; }
    public TransactionKind getKind() { return kind; }
    public void setKind(TransactionKind kind) { this.kind = kind; }
    public LocalDate getOccurredOn() { return occurredOn; }
    public void setOccurredOn(LocalDate occurredOn) { this.occurredOn = occurredOn; }
    public boolean isEssential() { return essential; }
    public void setEssential(boolean essential) { this.essential = essential; }
}
