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

    /**
     * Option B live check with synthetic data: a drawn receipt (Vision) and, if ILMU_LIVE_WAV points to a WAV file,
     * speech (ASR) then extraction (Flash). Skipped unless ILMU_LIVE_CAPTURE=1. Costs about RM0.01 of ILMU credit.
     */
    @Test
    void liveCapture() throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("ILMU_LIVE_CAPTURE")),
                "set ILMU_LIVE_CAPTURE=1 to call the real ILMU Vision/ASR API");
        Properties env = new Properties();
        if (Files.exists(Path.of(".env"))) {
            try (var in = Files.newBufferedReader(Path.of(".env"))) {
                env.load(in);
            }
        }
        String key = System.getenv().getOrDefault("ILMU_API_KEY", env.getProperty("ILMU_API_KEY", ""));
        Assumptions.assumeFalse(key.isBlank(), "no ILMU_API_KEY");
        var props = new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null,
                new AppProperties.Ilmu("https://api.ilmu.ai/v1", key, "ilmu-glm-5.3-flash", Duration.ofSeconds(20)));
        IlmuChatClient ilmu = new IlmuChatClient(props, RestClient.builder());
        JsonMapper json = JsonMapper.builder().build();
        java.time.Clock clock = java.time.Clock.system(ZoneId.of("Asia/Kuala_Lumpur"));

        var receipt = new ReceiptExtractionService(ilmu, json, clock)
                .extract(syntheticReceipt(), "image/png", "Receipt Scan", "live_receipt");
        System.out.println("[live] receipt -> " + receipt);
        assertThat(receipt.validDocument()).isTrue();
        assertThat(receipt.totalAmountSen()).isEqualTo(2_544L);

        String wav = System.getenv("ILMU_LIVE_WAV");
        if (wav != null && Files.exists(Path.of(wav))) {
            var voice = new VoiceExtractionService(ilmu, json, clock);
            var t = voice.transcribe(Files.readAllBytes(Path.of(wav)), "clip.wav", "en", "live_asr");
            System.out.println("[live] transcript -> " + t.transcript());
            var review = voice.extract(t.transcript(), "live_voice");
            System.out.println("[live] voice -> " + review);
            assertThat(review.provider()).isEqualTo("ilmu");
        }
    }

    /** A plain synthetic receipt (no real merchant data): subtotal 26.00, SST 1.44, discount 2.00, total 25.44. */
    static byte[] syntheticReceipt() throws java.io.IOException {
        var img = new java.awt.image.BufferedImage(480, 640, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
                java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 480, 640);
        g.setColor(java.awt.Color.BLACK);
        g.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.BOLD, 22));
        String[] lines = {"KEDAI BUKU KAMPUS", "No. 1, Jalan Ilmu", "", "Date: 20 Nov 2026  14:32",
                "Receipt: R-000123", "", "Notebook A5      RM 12.00", "Pen set          RM 14.00", "",
                "Subtotal         RM 26.00", "SST 6%           RM  1.44", "Discount        -RM  2.00",
                "TOTAL            RM 25.44", "", "Paid by: Card", "Thank you!"};
        int y = 50;
        for (String line : lines) {
            g.drawString(line, 30, y);
            y += 34;
        }
        g.dispose();
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
