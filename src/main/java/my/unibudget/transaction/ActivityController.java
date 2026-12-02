package my.unibudget.transaction;

import jakarta.validation.Valid;
import java.time.YearMonth;
import java.util.UUID;
import my.unibudget.auth.AppUser;
import my.unibudget.profile.ProfileService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Confirmed transactions: list with filters, edit, delete. */
@Controller
public class ActivityController {

    private final TransactionService transactions;
    private final ProfileService profiles;

    public ActivityController(TransactionService transactions, ProfileService profiles) {
        this.transactions = transactions;
        this.profiles = profiles;
    }

    @ModelAttribute
    public void options(@AuthenticationPrincipal AppUser user, Model model) {
        model.addAttribute("balanceAsOf", profiles.requireOnboarded(user.id()).balanceAsOf());
        model.addAttribute("categories", Category.values());
        model.addAttribute("kinds", TransactionKind.values());
    }

    @GetMapping("/activity")
    public String list(@AuthenticationPrincipal AppUser user,
                       @RequestParam(required = false) Category category,
                       @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
                       Model model) {
        model.addAttribute("transactions", transactions.list(user.id(), new TransactionFilter(category, month)));
        model.addAttribute("category", category);
        model.addAttribute("month", month);
        return "activity/list";
    }

    @GetMapping("/activity/{id}/edit")
    public String editForm(@AuthenticationPrincipal AppUser user, @PathVariable UUID id, Model model) {
        model.addAttribute("form", TransactionForm.from(transactions.get(user.id(), id).details()));
        model.addAttribute("transactionId", id);
        return "activity/edit";
    }

    @PostMapping("/activity/{id}")
    public String update(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                         @Valid @ModelAttribute("form") TransactionForm form, BindingResult errors, Model model,
                         RedirectAttributes flash) {
        if (errors.hasErrors()) {
            model.addAttribute("transactionId", id);
            return "activity/edit";
        }
        transactions.update(user.id(), id, form.toDetails());
        flash.addFlashAttribute("notice", "Transaction updated.");
        return "redirect:/activity";
    }

    @PostMapping("/activity/{id}/delete")
    public String delete(@AuthenticationPrincipal AppUser user, @PathVariable UUID id, RedirectAttributes flash) {
        transactions.delete(user.id(), id);
        flash.addFlashAttribute("notice", "Transaction deleted.");
        return "redirect:/activity";
    }
}
