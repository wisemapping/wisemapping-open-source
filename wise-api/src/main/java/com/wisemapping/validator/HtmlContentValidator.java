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

package com.wisemapping.validator;

import com.wisemapping.exceptions.HtmlContentValidationException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.Mindmap;
import com.wisemapping.service.spam.SpamContentExtractor;
import com.wisemapping.mindmap.utils.MindmapUtils;
import com.wisemapping.mindmap.parser.MindmapParser;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates HTML content in mindmap notes for security and length constraints.
 */
@Component
public class HtmlContentValidator {

    private final static Logger logger = LoggerFactory.getLogger(HtmlContentValidator.class);
    private final SpamContentExtractor contentExtractor;

    @Value("${app.mindmap.note.max-length:5000}")
    private int maxNoteLength;

    @Autowired
    public HtmlContentValidator(SpamContentExtractor contentExtractor) {
        this.contentExtractor = contentExtractor;
    }

    /**
     * Validates HTML content in mindmap notes.
     * 
     * @param mindmap The mindmap to validate
     * @throws WiseMappingException if validation fails
     */
    public void validateHtmlContent(Mindmap mindmap) throws WiseMappingException {
        if (mindmap == null) {
            return;
        }

        try {
            String xml = mindmap.getXmlStr();
            if (xml == null || xml.trim().isEmpty()) {
                return;
            }

            // Validate note content length
            MindmapUtils.NoteValidationResult validationResult = contentExtractor.validateNoteContentLength(mindmap,
                    maxNoteLength);

            if (!validationResult.isValid()) {
                String errorMessage = String.format(
                        "Note content exceeds maximum length of %d characters. %s",
                        maxNoteLength,
                        validationResult.getViolationDetails());
                logger.warn("HTML content validation failed for mindmap {}: {}", mindmap.getId(), errorMessage);
                throw new HtmlContentValidationException(errorMessage, "LENGTH");
            }

            // Additional security validations can be added here
            validateHtmlSecurity(xml);

        } catch (HtmlContentValidationException e) {
            throw e;
        } catch (Exception e) {
            logger.warn("Error validating HTML content for mindmap {}: {}", mindmap.getId(), e.getMessage());
            throw new HtmlContentValidationException("Error validating HTML content: " + e.getMessage(), "UNKNOWN");
        }
    }

    /**
     * Validates HTML content for security issues.
     * 
     * @param xml The XML content to validate
     * @throws HtmlContentValidationException if security issues are found
     */
    private void validateHtmlSecurity(String xml) throws HtmlContentValidationException {
        // Check for dangerous HTML patterns
        String dangerousPattern = getDangerousHtmlPattern(xml);
        if (dangerousPattern != null) {
            String errorMessage = String.format(
                    "HTML content contains potentially dangerous patterns: %s. " +
                            "This content is blocked for security reasons. Please remove or modify the content and try again.",
                    dangerousPattern);
            logger.warn("HTML security validation failed: {}", dangerousPattern);
            throw new HtmlContentValidationException(errorMessage, "SECURITY", dangerousPattern);
        }
    }

    /**
     * Gets the specific dangerous HTML pattern found in the XML content.
     * URLs are allowed since mindmaps can contain legitimate links on nodes.
     * 
     * @param xml The XML content to check
     * @return String describing the dangerous pattern found, or null if none found
     */
    private String getDangerousHtmlPattern(String xml) {
        if (xml == null || xml.isEmpty()) {
            return null;
        }

        final String lowerXml = xml.toLowerCase(Locale.ROOT);

        // Forbidden tags, in any case and with or without a namespace prefix: <SCRIPT> and
        // <h:script xmlns:h="http://www.w3.org/1999/xhtml"> are scripts as much as <script>.
        final Matcher forbiddenTag = FORBIDDEN_TAG_PATTERN.matcher(lowerXml);
        if (forbiddenTag.find()) {
            final String tagName = forbiddenTag.group(1);
            return tagName + " tags (<" + tagName + ">) - these are not allowed";
        }

        // A map document never needs the XHTML or SVG vocabularies; declaring them is how markup
        // outside a note is made executable when the document is rendered.
        for (String namespace : ACTIVE_CONTENT_NAMESPACES) {
            if (lowerXml.contains(namespace)) {
                return "XHTML/SVG namespace (" + namespace + ") - these are not allowed";
            }
        }

        // Event handler attributes (onclick, onerror...) on the HTML inside notes.
        final Matcher cdata = CDATA_PATTERN.matcher(lowerXml);
        while (cdata.find()) {
            final Matcher handler = EVENT_HANDLER_PATTERN.matcher(cdata.group(1));
            if (handler.find()) {
                return "event handler attributes (" + handler.group(1) + ") - these are not allowed";
            }
        }

        // Check for spam patterns defined in SpamContentExtractor
        for (java.util.regex.Pattern pattern : SpamContentExtractor.HTML_SPAM_PATTERNS) {
            if (pattern.matcher(xml).find()) {
                return "Spam pattern detected: " + pattern.toString();
            }
        }
        if (SpamContentExtractor.hasExcessiveLinks(xml)) {
            return "Spam pattern detected: " + SpamContentExtractor.EXCESSIVE_LINKS_THRESHOLD + " or more links";
        }

        // Script URLs, also when hidden behind character references or whitespace that the
        // XML and HTML parsers remove: java&#115;cript:, java&amp;#x73;cript:, java\tscript:
        final String url = normalizeForUrlCheck(lowerXml);
        for (String scheme : SCRIPT_URL_SCHEMES) {
            if (url.contains(scheme)) {
                return scheme + " URLs - these can execute malicious code";
            }
        }

        // Note: Regular URLs (http://, https://, etc.) are allowed
        // as mindmaps can legitimately contain links on nodes

        return null;
    }

