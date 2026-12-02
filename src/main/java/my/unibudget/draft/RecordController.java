package my.unibudget.draft;

import jakarta.validation.Valid;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.auth.AppUser;
import my.unibudget.profile.ProfileService;
import my.unibudget.transaction.Category;
import my.unibudget.transaction.TransactionForm;
import my.unibudget.transaction.TransactionKind;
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

/**
 * Record screen: manual entry and free text both create drafts; the review list below lets the student
 * edit, discard or confirm them. Nothing on this screen changes balances until "Confirm".
 */
@Controller
public class RecordController {

    private final DraftService drafts;
    private final Clock clock;
    private final ProfileService profiles;

    public RecordController(DraftService drafts, Clock clock, ProfileService profiles) {
        this.drafts = drafts;
        this.clock = clock;
        this.profiles = profiles;
    }

    @ModelAttribute
    public void options(@AuthenticationPrincipal AppUser user, Model model) {
        model.addAttribute("balanceAsOf", profiles.requireOnboarded(user.id()).balanceAsOf());
        model.addAttribute("categories", Category.values());
        model.addAttribute("kinds", TransactionKind.values());
    }

    @GetMapping("/record")
    public String page(@AuthenticationPrincipal AppUser user, Model model) {
        if (!model.containsAttribute("form")) {
            TransactionForm form = new TransactionForm();
            form.setOccurredOn(LocalDate.now(clock));
            model.addAttribute("form", form);
        }
        model.addAttribute("drafts", drafts.pending(user.id()));
        return "record";
    }

    @PostMapping("/record/manual")
    public String addManual(@AuthenticationPrincipal AppUser user, @Valid @ModelAttribute("form") TransactionForm form,
                            BindingResult errors, Model model) {
        if (errors.hasErrors()) {
            model.addAttribute("drafts", drafts.pending(user.id()));
            return "record";
        }
        drafts.addManual(user.id(), form.toDetails());
        return "redirect:/record";
    }

    @PostMapping("/record/text")
    public String addFromText(@AuthenticationPrincipal AppUser user, @RequestParam String text,
                              RedirectAttributes flash) {
        flash.addFlashAttribute("notes", drafts.addFromText(user.id(), text).notes());
        return "redirect:/record";
    }

    @GetMapping("/record/drafts/{id}/edit")
    public String editDraft(@AuthenticationPrincipal AppUser user, @PathVariable UUID id, Model model) {
        model.addAttribute("form", TransactionForm.from(drafts.get(user.id(), id).details()));
        model.addAttribute("draftId", id);
        return "draft-edit";
    }

    @PostMapping("/record/drafts/{id}")
    public String updateDraft(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                              @Valid @ModelAttribute("form") TransactionForm form, BindingResult errors, Model model) {
        if (errors.hasErrors()) {
            model.addAttribute("draftId", id);
            return "draft-edit";
        }
        drafts.update(user.id(), id, form.toDetails());
        return "redirect:/record";
    }

    @PostMapping("/record/confirm")
    public String confirm(@AuthenticationPrincipal AppUser user,
                          @RequestParam(name = "ids", required = false) List<UUID> ids, RedirectAttributes flash) {
        int count = drafts.confirm(user.id(), ids == null ? List.of() : ids);
        flash.addFlashAttribute("notice", count + (count == 1 ? " transaction" : " transactions") + " confirmed.");
        return "redirect:/";
    }

    @PostMapping("/record/discard")
    public String discard(@AuthenticationPrincipal AppUser user,
                          @RequestParam(name = "ids", required = false) List<UUID> ids) {
        drafts.discard(user.id(), ids == null ? List.of() : ids);
        return "redirect:/record";
    }
}
