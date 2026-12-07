package my.unibudget.config;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Which financial calculation is active (docs/FINANCIAL_MODEL_V2.md §8, §11.6), from the {@code FINANCIAL_MODEL}
 * environment variable. Read once at start-up; changing it on the host restarts the service.
 *
 * <ul>
 *   <li>{@code v1} (default): today's calculation and today's response shape. New request fields are stored only.</li>
 *   <li>{@code fields}: new response fields appear, with values that match the v1 calculation.</li>
 *   <li>{@code v2}: the new calculation is live.</li>
 * </ul>
 */
@Component
public class FinancialModel {

    private static final Logger log = LoggerFactory.getLogger(FinancialModel.class);

    public enum Mode {
        V1, FIELDS, V2
    }

    private final Mode mode;
    private final boolean phaseA;

    /**
     * @param detection {@code SUBSCRIPTION_DETECTION}: {@code rc6} (default, today's rule) or {@code phase-a}
     *                  (category and alias rules). Separate from the calculation flag so phase A can ship alone.
     */
    @Autowired
    public FinancialModel(@Value("${unibudget.financial-model:v1}") String value,
                          @Value("${unibudget.subscription-detection:rc6}") String detection) {
        this.mode = parse(value);
        this.phaseA = "phase-a".equalsIgnoreCase(detection == null ? "" : detection.strip());
        log.info("Financial model: {}; subscription detection: {}", name(), phaseA ? "phase-a" : "rc6");
    }

    public FinancialModel(String value) {
        this(value, "rc6");
    }

    public static FinancialModel of(Mode mode) {
        return new FinancialModel(mode.name());
    }

    public static FinancialModel of(Mode mode, boolean phaseA) {
        return new FinancialModel(mode.name(), phaseA ? "phase-a" : "rc6");
    }

    /** Subscription detection phase A (category and alias rules) is on. */
    public boolean phaseA() {
        return phaseA;
    }

    /** Unknown values fall back to v1, the safe choice, with a warning. */
    static Mode parse(String value) {
        String v = value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
        try {
            return v.isEmpty() ? Mode.V1 : Mode.valueOf(v);
        } catch (IllegalArgumentException e) {
            log.warn("Unknown FINANCIAL_MODEL value; using v1");
            return Mode.V1;
        }
    }

    public Mode mode() {
        return mode;
    }

    /** The name used in the API: v1, fields or v2. */
    public String name() {
        return mode.name().toLowerCase(Locale.ROOT);
    }

    /** New response fields are included (fields and v2). */
    public boolean showsNewFields() {
        return mode != Mode.V1;
    }

    /** The v2 calculation is live. */
    public boolean v2() {
        return mode == Mode.V2;
    }
}
