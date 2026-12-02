package my.unibudget.transaction;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import my.unibudget.common.DomainException;
import my.unibudget.common.Money;

/**
 * JSON body for creating/editing a draft or transaction. {@code category} and {@code kind} use the same
 * lowercase codes the API returns (e.g. "food_and_beverage", "expense"); see {@code GET /api/options}.
 */
public class EntryRequest {

    @NotBlank
    @Size(max = EntryDetails.MAX_NAME_LENGTH)
    private String name;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 12.50")
    private String amount;

    @NotBlank
    private String category = "uncategorized";

    @NotBlank
    private String kind = "expense";

    @NotNull
    private LocalDate occurredOn;

    private boolean essential;

    /** Call only after bean validation passed. */
    public EntryDetails toDetails() {
        Category c;
        TransactionKind k;
        try {
            c = Category.fromDb(category);
        } catch (IllegalArgumentException e) {
            throw new DomainException("INVALID_CATEGORY", "Unknown category: " + category);
        }
        try {
            k = TransactionKind.fromDb(kind);
        } catch (IllegalArgumentException e) {
            throw new DomainException("INVALID_KIND", "Unknown type: " + kind);
        }
        Money m = Money.parse(amount);
        if (!m.isPositive()) {
            throw new DomainException("INVALID_AMOUNT", "Amount must be more than RM0.00.");
        }
        return new EntryDetails(name, m, c, k, occurredOn, essential);
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getAmount() { return amount; }
    public void setAmount(String amount) { this.amount = amount; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public LocalDate getOccurredOn() { return occurredOn; }
    public void setOccurredOn(LocalDate occurredOn) { this.occurredOn = occurredOn; }
    public boolean isEssential() { return essential; }
    public void setEssential(boolean essential) { this.essential = essential; }
}