    private static final Pattern FORBIDDEN_TAG_PATTERN = Pattern.compile(
            "<\\s*/?\\s*(?:[a-z0-9_.-]{1,64}:)?(" + String.join("|", SpamContentExtractor.FORBIDDEN_TAGS) + ")(?![a-z0-9_.-])");
    private static final List<String> ACTIVE_CONTENT_NAMESPACES = List.of(
            "http://www.w3.org/1999/xhtml", "http://www.w3.org/2000/svg");
    // Each CDATA section is scanned once: the lazy group stops at its own "]]>".
    private static final Pattern CDATA_PATTERN = Pattern.compile("<!\\[cdata\\[(.*?)]]>", Pattern.DOTALL);
    // Inside a tag (after "<", before ">"): whitespace or "/", then on<event>=.
    private static final Pattern EVENT_HANDLER_PATTERN = Pattern.compile("<[^<>]*[\\s/\"'](on[a-z]{2,40})\\s*=");
    private static final List<String> SCRIPT_URL_SCHEMES = List.of("javascript:", "vbscript:", "data:text/html");
    private static final Pattern NUMERIC_REFERENCE = Pattern.compile("&#(x[0-9a-f]{1,6}|[0-9]{1,7});?");

    /**
     * Decodes the character references the XML parser and then the HTML parser would resolve
     * (twice, for a note's HTML escaped inside the XML) and drops the tabs and line breaks that
     * browsers remove from a URL. Spaces are kept: "Java Script: basics" is not a script URL.
     */
    static String normalizeForUrlCheck(String lowerXml) {
        String result = lowerXml;
        for (int pass = 0; pass < 2 && result.indexOf('&') >= 0; pass++) {
            result = result.replace("&amp;", "&").replace("&colon;", ":")
                    .replace("&tab;", "\t").replace("&newline;", "\n");
            result = NUMERIC_REFERENCE.matcher(result).replaceAll(match -> {
                final String ref = match.group(1);
                try {
                    final int codePoint = ref.charAt(0) == 'x'
                            ? Integer.parseInt(ref.substring(1), 16)
                            : Integer.parseInt(ref);
                    return Matcher.quoteReplacement(Character.isValidCodePoint(codePoint)
                            ? new String(Character.toChars(codePoint)).toLowerCase(Locale.ROOT)
                            : "");
                } catch (NumberFormatException e) {
                    return "";
                }
            });
        }
        final StringBuilder compact = new StringBuilder(result.length());
        for (int i = 0; i < result.length(); i++) {
            final char c = result.charAt(i);
            if (c != '\t' && c != '\n' && c != '\r') {
                compact.append(c);
            }
        }
        return compact.toString();
    }

    /**
     * Validates a single note content string.
     * 
     * @param noteContent The note content to validate
     * @throws HtmlContentValidationException if validation fails
     */
    public void validateNoteContent(String noteContent) throws HtmlContentValidationException {
        if (noteContent == null || noteContent.trim().isEmpty()) {
            return;
        }

        // Check length - use text content length to align with frontend
        int contentLength = noteContent.length();
        if (contentExtractor.isHtmlContent(noteContent)) {
            // For HTML content, count characters in the text content (stripped of HTML
            // tags)
            String plainTextContent = MindmapParser.extractPlainTextContent(noteContent);
            contentLength = plainTextContent.length();
        }

        if (contentLength > maxNoteLength) {
            String errorMessage = String.format(
                    "Note content exceeds maximum length of %d characters (found %d characters). " +
                            "Please shorten the content and try again.",
                    maxNoteLength, contentLength);
            logger.warn("Note content length validation failed: {} characters (max: {})",
                    contentLength, maxNoteLength);
            throw new HtmlContentValidationException(errorMessage, "LENGTH",
                    String.format("%d characters (limit: %d)", contentLength, maxNoteLength));
        }

        // Check for dangerous patterns
        String dangerousPattern = getDangerousHtmlPattern(noteContent);
        if (dangerousPattern != null) {
            String errorMessage = String.format(
                    "Note content contains potentially dangerous HTML patterns: %s. " +
                            "This content is blocked for security reasons. Please remove or modify the content and try again.",
                    dangerousPattern);
            logger.warn("Note content security validation failed: {}", dangerousPattern);
            throw new HtmlContentValidationException(errorMessage, "SECURITY", dangerousPattern);
        }
    }
}
