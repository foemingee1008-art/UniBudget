package my.unibudget.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public health check for the staging host and the Flutter team. Reveals no data or configuration. */
@RestController
@Tag(name = "Health")
public class HealthController {

    private final JdbcClient jdbc;

    public HealthController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/health")
    @SecurityRequirements
    @Operation(summary = "Service and database status", description = "200 when up; 503 if the database is unreachable.")
    public ResponseEntity<ApiResponse<Map<String, String>>> health() {
        boolean db;
        try {
            db = jdbc.sql("select 1").query(Integer.class).single() == 1;
        } catch (RuntimeException e) {
            db = false;
        }
        Map<String, String> status = Map.of("status", db ? "ok" : "degraded", "database", db ? "up" : "down");
        return ResponseEntity.status(db ? 200 : 503).body(ApiResponse.of(status));
    }
}
