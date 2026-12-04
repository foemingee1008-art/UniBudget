package my.unibudget.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Properties;
import my.unibudget.config.AppProperties;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Manual live check against the real ILMU API with synthetic data. Skipped unless ILMU_LIVE=1, so normal test
 * runs never spend quota. Reads ILMU_API_KEY / ILMU_MODEL from the environment or the untracked .env.
 */
class IlmuLiveCheck {

    @Test
    void liveIlmu() throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("ILMU_LIVE")), "set ILMU_LIVE=1 to call the real ILMU API");
        Properties env = new Properties();
        if (Files.exists(Path.of(".env"))) {
            try (var in = Files.newBufferedReader(Path.of(".env"))) {
                env.load(in);
            }
        }
        String key = System.getenv().getOrDefault("ILMU_API_KEY", env.getProperty("ILMU_API_KEY", ""));
        String model = System.getenv().getOrDefault("ILMU_MODEL", env.getProperty("ILMU_MODEL", "ilmu-glm-5.3-flash"));
        Assumptions.assumeFalse(key.isBlank(), "no ILMU_API_KEY");
        var props = new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null,
                new AppProperties.Ilmu("https://api.ilmu.ai/v1", key, model, Duration.ofSeconds(20)));
        IlmuChatClient ilmu = new IlmuChatClient(props, RestClient.builder());
        JsonMapper json = JsonMapper.builder().build();

        var cat = new CategorySuggestionService(ilmu, json).suggest("Kedai Runcit Ah Seng", "Expense", "live_1");
        System.out.println("[live] categorize -> " + cat);

        var snap = new CopilotFacts.Snapshot(java.time.LocalDate.now(), 85_000, 53_000, 32_000, 0, List.of(), List.of(), 0);
        var local = CopilotFacts.answer("How much can I spend freely?", "overview", "Home", snap);
        var copilot = new CopilotService(ilmu, null, null, null, null, null, json, null, null, null);
        String polished = copilot.polish("How much can I spend freely?", local);
        System.out.println("[live] copilot local -> " + local.text());
        System.out.println("[live] copilot ilmu  -> " + polished);
        assertThat(cat.source()).isIn("ilmu", "none");
    }
}
