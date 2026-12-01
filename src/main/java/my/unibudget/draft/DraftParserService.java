package my.unibudget.draft;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import my.unibudget.ai.AiUnavailableException;
import org.springframework.stereotype.Service;

/** Free text → proposed entries. Tries ILMU first, falls back to the rule-based parser, and says which ran. */
@Service
public class DraftParserService {

    static final int MAX_TEXT_LENGTH = 1000;

    private final AiDraftExtractor ai;
    private final RuleBasedDraftParser rules;
    private final Clock clock;

    public DraftParserService(AiDraftExtractor ai, RuleBasedDraftParser rules, Clock clock) {
        this.ai = ai;
        this.rules = rules;
        this.clock = clock;
    }

    public ParseOutcome parse(String text) {
        LocalDate today = LocalDate.now(clock);
        String input = text == null ? "" : text.strip();
        if (input.length() > MAX_TEXT_LENGTH) {
            input = input.substring(0, MAX_TEXT_LENGTH);
        }
        if (ai.isAvailable() && !input.isEmpty()) {
            try {
                ParseOutcome outcome = ai.extract(input, today);
                if (!outcome.entries().isEmpty()) {
                    return outcome;
                }
            } catch (AiUnavailableException e) {
                ParseOutcome fallback = rules.parse(input, today);
                List<String> notes = new ArrayList<>(fallback.notes());
                notes.addFirst("ILMU was unavailable, so the basic parser was used.");
                return new ParseOutcome(fallback.entries(), fallback.source(), notes);
            }
        }
        return rules.parse(input, today);
    }
}
