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


package com.wisemapping.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The messages with arguments show them, in every language. {@link MessageFormat} takes what is between single
 * quotes as text, so {@code <a href='{0}'>} gave a link to "{0}", and one apostrophe hid the arguments after it.
 */
class MessageArgumentsTest {
    private static final Path BUNDLES = Path.of("src/main/resources");
    private static final Pattern ARGUMENT = Pattern.compile("\\{(\\d)}");
    private static final Object[] VALUES = {"<first>", "<second>"};

    @Test
    void everyArgumentReachesTheMessage() throws IOException {
        final List<Path> bundles;
        try (Stream<Path> files = Files.list(BUNDLES)) {
            bundles = files.filter(file -> file.getFileName().toString().matches("messages.*\\.properties")).toList();
        }
        assertTrue(bundles.size() > 10, "the bundles were not found: " + bundles);

        final List<String> broken = new ArrayList<>();
        for (final Path bundle : bundles) {
            final Properties messages = new Properties();
            try (var reader = Files.newBufferedReader(bundle, StandardCharsets.UTF_8)) {
                messages.load(reader);
            }
            for (final String key : messages.stringPropertyNames()) {
                final String pattern = messages.getProperty(key);
                if (!ARGUMENT.matcher(pattern).find()) {
                    continue; // Shown as it is written.
                }
                // What it says, with a doubled apostrophe as the one that is shown.
                final String expected = ARGUMENT.matcher(pattern.replace("''", "'"))
                        .replaceAll(match -> (String) VALUES[Integer.parseInt(match.group(1))]);
                if (!expected.equals(new MessageFormat(pattern).format(VALUES))) {
                    broken.add(bundle.getFileName() + " " + key);
                }
            }
        }
        assertEquals(List.of(), broken);
    }
}
