/*
 *    Copyright [2007-2025] [wisemapping]
 *
 *   Licensed under WiseMapping Public License, Version 1.0 (the "License").
 *   It is basically the Apache License, Version 2.0 (the "License") plus the
 *   "powered by wisemapping" text requirement on every single page;
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the license at
 *
 *       https://github.com/wisemapping/wisemapping-open-source/blob/main/LICENSE.md
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package com.wisemapping.service.spam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wisemapping.mindmap.model.MapModel;
import com.wisemapping.mindmap.parser.MindmapParser;
import opennlp.tools.doccat.BagOfWordsFeatureGenerator;
import opennlp.tools.doccat.DoccatFactory;
import opennlp.tools.doccat.DoccatModel;
import opennlp.tools.doccat.DocumentCategorizerME;
import opennlp.tools.doccat.DocumentSample;
import opennlp.tools.doccat.FeatureGenerator;
import opennlp.tools.doccat.NGramFeatureGenerator;
import opennlp.tools.util.ObjectStream;
import opennlp.tools.util.TrainingParameters;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Trains the spam classifier used by {@link NlpSpamStrategy} from maps labeled by hand or by a reviewer model.
 * It is a command-line tool, not part of the running application:
 * <pre>
 *   cd wise-api
 *   mvn compile spring-boot:run -Dspring-boot.run.main-class=com.wisemapping.service.spam.SpamModelTrainer \
 *       -Dspring-boot.run.arguments="--data=../spam-review"
 * </pre>
 * Input (the folder made by {@code scripts/spam_download.py} and {@code scripts/spam_evaluate.py}):
 * {@code maps/map-<id>.xml} (the content), {@code map-<id>.json} (title, description, author, the old detector's
 * mark) and {@code map-<id>.label.json} (verdict {@code spam}/{@code legitimate}, subtype, confidence).
 * <p>
 * Steps:
 * <ol>
 * <li>Splits the maps 70/15/15 into train, validation and test sets by author, never by map: all maps of one
 * account (or of one uncommon email domain) and all maps with the same text go to the same set, so the test
 * set holds no copies of training maps. Low-confidence labels are only used for training.</li>
 * <li>Trains every variant of a small grid on train and keeps the best spam F1 on validation, with the
 * threshold that gives it.</li>
 * <li>Trains the winner on train + validation and measures it once on test, next to the old detector's marks
 * on the same maps.</li>
 * <li>Trains the winner on every label and writes {@code spam-model.bin} and {@code spam-model.properties}
 * (threshold and test results) to {@code --out}, by default {@code src/main/resources/spam}. Commit both.</li>
 * </ol>
 * Maps listed in {@code <data>/test-examples.json} (see {@link #testExampleIds}) are never used.
 * A report with the per-map test results (ids only, no content) is written to {@code <data>/training/}.
 */
public final class SpamModelTrainer {

    static final String LEGITIMATE = "legitimate";
    private static final double[] TRAIN_SHARE = {0.70, 0.15, 0.15};
    // Never used for training: contains private data.
    private static final java.util.Set<Integer> EXCLUDED = java.util.Set.of(2114261);
    // Free mail providers: their users are unrelated, so they are grouped by account, not by domain.
    private static final Pattern COMMON_PROVIDER = Pattern.compile("^(gmail|googlemail|gmx|outlook|hotmail|live|msn|yahoo|ymail|icloud|me|mac|aol|"
            + "proton|protonmail|pm|mail|yandex|laposte|orange|free|web|t-online|libero|"
            + "qq|163|126|naver|zoho|tutanota|seznam|wp|o2|interia|rambler|bk|inbox|list)\\.");

    enum Split { TRAIN, VALID, TEST }

    record Item(int id, String verdict, String subtype, boolean confident, boolean markedBefore, String group, String[] tokens) {
        boolean spam() {
            return NlpSpamStrategy.SPAM.equals(verdict);
        }
    }

