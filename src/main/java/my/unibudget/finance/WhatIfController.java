package my.unibudget.finance;

import jakarta.validation.Valid;
import my.unibudget.auth.AppUser;
import my.unibudget.common.Money;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;

/** "Can I afford this?" — shows the impact of a purchase without recording anything. */
@Controller
public class WhatIfController {

    private final WhatIfService whatIf;
    private final SummaryService summaries;

    public WhatIfController(WhatIfService whatIf, SummaryService summaries) {
        this.whatIf = whatIf;
        this.summaries = summaries;
    }

    @GetMapping("/what-if")
    public String form(@AuthenticationPrincipal AppUser user, @ModelAttribute("form") WhatIfForm form, Model model) {
        model.addAttribute("summary", summaries.summaryFor(user.id()));
        return "what-if";
    }

    @PostMapping("/what-if")
    public String simulate(@AuthenticationPrincipal AppUser user, @Valid @ModelAttribute("form") WhatIfForm form,
                           BindingResult errors, Model model) {
        if (errors.hasErrors() || !Money.parse(form.getPrice()).isPositive()) {
            if (!errors.hasErrors()) {
                errors.rejectValue("price", "positive", "Enter an amount more than RM0.00");
            }
            model.addAttribute("summary", summaries.summaryFor(user.id()));
            return "what-if";
        }
        WhatIfService.Simulation sim = whatIf.simulate(user.id(), form.getItem(), Money.parse(form.getPrice()));
        model.addAttribute("summary", sim.result().before());
        model.addAttribute("result", sim.result());
        model.addAttribute("explanation", sim.explanation());
        return "what-if";
    }
}
