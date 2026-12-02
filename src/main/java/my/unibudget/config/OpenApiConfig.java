package my.unibudget.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Swagger UI at {@code /swagger-ui.html} (OpenAPI JSON at {@code /v3/api-docs}). Generated from the code, so
 * it always matches the running server. Use "Authorize" with the accessToken from /auth/login.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI uniBudgetOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("UniBudget API")
                        .version("v1 (RC6 contract v0.1)")
                        .description("""
                                Backend for the UniBudget RC6 Flutter app. Money is integer sen (MYR). \
                                Success: {"data": ..., "revision": n}. \
                                Error: {"error": {"code", "message", "fieldErrors", "requestId"}}. \
                                Financial writes need expectedRevision; creates/confirms/imports/allocations need an \
                                Idempotency-Key header."""))
                .components(new Components().addSecuritySchemes("bearer",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
