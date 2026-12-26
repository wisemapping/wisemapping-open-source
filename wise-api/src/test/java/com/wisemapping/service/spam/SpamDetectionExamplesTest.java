package com.wisemapping.service.spam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wisemapping.model.Mindmap;
import com.wisemapping.service.MetricsService;
import com.wisemapping.service.SpamDetectionService;
import com.wisemapping.validator.HtmlContentValidator;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs spam detection, with the trained classifier shipped in the jar ({@code spam/spam-model.bin}), on the
 * labeled examples in {@code src/test/resources/spam-examples/<subtype>/}. The folder is the label: the subtypes
 * and the verdict each implies are defined in {@code scripts/spam_prompt.md}. The examples are anonymized and
 * {@code SpamModelTrainer} never trains on them, so they measure the model on maps it has not seen.
 * <ul>
 * <li>Nearly all spam examples must be caught, and most of each spam subtype.</li>
 * <li>At most a few legitimate examples may be flagged, and the HTML validation run when a map is saved must
 * accept every one.</li>
 * </ul>
 * The run logs how each label was classified.
 * After training a new model, a failure here means it got worse on these known cases.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = SpamDetectionExamplesTest.TestConfig.class)
@TestPropertySource(properties = {
        "app.mindmap.note.max-length=10000"
})
class SpamDetectionExamplesTest {

    @Configuration
    @ComponentScan("com.wisemapping.service.spam")
    @Import({SpamDetectionService.class, HtmlContentValidator.class})
    static class TestConfig {
    }

    static final Set<String> SPAM_SUBTYPES = Set.of(
            "business-listing", "promo-pitch", "disguised-backlink", "brand-gambling", "person-promo", "adult-or-drugs");
    static final Set<String> LEGITIMATE_SUBTYPES = Set.of(
            "education", "personal", "business-work", "resource-list", "empty-or-template");

    // The test set of the last training run (spam-model.properties) is the better measure of the model, which
    // makes a few mistakes by design: these limits only guard against one that is clearly worse, overall or on
    // one kind of spam.
    private static final double MIN_SPAM_RECALL = 0.90;
    private static final double MIN_SUBTYPE_RECALL = 0.60;
    private static final double MAX_FALSE_ALARMS = 0.05;

    private static final Logger logger = LoggerFactory.getLogger(SpamDetectionExamplesTest.class);

    private static final String FOLDER = "spam-examples";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private SpamDetectionService spamDetectionService;

    @Autowired
    private HtmlContentValidator htmlContentValidator;

    @MockitoBean
    private MetricsService metricsService;

    /** One labeled example: {@code <subtype>/<name>.json}. */
    record Example(String subtype, String name, Path file) {
        boolean spam() {
            return SPAM_SUBTYPES.contains(subtype);
        }

        @Override
        public String toString() {
            return subtype + "/" + name;
        }
    }

