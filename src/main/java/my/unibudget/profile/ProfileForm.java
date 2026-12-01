package my.unibudget.profile;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import my.unibudget.common.Money;

/**
 * Onboarding steps 1-2 and the Settings screen. Amounts are strings so the user's exact input is
 * validated and converted to sen by {@link Money#parse}, never via floating point.
 */
public class ProfileForm {

    @Size(max = 60)
    private String displayName = "";

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 850.00")
    private String currentBalance;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 1200.00")
    private String expectedMonthlyIncome;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 280.00")
    private String essentialBudget;

    @NotBlank
    @Pattern(regexp = Money.INPUT_PATTERN, message = "Enter an amount like 100.00")
    private String emergencyReserve;

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getCurrentBalance() { return currentBalance; }
    public void setCurrentBalance(String currentBalance) { this.currentBalance = currentBalance; }
    public String getExpectedMonthlyIncome() { return expectedMonthlyIncome; }
    public void setExpectedMonthlyIncome(String v) { this.expectedMonthlyIncome = v; }
    public String getEssentialBudget() { return essentialBudget; }
    public void setEssentialBudget(String essentialBudget) { this.essentialBudget = essentialBudget; }
    public String getEmergencyReserve() { return emergencyReserve; }
    public void setEmergencyReserve(String emergencyReserve) { this.emergencyReserve = emergencyReserve; }
}
