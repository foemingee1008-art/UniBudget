package my.unibudget.reports;

import my.unibudget.auth.AppUser;
import my.unibudget.consistency.IdempotencyService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reports")
public class TngAnalysisApiController {
    private final TngAnalysisService service;
    private final IdempotencyService idempotency;
    public TngAnalysisApiController(TngAnalysisService service, IdempotencyService idempotency) {
        this.service = service; this.idempotency = idempotency;
    }
    @PostMapping("/tng-analysis")
    public ResponseEntity<String> save(@AuthenticationPrincipal AppUser user,
            @RequestHeader(value = IdempotencyService.HEADER, required = false) String key,
            @RequestBody TngAnalysisService.Request body) {
        return idempotency.execute(user.id(), key, "POST /reports/tng-analysis", body,
                () -> new IdempotencyService.Result(HttpStatus.OK, service.save(user.id(), body)));
    }
}