    @Test
    void everyFolderIsALabel() throws IOException {
        try (Stream<Path> dirs = Files.list(root())) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                final String subtype = dir.getFileName().toString();
                assertTrue(SPAM_SUBTYPES.contains(subtype) || LEGITIMATE_SUBTYPES.contains(subtype),
                        "Unknown subtype folder " + subtype + ": use a subtype from scripts/spam_prompt.md");
            }
        }
        assertTrue(examples().anyMatch(Example::spam), "No spam examples");
        assertTrue(examples().anyMatch(e -> !e.spam()), "No legitimate examples");
    }

    static Stream<Example> legitimateExamples() {
        return examples().filter(e -> !e.spam());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("legitimateExamples")
    void htmlValidatorAcceptsLegitimateExample(Example example) throws IOException {
        final Mindmap mindmap = load(example, 1);
        assertDoesNotThrow(() -> htmlContentValidator.validateHtmlContent(mindmap),
                "The HTML validator rejected " + example);
    }

    @Test
    void classifiesTheExamples() throws IOException {
        // subtype -> {classified as spam, total}
        final Map<String, int[]> bySubtype = new TreeMap<>();
        final List<String> wrong = new ArrayList<>();
        final AtomicInteger id = new AtomicInteger();
        for (Example example : examples().toList()) {
            final boolean flagged = spamDetectionService.detectSpam(load(example, id.incrementAndGet()), "examples-test").isSpam();
            final int[] counts = bySubtype.computeIfAbsent(example.subtype(), s -> new int[2]);
            counts[1]++;
            if (flagged) {
                counts[0]++;
            }
            if (flagged != example.spam()) {
                wrong.add(example.toString());
            }
        }

        final int[] spam = new int[2], legitimate = new int[2];
        final StringBuilder report = new StringBuilder("Examples classified as spam, by label:");
        for (Map.Entry<String, int[]> e : bySubtype.entrySet()) {
            final int[] total = SPAM_SUBTYPES.contains(e.getKey()) ? spam : legitimate;
            total[0] += e.getValue()[0];
            total[1] += e.getValue()[1];
            report.append(String.format(Locale.ROOT, "%n  %-9s %-20s %3d of %3d", SPAM_SUBTYPES.contains(e.getKey()) ? "spam" : "legitimate",
                    e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        report.append(String.format(Locale.ROOT, "%nSpam caught %d of %d, legitimate flagged %d of %d. Wrong: %s",
                spam[0], spam[1], legitimate[0], legitimate[1], wrong));
        logger.info("{}", report);

        assertTrue(spam[0] >= MIN_SPAM_RECALL * spam[1],
                String.format(Locale.ROOT, "Caught fewer than %.0f%% of the spam examples. ", MIN_SPAM_RECALL * 100) + report);
        assertTrue(legitimate[0] <= MAX_FALSE_ALARMS * legitimate[1],
                String.format(Locale.ROOT, "Flagged more than %.0f%% of the legitimate examples. ", MAX_FALSE_ALARMS * 100) + report);
        for (Map.Entry<String, int[]> e : bySubtype.entrySet()) {
            if (SPAM_SUBTYPES.contains(e.getKey())) {
                assertTrue(e.getValue()[0] >= MIN_SUBTYPE_RECALL * e.getValue()[1],
                        String.format(Locale.ROOT, "Caught fewer than %.0f%% of %s. ", MIN_SUBTYPE_RECALL * 100, e.getKey()) + report);
            }
        }
    }

    private static Path root() {
        try {
            return Paths.get(Objects.requireNonNull(SpamDetectionExamplesTest.class.getClassLoader().getResource(FOLDER),
                    "Test resource folder not found: " + FOLDER).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every example, sorted by subtype and name. */
    static Stream<Example> examples() {
        try (Stream<Path> files = Files.walk(root(), 2)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".json"))
                    .map(f -> new Example(f.getParent().getFileName().toString(),
                            f.getFileName().toString().replace(".json", ""), f))
                    .sorted((a, b) -> a.toString().compareTo(b.toString()))
                    .toList()
                    .stream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The example's title, description and XML as a map. */
    @NotNull
    private static Mindmap load(@NotNull Example example, int id) throws IOException {
        final JsonNode json = JSON.readTree(example.file().toFile());
        assertTrue(json.hasNonNull("xml"), example + " has no 'xml' field");

        final Mindmap mindmap = new Mindmap();
        mindmap.setId(id);
        mindmap.setTitle(text(json, "title"));
        mindmap.setDescription(text(json, "description"));
        try {
            mindmap.setXmlStr(json.get("xml").asText());
        } catch (Exception e) {
            throw new IllegalStateException("Invalid map XML in " + example, e);
        }
        return mindmap;
    }

    private static String text(@NotNull JsonNode json, @NotNull String field) {
        final String value = json.hasNonNull(field) ? json.get(field).asText().trim() : "";
        return value.isEmpty() ? null : value;
    }
}
