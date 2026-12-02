package my.unibudget.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Thymeleaf only adds the hidden CSRF field to forms that use {@code th:action}. A POST form without it is
 * rejected with 403 at runtime, so every POST form in the templates must have {@code th:action}.
 */
class TemplateCsrfTest {

    @Test
    void everyPostFormHasThAction() throws IOException {
        Pattern form = Pattern.compile("<form\\b[^>]*>", Pattern.CASE_INSENSITIVE);
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/resources/templates"))) {
            for (Path p : files.filter(f -> f.toString().endsWith(".html")).toList()) {
                Matcher m = form.matcher(Files.readString(p));
                while (m.find()) {
                    String tag = m.group();
                    if (tag.toLowerCase().contains("method=\"post\"") && !tag.contains("th:action")) {
                        offenders.add(p.getFileName() + ": " + tag);
                    }
                }
            }
        }
        assertThat(offenders).isEmpty();
    }
}
