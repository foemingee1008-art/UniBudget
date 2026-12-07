package my.unibudget.reports;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.time.YearMonth;
import my.unibudget.api.ApiResponse;
import my.unibudget.auth.AppUser;
import my.unibudget.ledger.SummaryService.Summary;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dashboard, reports, forecast and what-if (contract v0.1 §08). All read-only. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Dashboard & reports")
public class ReportApiController {

    private final ReportService reports;

    public ReportApiController(ReportService reports) {
        this.reports = reports;
    }

    public record ForecastRequest(Integer days, Long expectedIncomeSen, Long expectedOutflowSen) {
    }

    /** {@code fundingSource} (financial model v2, Spending only): ESSENTIAL or FLEXIBLE (default). */
    public record WhatIfRequest(String mode, Long amountSen, String fundingSource) {
    }

    @GetMapping("/dashboard/summary")
    @Operation(summary = "Balance, planned, flexible, today/month expense, month income, draft count",
            description = "Optional asOf=YYYY-MM-DD (not in the future) for the today/month figures.")
    public ApiResponse<Summary> summary(@AuthenticationPrincipal AppUser user,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return reports.dashboardSummary(user.id(), asOf);
    }

    @GetMapping("/reports")
    @Operation(summary = "Monthly report", description = "month=YYYY-MM (default current). Net expense = gross - refunds; "
            + "categories are gross expense; transfers excluded from count; remainingPercent null when income is 0.")
    public ApiResponse<ReportService.MonthReport> month(@AuthenticationPrincipal AppUser user,
            @RequestParam(required = false) @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return reports.month(user.id(), month);
    }

    @PostMapping("/reports/forecast")
    @Operation(summary = "Cash forecast for 7, 30 or 90 days (scenario estimate, not a probability)",
            description = "Unavailable (nulls) when there is not enough history; never a fake zero.")
    public ApiResponse<ReportService.ForecastView> forecast(@AuthenticationPrincipal AppUser user,
                                                            @RequestBody ForecastRequest body) {
        return reports.forecast(user.id(), body.days(), body.expectedIncomeSen(), body.expectedOutflowSen());
    }

    @PostMapping("/what-if")
    @Operation(summary = "Read-only scenario: Spending | Plans | Income | Recurring", description = "Never changes data.")
    public ApiResponse<ReportService.ScenarioView> whatIf(@AuthenticationPrincipal AppUser user,
                                                          @RequestBody WhatIfRequest body) {
        return reports.whatIf(user.id(), body.mode(), body.amountSen(), body.fundingSource());
    }
}
