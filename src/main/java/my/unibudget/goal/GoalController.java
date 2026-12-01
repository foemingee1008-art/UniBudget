package my.unibudget.goal;

import jakarta.validation.Valid;
import java.util.UUID;
import my.unibudget.auth.AppUser;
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

@Controller
public class GoalController {

    private final GoalService goals;

    public GoalController(GoalService goals) {
        this.goals = goals;
    }

    @GetMapping("/goals")
    public String list(@AuthenticationPrincipal AppUser user, Model model) {
        model.addAttribute("goals", goals.list(user.id()));
        return "goals/list";
    }

    @GetMapping("/goals/new")
    public String newForm(@ModelAttribute("form") GoalForm form,
                          @RequestParam(required = false) String onboarding, Model model) {
        model.addAttribute("onboarding", onboarding != null);
        return "goals/form";
    }

    @PostMapping("/goals")
    public String create(@AuthenticationPrincipal AppUser user, @Valid @ModelAttribute("form") GoalForm form,
                         BindingResult errors, Model model, RedirectAttributes flash) {
        if (errors.hasErrors()) {
            model.addAttribute("onboarding", false);
            return "goals/form";
        }
        goals.create(user.id(), form);
        flash.addFlashAttribute("notice", "Goal created.");
        return "redirect:/goals";
    }

    @GetMapping("/goals/{id}/edit")
    public String editForm(@AuthenticationPrincipal AppUser user, @PathVariable UUID id, Model model) {
        model.addAttribute("form", GoalForm.from(goals.get(user.id(), id)));
        model.addAttribute("goalId", id);
        model.addAttribute("onboarding", false);
        return "goals/form";
    }

    @PostMapping("/goals/{id}")
    public String update(@AuthenticationPrincipal AppUser user, @PathVariable UUID id,
                         @Valid @ModelAttribute("form") GoalForm form, BindingResult errors, Model model,
                         RedirectAttributes flash) {
        if (errors.hasErrors()) {
            model.addAttribute("goalId", id);
            model.addAttribute("onboarding", false);
            return "goals/form";
        }
        goals.update(user.id(), id, form);
        flash.addFlashAttribute("notice", "Goal updated.");
        return "redirect:/goals";
    }

    @PostMapping("/goals/{id}/pause")
    public String pause(@AuthenticationPrincipal AppUser user, @PathVariable UUID id) {
        goals.setStatus(user.id(), id, GoalStatus.PAUSED);
        return "redirect:/goals";
    }

    @PostMapping("/goals/{id}/resume")
    public String resume(@AuthenticationPrincipal AppUser user, @PathVariable UUID id) {
        goals.setStatus(user.id(), id, GoalStatus.ACTIVE);
        return "redirect:/goals";
    }

    @PostMapping("/goals/{id}/delete")
    public String delete(@AuthenticationPrincipal AppUser user, @PathVariable UUID id, RedirectAttributes flash) {
        goals.delete(user.id(), id);
        flash.addFlashAttribute("notice", "Goal deleted. Its reserved money is flexible again.");
        return "redirect:/goals";
    }
}
