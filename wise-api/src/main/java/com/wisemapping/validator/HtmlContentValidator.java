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
import com.wisemapping.mindmap.MapDocuments;
import com.wisemapping.mindmap.utils.MindmapUtils;
import com.wisemapping.mindmap.parser.MindmapParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.parser.Parser;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.io.UnsupportedEncodingException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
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
        final String xml;
        try {
            xml = mindmap.getXmlStr();
        } catch (UnsupportedEncodingException e) {
            throw new HtmlContentValidationException("Error validating HTML content: " + e.getMessage(), "UNKNOWN");
        }
        if (!xml.isBlank()) {
            validateContent(mindmap.getId(), xml);
        }
    }

    /**
     * All that the document of a map must fulfil to be saved. To be called before it is set on the map, which is
     * a managed entity: a document that is refused later may have been written already.
     *
     * @param mapId only for the log
     * @throws WiseMappingException if validation fails
     */
    public void validateMapXml(int mapId, @Nullable String xml) throws WiseMappingException {
        com.wisemapping.model.MindmapUtils.verifyMindmap(xml);
        validateContent(mapId, Objects.requireNonNull(xml));
    }

    private void validateContent(int mapId, @NotNull String xml) throws WiseMappingException {
        try {
            final MindmapUtils.NoteValidationResult validationResult = MindmapUtils.validateNoteContentLength(xml,
                    maxNoteLength);
            if (!validationResult.isValid()) {
                String errorMessage = String.format(
                        "Note content exceeds maximum length of %d characters. %s",
                        maxNoteLength,
                        validationResult.getViolationDetails());
                logger.warn("HTML content validation failed for mindmap {}: {}", mapId, errorMessage);
                throw new HtmlContentValidationException(errorMessage, "LENGTH");
            }
            validateHtmlSecurity(xml);
        } catch (HtmlContentValidationException e) {
            throw e;
        } catch (Exception e) {
            logger.warn("Error validating HTML content for mindmap {}: {}", mapId, e.getMessage());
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
     * Gets the specific dangerous HTML pattern found in the document of a map. Regular links are allowed, on the
     * topics and in the notes.
     *
     * @param xml The XML content to check
     * @return String describing the dangerous pattern found, or null if none found
     */
    @Nullable
    private String getDangerousHtmlPattern(@NotNull String xml) {
        final String written = findDangerousMarkup(xml);
        if (written != null) {
            return written;
        }
        final Element root;
        try {
            root = MapDocuments.newParser().parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            // Its notes can not be told from the rest: everything is checked as if it was one.
            return findDangerInUnreadable(xml);
        }
        return findDanger(root);
    }

    @Nullable
    private String findDangerInUnreadable(@NotNull String xml) {
        final String decoded = decodeReferences(xml);
        for (final String content : List.of(xml, decoded, unescape(decoded))) {
            final String danger = findDangerousMarkup(content);
            if (danger != null) {
                return danger;
            }
            final String url = normalizeForUrlCheck(content.toLowerCase(Locale.ROOT));
            for (final String scheme : SCRIPT_URL_SCHEMES) {
                if (url.contains(scheme)) {
                    return scriptUrl(scheme);
                }
            }
        }
        return SpamContentExtractor.hasExcessiveLinks(xml) ? EXCESSIVE_LINKS : null;
    }

    /** What the elements have once read: the text that a browser shows, whatever it is written like. */
    @Nullable
    private String findDanger(@NotNull Element root) {
        final NodeList elements = root.getOwnerDocument().getElementsByTagName("*");
        for (int i = 0; i < elements.getLength(); i++) {
            final Element element = (Element) elements.item(i);
            final boolean isNote = element.getTagName().toLowerCase(Locale.ROOT).endsWith("note");
            String danger = findScriptUrl(element);
            if (danger == null && isNote) {
                danger = findDangerInNote(element.getTextContent());
            }
            if (danger == null && isNote && element.hasAttribute("text")) {
                // As the first versions wrote them. The editor still reads them, and does unescape() to them.
                danger = findDangerInNote(unescape(element.getAttribute("text")));
            }
            if (danger != null) {
                return danger;
            }
        }
        return null;
    }

    /** The texts of the map are only shown: "JavaScript: basics" is a title like any other. The rest may be opened. */
    @Nullable
    private static String findScriptUrl(@NotNull Element element) {
        final NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            final Node attribute = attributes.item(i);
            if (!SHOWN_ATTRIBUTES.contains(attribute.getNodeName())) {
                final String scheme = schemeOf(attribute.getNodeValue());
                if (scheme != null) {
                    return scriptUrl(scheme);
                }
            }
        }
        return null;
    }

    @Nullable
    private static String findDangerInNote(@Nullable String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        final String markup = findDangerousMarkup(note);
        if (markup != null) {
            return markup;
        }
        final String lowerNote = note.toLowerCase(Locale.ROOT);
        final Matcher handler = EVENT_HANDLER_PATTERN.matcher(lowerNote);
        if (handler.find()) {
            return eventHandler(handler.group(1));
        }
        if (SpamContentExtractor.hasExcessiveLinks(note)) {
            return EXCESSIVE_LINKS;
        }
        final String scheme = findScriptUrlInHtml(note, lowerNote);
        return scheme == null ? null : scriptUrl(scheme);
    }

    /** Only in the attributes of the tags, where it can run. */
    @Nullable
    private static String findScriptUrlInHtml(@NotNull String html, @NotNull String lowerHtml) {
        if (html.indexOf('<') < 0) {
            return null;
        }
        for (final org.jsoup.nodes.Element element : Jsoup.parseBodyFragment(html).getAllElements()) {
            for (final Attribute attribute : element.attributes()) {
                final String value = normalizeForUrlCheck(attribute.getValue().toLowerCase(Locale.ROOT));
                final String scheme = LINK_ATTRIBUTES.contains(attribute.getKey().toLowerCase(Locale.ROOT))
                        ? schemeOf(value)
                        // Such as the address inside a style, or in the content of a <meta>.
                        : SCRIPT_URL_SCHEMES.stream().filter(value::contains).findFirst().orElse(null);
                if (scheme != null) {
                    return scheme;
                }
            }
        }
        // Another parser may see tags where jsoup does not.
        final Matcher matcher = SCRIPT_URL_IN_TAG.matcher(normalizeForUrlCheck(lowerHtml));
        return matcher.find() ? matcher.group(1) : null;
    }

    /** The script scheme that an address starts with, as a browser reads it. */
    @Nullable
    private static String schemeOf(@NotNull String url) {
        final String normalized = normalizeForUrlCheck(url.toLowerCase(Locale.ROOT));
        final String address = BEFORE_URL.matcher(normalized).replaceFirst("");
        return SCRIPT_URL_SCHEMES.stream().filter(address::startsWith).findFirst().orElse(null);
    }

    /** What no document may have, nor any note: tags and styles, wherever they are. */
    @Nullable
    private static String findDangerousMarkup(@NotNull String content) {
        final String lowerContent = content.toLowerCase(Locale.ROOT);

        // Forbidden tags, in any case and with or without a namespace prefix: <SCRIPT> and
        // <h:script xmlns:h="http://www.w3.org/1999/xhtml"> are scripts as much as <script>.
        final Matcher forbiddenTag = FORBIDDEN_TAG_PATTERN.matcher(lowerContent);
        if (forbiddenTag.find()) {
            final String tagName = forbiddenTag.group(1);
            return tagName + " tags (<" + tagName + ">) - these are not allowed";
        }

        // A map document never needs the XHTML or SVG vocabularies; declaring them is how markup
        // outside a note is made executable when the document is rendered.
        for (String namespace : ACTIVE_CONTENT_NAMESPACES) {
            if (lowerContent.contains(namespace)) {
                return "XHTML/SVG namespace (" + namespace + ") - these are not allowed";
            }
        }

        // Event handler attributes (onclick, onerror...) on the HTML inside notes.
        final Matcher cdata = CDATA_PATTERN.matcher(lowerContent);
        while (cdata.find()) {
            final Matcher handler = EVENT_HANDLER_PATTERN.matcher(cdata.group(1));
            if (handler.find()) {
                return eventHandler(handler.group(1));
            }
        }

        // Check for spam patterns defined in SpamContentExtractor
        for (Pattern pattern : SpamContentExtractor.HTML_SPAM_PATTERNS) {
            if (pattern.matcher(content).find()) {
                return "Spam pattern detected: " + pattern;
            }
        }
        return null;
    }

    @NotNull
    private static String eventHandler(@NotNull String name) {
        return "event handler attributes (" + name + ") - these are not allowed";
    }

    @NotNull
    private static String scriptUrl(@NotNull String scheme) {
        return scheme + " URLs - these can execute malicious code";
    }

    private static final String EXCESSIVE_LINKS = "Spam pattern detected: "
            + SpamContentExtractor.EXCESSIVE_LINKS_THRESHOLD + " or more links";
    /** The attributes of a map that are only shown. */
    private static final Set<String> SHOWN_ATTRIBUTES = Set.of("text", "name");
    /** The attributes of HTML that are an address, or a text: a script scheme does nothing in the middle of them. */
    private static final Set<String> LINK_ATTRIBUTES = Set.of("href", "src", "title", "alt");
    /** What a browser skips before an address, and the size before the one of the image of a topic. */
    private static final Pattern BEFORE_URL = Pattern.compile("^[\\x00-\\x20]*(?:\\d{1,9},\\d{1,9}:)?[\\x00-\\x20]*");
    private static final Pattern FORBIDDEN_TAG_PATTERN = Pattern.compile(
            "<\\s*/?\\s*(?:[a-z0-9_.-]{1,64}:)?(" + String.join("|", SpamContentExtractor.FORBIDDEN_TAGS) + ")(?![a-z0-9_.-])");
    private static final List<String> ACTIVE_CONTENT_NAMESPACES = List.of(
            "http://www.w3.org/1999/xhtml", "http://www.w3.org/2000/svg");
    // Each CDATA section is scanned once: the lazy group stops at its own "]]>".
    private static final Pattern CDATA_PATTERN = Pattern.compile("<!\\[cdata\\[(.*?)]]>", Pattern.DOTALL);
    // Inside a tag (after "<", before ">"): whitespace or "/", then on<event>=.
    private static final Pattern EVENT_HANDLER_PATTERN = Pattern.compile("<[^<>]*[\\s/\"'](on[a-z]{2,40})\\s*=");
    private static final List<String> SCRIPT_URL_SCHEMES = List.of("javascript:", "vbscript:", "data:text/html");
    private static final Pattern SCRIPT_URL_IN_TAG = Pattern.compile(
            "<[^<>]*[\\s/\"'][a-z:_-]{1,40}\\s*=[\\x00-\\x20\"'`]*(" + String.join("|", SCRIPT_URL_SCHEMES) + ")");
    private static final Pattern ESCAPED = Pattern.compile("%u([0-9a-fA-F]{4})|%([0-9a-fA-F]{2})");
    private static final Pattern NUMERIC_REFERENCE = Pattern.compile("&#(x[0-9a-f]{1,6}|[0-9]{1,7});?");

    /** {@code unescape()} of a browser. */
    @NotNull
    private static String unescape(@NotNull String text) {
        return ESCAPED.matcher(text).replaceAll(match -> {
            final String code = match.group(1) == null ? match.group(2) : match.group(1);
            return Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(code, 16)));
        });
    }

    /** What an XML parser does to a text. */
    @NotNull
    private static String decodeReferences(@NotNull String xml) {
        return Parser.unescapeEntities(xml, false);
    }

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
        String dangerousPattern = findDangerInNote(noteContent);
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
