package my.unibudget.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import my.unibudget.account.AccountService;
import my.unibudget.auth.SupabaseAuthClient;
import my.unibudget.config.FinancialModel;
import my.unibudget.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/** The real Spring wiring: /capabilities is public, and v1 hides v2 fields from every response. */
@WebMvcTest(controllers = CapabilitiesController.class, properties = "unibudget.financial-model=v1")
@Import({SecurityConfig.class, RequestIds.class, FinancialModel.class, V2FieldsModule.class})
class CapabilitiesContractTest {

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean SupabaseAuthClient supabase;
    @MockitoBean AccountService accounts;

    @Test
    void capabilitiesArePublicAndReportV1() throws Exception {
        mvc.perform(get("/api/v1/capabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.financialModel").value("v1"))
                .andExpect(jsonPath("$.data.capabilities.essentialBudget").value(false))
                .andExpect(jsonPath("$.data.capabilities.subscriptionSuggestionMatches").value(false));
    }

    @Test
    void theApplicationMapperHidesV2FieldsInV1() {
        assertThat(json.writeValueAsString(FinancialModelFlagTest.RECORD)).doesNotContain("fundingSource")
                .contains("\"name\":\"Lunch\"");
    }
}
