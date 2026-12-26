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

import com.wisemapping.model.SpamStrategyType;
import jakarta.annotation.PostConstruct;
import opennlp.tools.doccat.DoccatModel;
import opennlp.tools.doccat.DocumentCategorizerME;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Properties;

/**
 * Flags a map as spam when the classifier trained on labeled maps ({@link SpamModelTrainer}) gives it a spam
 * probability at or above the threshold. The model and its threshold ship in the jar
 * ({@code spam/spam-model.bin} and {@code spam/spam-model.properties}); both can be overridden in
 * {@code app.batch.spam-detection.classifier}.
 */
@Component
public class NlpSpamStrategy implements SpamDetectionStrategy {

    private static final Logger logger = LoggerFactory.getLogger(NlpSpamStrategy.class);
    static final String SPAM = "spam";

    @Value("${app.batch.spam-detection.classifier.model:classpath:spam/spam-model.bin}")
    private Resource modelResource;

    @Value("${app.batch.spam-detection.classifier.metadata:classpath:spam/spam-model.properties}")
    private Resource metadataResource;

    // Empty: use the threshold chosen at training time, stored next to the model.
    @Value("${app.batch.spam-detection.classifier.threshold:}")
    private String thresholdOverride;

    private DoccatModel model;
    private double threshold;
    private int spamIndex;

    @PostConstruct
    void load() throws IOException {
        try (InputStream in = modelResource.getInputStream()) {
            model = new DoccatModel(in);
        }
        spamIndex = new DocumentCategorizerME(model).getIndex(SPAM);
        if (spamIndex < 0) {
            throw new IllegalStateException("Spam model " + modelResource + " has no '" + SPAM + "' category");
        }
        threshold = resolveThreshold(thresholdOverride, metadataResource);
        logger.info("Spam classifier loaded from {} with threshold {}", modelResource, threshold);
    }

    static double resolveThreshold(@Nullable String override, @NotNull Resource metadata) throws IOException {
        if (override != null && !override.isBlank()) {
            return Double.parseDouble(override.trim());
        }
        final Properties props = new Properties();
        if (metadata.exists()) {
            try (InputStream in = metadata.getInputStream()) {
                props.load(in);
            }
        }
        return Double.parseDouble(props.getProperty("threshold", "0.5"));
    }

    @Override
    public SpamDetectionResult detectSpam(SpamDetectionContext context) {
        if (context == null) {
            return SpamDetectionResult.notSpam();
        }
        final double probability = spamProbability(
                SpamTextFeatures.tokens(context.getTitle(), context.getDescription(), context.getMapModel()));
        if (probability >= threshold) {
            return SpamDetectionResult.spam("Classified as spam by the content model",
                    String.format(Locale.ROOT, "spam probability %.3f (threshold %.2f)", probability, threshold),
                    getType());
        }
        return SpamDetectionResult.notSpam();
    }

    /**
     * The model's spam probability for a map's tokens, from 0 to 1.
     */
    public double spamProbability(@NotNull String[] tokens) {
        // DocumentCategorizerME is not thread-safe and cheap to create: one per call.
        return new DocumentCategorizerME(model).categorize(tokens)[spamIndex];
    }

    public double getThreshold() {
        return threshold;
    }

    @Override
    public SpamStrategyType getType() {
        return SpamStrategyType.NLP_CLASSIFIER;
    }
}
