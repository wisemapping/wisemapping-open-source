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

import com.wisemapping.mindmap.model.MapModel;
import com.wisemapping.mindmap.model.Topic;
import com.wisemapping.mindmap.parser.MindmapParser;
import com.wisemapping.mindmap.utils.MindmapUtils;
import com.wisemapping.mindmap.utils.MindmapUtils.NoteValidationResult;
import com.wisemapping.model.Mindmap;
import org.jetbrains.annotations.Nullable;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared spam and HTML checks: the forbidden tags and hidden-content patterns used by
 * {@link HtmlContentStrategy} and the save-time validator, the exemption for educational email
 * domains, and the note length checks.
 */
@Component
public class SpamContentExtractor {
    private final static Logger logger = LoggerFactory.getLogger(SpamContentExtractor.class);

    @Value("${app.mindmap.note.max-length:10000}")
    private int maxNoteLength;

    /**
     * Set of forbidden HTML tags that serve as a strong indicator of spam or
     * security risk.
     * These tags are blocked by validation and flagged by spam detection.
     */
    public static final java.util.Set<String> FORBIDDEN_TAGS = java.util.Set.of(
            "script", "object", "iframe", "embed", "form", "input", "img");

    /**
     * Patterns that indicate HTML-based spam (not security threats).
     * These are used both for spam detection and for blocking content at save time.
     */
    public static final List<Pattern> HTML_SPAM_PATTERNS = java.util.Arrays.asList(
            // Hidden text patterns (commonly used to hide spam from users but not from
            // search engines)
            Pattern.compile("style\\s*=\\s*[\"']display\\s*:\\s*none[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("style\\s*=\\s*[\"']visibility\\s*:\\s*hidden[\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("style\\s*=\\s*[\"']position\\s*:\\s*absolute[^\"']*left\\s*:\\s*-[0-9]+px[\"']",
                    Pattern.CASE_INSENSITIVE),

            // These run on whole map documents (up to the request size), so every unbounded scan
            // must stop at a character that also starts the next candidate match: otherwise each
            // occurrence rescans to the end of the input and a crafted map costs minutes of CPU.

            // Suspicious color schemes (white text on white background)
            Pattern.compile("color\\s*:\\s*white[^;]{0,200}background\\s*:\\s*white", Pattern.CASE_INSENSITIVE),
            Pattern.compile("color\\s*:\\s*#fff[^;]{0,200}background\\s*:#fff", Pattern.CASE_INSENSITIVE),

            // Hidden input fields (potential form spam)
            Pattern.compile("<input[^<>]*type\\s*=\\s*[\"']hidden[\"'][^<>]*>", Pattern.CASE_INSENSITIVE),

            // Meta refresh redirects (common in spam)
            Pattern.compile("<meta[^<>]*http-equiv\\s*=\\s*[\"']refresh[\"'][^<>]*>", Pattern.CASE_INSENSITIVE));

    /** A note with this many links is treated as spam (see {@link #hasExcessiveLinks(String)}). */
    public static final int EXCESSIVE_LINKS_THRESHOLD = 10;

    /**
     * Whether the content holds at least {@link #EXCESSIVE_LINKS_THRESHOLD} links: an opening
     * {@code <a ...>} tag with {@code href}, each followed by a {@code </a>}. Same rule as the
     * former {@code (<a[^>]*href[^>]*>.*?</a>.*?){10,}} pattern, whose nested lazy groups made a
     * few hundred crafted bytes take minutes to reject; this scan reads each character once.
     */
    public static boolean hasExcessiveLinks(@Nullable String content) {
        if (content == null) {
            return false;
        }
        final String lower = content.toLowerCase(Locale.ROOT);
        int links = 0;
        int pos = 0;
        // Next "href" at or after the current tag, looked up again only once the scan passes it:
        // searching afresh per tag would rescan to the end when the content has no href at all.
        int href = -1;
        while (links < EXCESSIVE_LINKS_THRESHOLD) {
            final int open = lower.indexOf("<a", pos);
            if (open < 0) {
                break;
            }
            final int end = lower.indexOf('>', open + 2);
            if (end < 0) {
                break;
            }
            // Every "<a" before this '>' ends its tag at the same '>', so when the first one has
            // no href none of them does, and the scan can resume after the '>'.
            if (href != Integer.MAX_VALUE && href < open + 2) {
                href = lower.indexOf("href", open + 2);
                if (href < 0) {
                    href = Integer.MAX_VALUE;
                }
            }
            if (href > end) {
                pos = end + 1;
                continue;
            }
            final int close = lower.indexOf("</a>", end + 1);
            if (close < 0) {
                break;
            }
            links++;
            pos = close + 4;
        }
        return links >= EXCESSIVE_LINKS_THRESHOLD;
    }

    /**
     * Checks if the mindmap model contains HTML content in notes.
     * This is important for spam detection as HTML content can be used to hide spam
     * text.
     * 
     * @param mapModel The parsed mindmap model
     * @return true if HTML content is found in notes, false otherwise
     */
    public boolean hasHtmlContent(MapModel mapModel) {
        if (mapModel == null) {
            return false;
        }

        // Check all topics for HTML content in notes
        for (Topic topic : mapModel.getAllTopics()) {
            if (topic.getNote() != null && isHtmlContent(topic.getNote())) {
                return true;
            }
        }

        return false;
    }

    /**
     * Validates note content length for HTML notes.
     * 
     * @param mindmap   The mindmap to validate
     * @param maxLength Maximum allowed length for note content
     * @return Validation result with details about any violations
     */
    public NoteValidationResult validateNoteContentLength(Mindmap mindmap, int maxLength) {
        if (mindmap == null) {
            return new NoteValidationResult(true, "", 0, 0);
        }

        try {
            String xml = mindmap.getXmlStr();
            if (xml == null) {
                return new NoteValidationResult(true, "", 0, 0);
            }

            // Use the static mindmap parser
            return MindmapUtils.validateNoteContentLength(xml, maxLength);

        } catch (Exception e) {
            logger.warn("Error validating note content length for mindmap {}: {}", mindmap.getId(), e.getMessage());
            return new NoteValidationResult(false, "Error validating content: " + e.getMessage(), 0, 0);
        }
    }

    /**
     * Checks if the mindmap creator's email address belongs to an educational
     * institution.
     * This includes educational domains from all countries, such as:
     * - .edu (US)
     * - .edu.xx (many countries: .edu.au, .edu.br, .edu.uk, etc.)
     * - .ac.xx (academic domains: .ac.uk, .ac.jp, .ac.za, etc.)
     * - .sch.xx (school domains: .sch.uk, .sch.za, etc.)
     * - .university (generic TLD)
     * - .school (generic TLD)
     * 
     * Educational institutions are trusted and owners with these email domains are
     * very unlikely to be spammers.
     * 
     * @param mindmap The mindmap to check
     * @return true if the creator's email belongs to an educational institution,
     *         false otherwise
     */
    public boolean hasEduOrOrgEmail(Mindmap mindmap) {
        if (mindmap == null) {
            return false;
        }

        try {
            com.wisemapping.model.Account creator = mindmap.getCreator();
            if (creator == null) {
                return false;
            }

            String creatorEmail = creator.getEmail();
            if (creatorEmail == null || creatorEmail.trim().isEmpty()) {
                return false;
            }

            // Extract domain from creator's email (everything after @)
            String emailLower = creatorEmail.toLowerCase().trim();
            int atIndex = emailLower.indexOf('@');
            if (atIndex > 0 && atIndex < emailLower.length() - 1) {
                String domain = emailLower.substring(atIndex + 1);
                return isEducationalDomain(domain);
            }

            return false;
        } catch (Exception e) {
            logger.debug("Error checking creator's email domain for educational institution in mindmap {}: {}",
                    mindmap.getId(), e.getMessage());
            return false;
        }
    }

    /**
     * Checks if a domain belongs to an educational institution.
     * Supports international educational domain patterns from various countries.
     * 
     * @param domain The domain to check (e.g., "university.edu.au",
     *               "example.ac.uk")
     * @return true if the domain appears to be from an educational institution,
     *         false otherwise
     */
    private boolean isEducationalDomain(String domain) {
        if (domain == null || domain.isEmpty()) {
            return false;
        }

        String domainLower = domain.toLowerCase();

        // Check for generic educational TLDs
        if (domainLower.endsWith(".university") || domainLower.endsWith(".school")) {
            return true;
        }

        // Check for .edu (US) or .edu.xx (international educational domains)
        // Examples: .edu, .edu.au, .edu.br, .edu.uk, .edu.mx, etc.
        if (domainLower.contains(".edu")) {
            // Match .edu at the end or .edu. followed by country code
            if (domainLower.endsWith(".edu") || domainLower.matches(".*\\.edu\\.[a-z]{2,3}(\\.[a-z]{2})?$")) {
                return true;
            }
        }

        // Check for .ac.xx (academic domains used in many countries)
        // Examples: .ac.uk, .ac.jp, .ac.za, .ac.nz, .ac.in, etc.
        if (domainLower.matches(".*\\.ac\\.[a-z]{2,3}(\\.[a-z]{2})?$")) {
            return true;
        }

        // Check for .sch.xx (school domains used in some countries)
        // Examples: .sch.uk, .sch.za, etc.
        if (domainLower.matches(".*\\.sch\\.[a-z]{2,3}(\\.[a-z]{2})?$")) {
            return true;
        }

        return false;
    }

    /**
     * Counts the number of characters in a note, handling both HTML and plain text.
     * 
     * @param noteContent The note content to count
     * @return Character count information
     */
    public NoteCharacterCount countNoteCharacters(String noteContent) {
        if (noteContent == null || noteContent.trim().isEmpty()) {
            return new NoteCharacterCount(0, 0, false, maxNoteLength);
        }

        boolean isHtml = isHtmlContent(noteContent);
        int rawLength = noteContent.length();

        // For HTML content, also count the text content length
        int textLength = rawLength;
        if (isHtml) {
            String plainTextContent = MindmapParser.extractPlainTextContent(noteContent);
            textLength = plainTextContent.length();
        }

        // Use text content length for remaining chars calculation to align with
        // frontend
        int remainingChars = maxNoteLength - textLength;

        return new NoteCharacterCount(rawLength, textLength, isHtml, remainingChars, maxNoteLength);
    }

    /**
     * Gets the note character count for a given note content.
     * 
     * @param noteContent The note content
     * @return Character count information
     */
    public NoteCharacterCount getNoteCharacterCount(String noteContent) {
        return countNoteCharacters(noteContent);
    }

    /**
     * Checks if content contains HTML markup.
     * 
     * @param content The content to check
     * @return true if content contains HTML, false otherwise
     */
    public boolean isHtmlContent(String content) {
        if (content == null || content.trim().isEmpty()) {
            return false;
        }

        return content.contains("<") && content.contains(">") &&
                (content.contains("<p>") || content.contains("<div>") ||
                        content.contains("<span>") || content.contains("<a ") ||
                        content.contains("<script>") || content.contains("<iframe>") ||
                        content.contains("<img") || content.contains("<br") ||
                        content.contains("<strong>") || content.contains("<em>") ||
                        content.matches(".*<[a-zA-Z][a-zA-Z0-9]*[^>]*>.*"));
    }

    /**
     * Result class for note character counting.
     */
    public static class NoteCharacterCount {
        private final int rawLength;
        private final int textLength;
        private final boolean isHtml;
        private final int remainingChars;
        private final int maxLength;

        public NoteCharacterCount(int rawLength, int textLength, boolean isHtml, int remainingChars, int maxLength) {
            this.rawLength = rawLength;
            this.textLength = textLength;
            this.isHtml = isHtml;
            this.remainingChars = remainingChars;
            this.maxLength = maxLength;
        }

        public NoteCharacterCount(int rawLength, int textLength, boolean isHtml, int maxLength) {
            this.rawLength = rawLength;
            this.textLength = textLength;
            this.isHtml = isHtml;
            this.remainingChars = maxLength - rawLength;
            this.maxLength = maxLength;
        }

        public int getRawLength() {
            return rawLength;
        }

        public int getTextLength() {
            return textLength;
        }

        public boolean isHtml() {
            return isHtml;
        }

        public int getRemainingChars() {
            return remainingChars;
        }

        public int getMaxLength() {
            return maxLength;
        }

        public boolean isOverLimit() {
            return textLength > maxLength;
        }

        public double getUsagePercentage() {
            return maxLength > 0 ? (textLength / (double) maxLength) * 100.0 : 0.0;
        }
    }
}