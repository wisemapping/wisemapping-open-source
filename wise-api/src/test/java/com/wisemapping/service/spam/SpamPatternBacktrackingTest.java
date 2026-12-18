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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The spam patterns run on whatever a user saves, so a crafted map must not make them backtrack
 * for seconds. The inputs below took from 2 s (100 KB) to minutes (a few hundred bytes for the
 * former excessive-links pattern) before the patterns were bounded; they now take milliseconds.
 */
class SpamPatternBacktrackingTest {

    private static final Duration BUDGET = Duration.ofSeconds(2);
    private static final int SIZE = 200_000;

    @Test
    @DisplayName("Ten links, each closed, are excessive")
    void tenLinksAreExcessive() {
        assertTrue(SpamContentExtractor.hasExcessiveLinks("<p>x</p>" + "<a href=\"https://e.org\">e</a> ".repeat(10)));
        assertTrue(SpamContentExtractor.hasExcessiveLinks("<A class=x HREF='https://e.org'><b>e</b></A>".repeat(10)));
    }

    @Test
    @DisplayName("Nine links, anchors without href, or unclosed anchors are not excessive")
    void fewerOrIncompleteLinksAreNotExcessive() {
        assertFalse(SpamContentExtractor.hasExcessiveLinks("<a href=x>e</a>".repeat(9)));
        assertFalse(SpamContentExtractor.hasExcessiveLinks("<a name=x>e</a>".repeat(20)));
        assertFalse(SpamContentExtractor.hasExcessiveLinks("<a href=x>e".repeat(20)));
        assertFalse(SpamContentExtractor.hasExcessiveLinks(null));
    }

    @Test
    @DisplayName("The payload that hung the former excessive-links pattern is answered at once")
    void excessiveLinksPayloadIsLinear() {
        // 306 bytes of this shape took 16.7 s with (<a[^>]*href[^>]*>.*?</a>.*?){10,}
        final StringBuilder payload = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            payload.append("<a href=x>").append("</a>".repeat(20_000));
        }
        assertTimeout(BUDGET, () -> assertFalse(SpamContentExtractor.hasExcessiveLinks(payload.toString())));
        assertTimeout(BUDGET, () -> SpamContentExtractor.hasExcessiveLinks("<a x>".repeat(SIZE / 5)));
    }

    @Test
    @DisplayName("HTML spam patterns stay linear on repeated partial matches")
    void htmlSpamPatternsAreLinear() {
        for (String unit : List.of("color:white ", "color:#fff ", "<input ", "<meta ", "style='position:absolute ")) {
            assertLinear(SpamContentExtractor.HTML_SPAM_PATTERNS, unit);
        }
    }

    @Test
    @DisplayName("Service directory patterns stay linear on repeated partial matches")
    @SuppressWarnings("unchecked")
    void serviceDirectoryPatternsAreLinear() {
        final List<Pattern> patterns = (List<Pattern>) ReflectionTestUtils.getField(
                ServiceDirectorySpamStrategy.class, "CONTACT_PATTERNS");
        for (String unit : List.of("1 a ", "aa ", "a@a.", "1234 Aa ")) {
            assertLinear(patterns, unit);
        }
    }

    private static void assertLinear(List<Pattern> patterns, String unit) {
        final String input = unit.repeat(SIZE / unit.length());
        for (Pattern pattern : patterns) {
            assertTimeout(BUDGET, () -> {
                final Matcher matcher = pattern.matcher(input);
                while (matcher.find()) {
                    // count every match, as the strategies do
                }
            }, () -> "pattern backtracks on \"" + unit + "\"...: " + pattern.pattern());
        }
    }
}