    record Config(String algorithm, int iterations, int cutoff, boolean pairs) {
        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%s iterations=%d cutoff=%d %s", algorithm, iterations, cutoff, pairs ? "words+pairs" : "words");
        }
    }

    record Score(int tp, int fp, int fn, int tn) {
        double precision() {
            return tp + fp == 0 ? 0 : (double) tp / (tp + fp);
        }

        double recall() {
            return tp + fn == 0 ? 0 : (double) tp / (tp + fn);
        }

        double f1() {
            final double p = precision(), r = recall();
            return p + r == 0 ? 0 : 2 * p * r / (p + r);
        }

        double falseAlarms() {
            return fp + tn == 0 ? 0 : (double) fp / (fp + tn);
        }

        String line() {
            return String.format(Locale.ROOT, "precision %.3f  recall %.3f  F1 %.3f  false alarms %.3f   [spam caught %d, missed %d; legitimate flagged %d, passed %d]",
                    precision(), recall(), f1(), falseAlarms(), tp, fn, fp, tn);
        }
    }

    private SpamModelTrainer() {
    }

    public static void main(String[] args) throws Exception {
        final Map<String, String> options = parseArgs(args);
        final Path data = Path.of(options.getOrDefault("data", "../spam-review")).toAbsolutePath().normalize();
        final Path out = Path.of(options.getOrDefault("out", "src/main/resources/spam")).toAbsolutePath().normalize();
        final long seed = Long.parseLong(options.getOrDefault("seed", "42"));

        final Set<Integer> testExamples = testExampleIds(data.resolve("test-examples.json"));
        final List<Item> items = load(data.resolve("maps"), testExamples);
        final Map<String, Split> splits = split(items, seed);
        final Map<Split, List<Item>> sets = new EnumMap<>(Split.class);
        for (Split s : Split.values()) {
            sets.put(s, new ArrayList<>());
        }
        for (Item item : items) {
            final Split s = splits.get(item.group());
            if (item.confident() || s == Split.TRAIN) {
                sets.get(s).add(item);
            }
        }
        final List<Item> train = sets.get(Split.TRAIN), valid = sets.get(Split.VALID), test = sets.get(Split.TEST);

        final StringBuilder report = new StringBuilder();
        report.append(String.format(Locale.ROOT, "Labels: %d (%d spam). Sets: train %d (spam %d), validation %d (spam %d), test %d (spam %d)%n%n",
                items.size(), count(items), train.size(), count(train), valid.size(), count(valid), test.size(), count(test)));

        report.append("Validation (threshold chosen on validation)\n");
        Config best = null;
        double bestF1 = -1, threshold = 0.5;
        for (Config config : grid()) {
            final double[] p = probabilities(train(train, config), valid);
            final double t = bestThreshold(valid, p);
            final Score s = score(valid, p, t);
            report.append(String.format(Locale.ROOT, "  %-40s threshold %.2f  %s%n", config, t, s.line()));
            if (s.f1() > bestF1 + 1e-9) {
                bestF1 = s.f1();
                best = config;
                threshold = t;
            }
        }

        if (best == null) {
            throw new IllegalStateException("No labeled maps to train on in " + data);
        }
        final List<Item> trainValid = new ArrayList<>(train);
        trainValid.addAll(valid);
        final double[] p = probabilities(train(trainValid, best), test);
        final Score model = score(test, p, threshold);
        int tp = 0, fp = 0, fn = 0, tn = 0;
        for (Item item : test) {
            if (item.spam() && item.markedBefore()) tp++;
            else if (item.markedBefore()) fp++;
            else if (item.spam()) fn++;
            else tn++;
        }
        final Score before = new Score(tp, fp, fn, tn);
        report.append(String.format(Locale.ROOT, "%nWinner: %s, threshold %.2f%n%nTest set (used once)%n", best, threshold));
        report.append(String.format(Locale.ROOT, "  Classifier        %s%n", model.line()));
        report.append(String.format(Locale.ROOT, "  Previous detector %s%n", before.line()));

        report.append("\nTest errors by subtype\n");
        final Map<String, int[]> bySubtype = new TreeMap<>();
        for (int i = 0; i < test.size(); i++) {
            final int[] c = bySubtype.computeIfAbsent(test.get(i).subtype(), k -> new int[2]);
            c[0]++;
            if ((p[i] >= threshold) != test.get(i).spam()) c[1]++;
        }
        bySubtype.forEach((k, v) -> report.append(String.format(Locale.ROOT, "  %-20s %4d maps, %3d wrong%n", k, v[0], v[1])));

        final String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        final Path reportDir = Files.createDirectories(data.resolve("training").resolve("java-" + stamp));
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(reportDir.resolve("predictions-test.csv"), StandardCharsets.UTF_8))) {
            w.println("id,verdict,subtype,spam_probability,predicted,correct,previous_detector");
            for (int i = 0; i < test.size(); i++) {
                final Item item = test.get(i);
                final boolean predicted = p[i] >= threshold;
                w.printf(Locale.ROOT, "%d,%s,%s,%.4f,%s,%s,%s%n", item.id(), item.verdict(), item.subtype(), p[i],
                        predicted ? NlpSpamStrategy.SPAM : LEGITIMATE, predicted == item.spam(), item.markedBefore());
            }
        }
        Files.writeString(reportDir.resolve("report.txt"), report);

        // The model to ship: the winner trained on every label.
        final List<Item> all = new ArrayList<>(trainValid);
        all.addAll(test);
        final DoccatModel finalModel = train(all, best);
        Files.createDirectories(out);
        try (OutputStream os = Files.newOutputStream(out.resolve("spam-model.bin"))) {
            finalModel.serialize(os);
        }
        final Properties props = new Properties() {
            // Sorted keys, so the committed file only changes where values change.
            @Override
            public synchronized java.util.Set<Map.Entry<Object, Object>> entrySet() {
                final java.util.Set<Map.Entry<Object, Object>> sorted = new java.util.TreeSet<>(Comparator.comparing(e -> e.getKey().toString()));
                sorted.addAll(super.entrySet());
                return Collections.unmodifiableSet(sorted);
            }
        };
        props.setProperty("threshold", String.format(Locale.ROOT, "%.2f", threshold));
        props.setProperty("algorithm", best.toString());
        props.setProperty("labels", Integer.toString(items.size()));
        props.setProperty("labels.spam", Integer.toString(count(items)));
        props.setProperty("test.maps", Integer.toString(test.size()));
        props.setProperty("test.precision", String.format(Locale.ROOT, "%.3f", model.precision()));
        props.setProperty("test.recall", String.format(Locale.ROOT, "%.3f", model.recall()));
        props.setProperty("test.false-alarms", String.format(Locale.ROOT, "%.3f", model.falseAlarms()));
        try (OutputStream os = Files.newOutputStream(out.resolve("spam-model.properties"))) {
            props.store(os, "Written by SpamModelTrainer: the threshold NlpSpamStrategy uses and how the model scored on its test set");
        }

        System.out.print(report);
        System.out.printf("%nModel written to %s%nReport written to %s%n", out.resolve("spam-model.bin"), reportDir);
    }

    /**
     * Ids of the maps copied, anonymized and renamed, into {@code src/test/resources/spam-examples}: the file maps
     * each example to the id it came from and stays in the review folder, never in the repository. Those maps
     * are kept out of training so the examples test the model on maps it has not seen.
     */
    @NotNull
    static Set<Integer> testExampleIds(@NotNull Path file) throws IOException {
        if (!Files.exists(file)) {
            return Set.of();
        }
        final Set<Integer> ids = new HashSet<>();
        new ObjectMapper().readTree(file.toFile()).properties().forEach(e -> ids.add(e.getValue().asInt()));
        return ids;
    }

    @NotNull
    static List<Item> load(@NotNull Path maps, @NotNull Set<Integer> testExamples) throws IOException {
        final ObjectMapper json = new ObjectMapper();
        final List<Item> items = new ArrayList<>();
        int skipped = 0;
        try (DirectoryStream<Path> labels = Files.newDirectoryStream(maps, "map-*.label.json")) {
            final List<Path> sorted = new ArrayList<>();
            labels.forEach(sorted::add);
            Collections.sort(sorted);
            for (Path labelFile : sorted) {
                final JsonNode label = json.readTree(labelFile.toFile());
                final int id = label.path("id").asInt();
                if (EXCLUDED.contains(id) || testExamples.contains(id)) {
                    continue;
                }
                final Path metaFile = maps.resolve("map-" + id + ".json"), xmlFile = maps.resolve("map-" + id + ".xml");
                if (!Files.exists(metaFile) || !Files.exists(xmlFile)) {
                    skipped++;
                    continue;
                }
                final JsonNode meta = json.readTree(metaFile.toFile());
                final MapModel model;
                try {
                    model = MindmapParser.parseXml(Files.readString(xmlFile));
                } catch (Exception e) {
                    skipped++;
                    continue;
                }
                final String[] tokens = SpamTextFeatures.tokens(text(meta, "title"), text(meta, "description"), model);
                items.add(new Item(id, label.path("verdict").asText(), label.path("subtype").asText(),
                        "high".equals(label.path("confidence").asText()),
                        meta.path("detector").path("markedAsSpam").asBoolean(false), group(meta), tokens));
            }
        }
        if (skipped > 0) {
            System.err.printf("Skipped %d labeled maps without readable content%n", skipped);
        }
        return items;
    }

    @Nullable
    private static String text(@NotNull JsonNode node, @NotNull String field) {
        final JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    @NotNull
    static String group(@NotNull JsonNode meta) {
        final String domain = meta.path("createdByDomain").asText("").toLowerCase(Locale.ROOT);
        if (domain.isEmpty() || COMMON_PROVIDER.matcher(domain).find()) {
            return "user:" + meta.path("createdById").asText();
        }
        return "domain:" + domain;
    }

    /**
     * Assigns whole groups to the sets, keeping each verdict near 70/15/15. Groups that share a text are merged
     * first, so the same map copied by several accounts never lands in two sets.
     */
    @NotNull
    static Map<String, Split> split(@NotNull List<Item> items, long seed) {
        final Map<String, String> parent = new HashMap<>();
        final Map<String, String> byText = new HashMap<>();
        for (Item item : items) {
            final StringBuilder text = new StringBuilder();
            for (String t : item.tokens()) {
                if (!t.startsWith("__")) text.append(t).append(' ');
            }
            final String other = byText.putIfAbsent(text.toString(), item.group());
            if (other != null) {
                parent.put(root(parent, item.group()), root(parent, other));
            }
        }
        final Map<String, List<Item>> groups = new LinkedHashMap<>();
        for (Item item : items) {
            groups.computeIfAbsent(root(parent, item.group()), k -> new ArrayList<>()).add(item);
        }

        final Random random = new Random(seed);
        final List<String> keys = new ArrayList<>(new TreeMap<>(groups).keySet());
        Collections.shuffle(keys, random);
        keys.sort(Comparator.comparingInt(k -> -groups.get(k).size()));
        final int totalSpam = count(items), totalLegit = items.size() - totalSpam;
        final int[][] filled = new int[3][2];
        final Map<String, Split> rootSplit = new HashMap<>();
        for (String key : keys) {
            final int spam = count(groups.get(key)), legit = groups.get(key).size() - spam;
            Split best = null;
            double bestDeficit = -Double.MAX_VALUE;
            for (Split s : Split.values()) {
                final int i = s.ordinal();
                final double deficit = (TRAIN_SHARE[i] * totalSpam - filled[i][0] - spam) * (spam > 0 ? 1 : 0)
                        + (TRAIN_SHARE[i] * totalLegit - filled[i][1] - legit) * (legit > 0 ? 1 : 0);
                final double d = deficit / Math.max(1, spam + legit) + random.nextDouble() * 1e-6;
                if (d > bestDeficit) {
                    bestDeficit = d;
                    best = s;
                }
            }
            filled[best.ordinal()][0] += spam;
            filled[best.ordinal()][1] += legit;
            rootSplit.put(key, best);
        }
        final Map<String, Split> result = new HashMap<>();
        for (Item item : items) {
            result.put(item.group(), rootSplit.get(root(parent, item.group())));
        }
        return result;
    }

    private static String root(Map<String, String> parent, String key) {
        String k = key;
        while (parent.containsKey(k) && !parent.get(k).equals(k)) {
            k = parent.get(k);
        }
        return k;
    }

    /**
     * Maxent only: it won the earlier comparisons with perceptron and naive Bayes, and the other algorithms are
     * optional OpenNLP modules that the application would also need at run time to load the model.
     */
    @NotNull
    static List<Config> grid() {
        final List<Config> grid = new ArrayList<>();
        for (boolean pairs : new boolean[]{false, true}) {
            for (int cutoff : new int[]{1, 2, 3}) {
                grid.add(new Config("MAXENT", 100, cutoff, pairs));
                grid.add(new Config("MAXENT", 300, cutoff, pairs));
            }
        }
        return grid;
    }

    @NotNull
    static DoccatModel train(@NotNull List<Item> items, @NotNull Config config) throws IOException {
        final TrainingParameters params = new TrainingParameters();
        params.put(TrainingParameters.ALGORITHM_PARAM, config.algorithm());
        params.put(TrainingParameters.ITERATIONS_PARAM, config.iterations());
        params.put(TrainingParameters.CUTOFF_PARAM, config.cutoff());
        final FeatureGenerator[] features = config.pairs()
                ? new FeatureGenerator[]{new BagOfWordsFeatureGenerator(), new NGramFeatureGenerator(2, 2)}
                : new FeatureGenerator[]{new BagOfWordsFeatureGenerator()};
        final ObjectStream<DocumentSample> samples = new ObjectStream<>() {
            private int i = 0;

            @Override
            public DocumentSample read() {
                return i < items.size() ? new DocumentSample(items.get(i).verdict(), items.get(i++).tokens()) : null;
            }

            @Override
            public void reset() {
                i = 0;
            }
        };
        return DocumentCategorizerME.train("x-unspecified", samples, params, new DoccatFactory(features));
    }

    @NotNull
    static double[] probabilities(@NotNull DoccatModel model, @NotNull List<Item> items) {
        final DocumentCategorizerME categorizer = new DocumentCategorizerME(model);
        final int spam = categorizer.getIndex(NlpSpamStrategy.SPAM);
        final double[] p = new double[items.size()];
        for (int i = 0; i < items.size(); i++) {
            p[i] = categorizer.categorize(items.get(i).tokens())[spam];
        }
        return p;
    }

    @NotNull
    static Score score(@NotNull List<Item> items, @NotNull double[] p, double threshold) {
        int tp = 0, fp = 0, fn = 0, tn = 0;
        for (int i = 0; i < items.size(); i++) {
            final boolean truth = items.get(i).spam(), predicted = p[i] >= threshold;
            if (truth && predicted) tp++;
            else if (predicted) fp++;
            else if (truth) fn++;
            else tn++;
        }
        return new Score(tp, fp, fn, tn);
    }

    static double bestThreshold(@NotNull List<Item> items, @NotNull double[] p) {
        double best = 0.5, bestF1 = -1;
        for (int i = 5; i <= 95; i += 5) {
            final double f1 = score(items, p, i / 100.0).f1();
            if (f1 > bestF1 + 1e-9) {
                bestF1 = f1;
                best = i / 100.0;
            }
        }
        return best;
    }

    private static int count(@NotNull List<Item> items) {
        int n = 0;
        for (Item item : items) {
            if (item.spam()) n++;
        }
        return n;
    }

    @NotNull
    private static Map<String, String> parseArgs(@NotNull String[] args) {
        final Map<String, String> options = new HashMap<>();
        for (String arg : args) {
            if (arg.startsWith("--") && arg.contains("=")) {
                options.put(arg.substring(2, arg.indexOf('=')), arg.substring(arg.indexOf('=') + 1));
            } else {
                throw new IllegalArgumentException("Unknown argument " + arg + " (use --data=, --out=, --seed=)");
            }
        }
        return options;
    }
}
