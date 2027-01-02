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

package com.wisemapping.mindmap.live;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wisemapping.mindmap.MapDocuments;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the document of a map: {@code loadFromDom} of XMLSerializerTango.ts, and Pela2TangoMigrator.ts for the
 * maps of the version before. What is not valid is left out in the same way.
 */
final class MindmapReader {
    /** The version maps are saved with. */
    static final String VERSION = "tango";
    static final String IMAGE_SHAPE = "image";
    static final String STICKY_NOTE = "sticky";

    private static final String PREVIOUS_VERSION = "pela";
    private static final Set<String> THEMES = Set.of("classic", "prism", "robot", "sunrise", "ocean", "aurora",
            "retro");
    private static final Set<String> LAYOUTS =
            Set.of(LiveMindmap.MINDMAP_LAYOUT, "tree", "list", "timeline", "fishbone");
    private static final Set<String> PATTERNS = Set.of("solid", "grid", "dots");
    private static final Set<String> SHAPES = Set.of("rectangle", "rounded rectangle", "elipse", "line", "none",
            IMAGE_SHAPE);
    private static final Set<String> FONT_WEIGHTS = Set.of("bold", "normal", "600");
    private static final Set<String> FONT_STYLES = Set.of("italic", "normal");
    private static final Set<String> STROKES = Set.of("solid", "dashed", "dotted");
    private static final String DEFAULT_STROKE = "dashed";
    /** The last LineType. */
    private static final long LAST_LINE = 8;
    /** The widths a text may wrap at: textWidth.ts. */
    private static final long MIN_TEXT_WIDTH = 40;
    private static final long MAX_TEXT_WIDTH = 1000;
    private static final Set<Integer> TASK_STEPS = Set.of(0, 10, 20, 25, 30, 40, 50, 60, 70, 75, 80, 90, 100);

    private static final Pattern INTEGER = Pattern.compile("^[\\s\\u00a0\\ufeff]*([+-]?\\d{1,15})(?!\\d)");
    private static final Pattern TASK_ICON = Pattern.compile("task_(\\d{1,9})");
    private static final Pattern ESCAPED = Pattern.compile("%u([0-9a-fA-F]{4})|%([0-9a-fA-F]{2})");
    private static final Map<String, String> ICON_TO_EMOJI = loadEmojis();

    private final LiveMindmap mindmap;
    private final Set<Long> documentIds = new HashSet<>();
    private final Set<Long> usedIds = new HashSet<>();
    private long lastId;

    MindmapReader(@NotNull String id) {
        this.mindmap = new LiveMindmap(id);
    }

    /** iconToEmoji.json: the icons that no longer exist. */
    @NotNull
    private static Map<String, String> loadEmojis() {
        try (InputStream in = MindmapReader.class.getResourceAsStream("/mindmap/iconToEmoji.json")) {
            return new ObjectMapper().readValue(in, new TypeReference<>() {
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @NotNull
    LiveMindmap read(@NotNull String xml) throws UnsupportedMapException {
        final Element root = parseXml(xml);
        final String version = root.getAttribute("version");
        if (!"map".equals(root.getTagName())) {
            throw new UnsupportedMapException("Not a map document: " + root.getTagName());
        }
        if (!VERSION.equals(version) && !PREVIOUS_VERSION.equals(version)) {
            throw new UnsupportedMapException("Unsupported version: '" + version + "'");
        }
        try {
            readStyle(root);
            readTopics(root);
            readRelationships(root);
            readStickyNotes(root);
        } catch (IllegalArgumentException e) {
            throw new UnsupportedMapException("Damaged map: " + e.getMessage(), e);
        }
        if (VERSION.equals(version)) {
            mindmap.branches().forEach(branch -> fixMissingPositions(branch, new LiveTopic.Position(0, 0)));
        } else {
            migratePrevious();
        }
        return mindmap;
    }

    @NotNull
    private static Element parseXml(@NotNull String xml) throws UnsupportedMapException {
        try {
            return MapDocuments.newParser().parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new UnsupportedMapException("Not an XML document: " + e.getMessage(), e);
        }
    }

    private void readStyle(@NotNull Element root) {
        final String theme = root.getAttribute("theme");
        if ("dark-prism".equals(theme)) {
            mindmap.setTheme("prism");
        } else if (THEMES.contains(theme)) {
            mindmap.setTheme(theme);
        }
        final String layout = root.getAttribute("layout");
        if (LAYOUTS.contains(layout)) {
            mindmap.setLayout(layout);
        }
        final String pattern = root.getAttribute("backgroundPattern");
        if (PATTERNS.contains(pattern)) {
            mindmap.setCanvasStyle(new CanvasStyle(attribute(root, "backgroundColor"), pattern,
                    parseInt(attribute(root, "backgroundGridSize")), attribute(root, "backgroundGridColor")));
        }
        mindmap.setTasksToCentral("true".equals(root.getAttribute("tasksToCentral")));
    }

    private void readTopics(@NotNull Element root) {
        final NodeList all = root.getElementsByTagName("topic");
        for (int i = 0; i < all.getLength(); i++) {
            final Long id = parseInt(((Element) all.item(i)).getAttribute("id"));
            if (id != null) {
                documentIds.add(id);
            }
        }
        elementsOf(root).stream()
                .filter(element -> "topic".equals(element.getTagName()))
                .forEach(element -> mindmap.addBranch(readTopic(element)));
    }

    /** A missing or repeated id gets a new one, that no topic of the document has. */
    private long idOf(@NotNull Element element) {
        final Long written = parseInt(element.getAttribute("id"));
        long id;
        if (written == null || usedIds.contains(written)) {
            do {
                lastId++;
                id = lastId;
            } while (documentIds.contains(id) || usedIds.contains(id));
        } else {
            id = written;
            lastId = Math.max(lastId, id);
        }
        usedIds.add(id);
        return id;
    }

    @NotNull
    private LiveTopic readTopic(@NotNull Element element) {
        final LiveTopic topic = new LiveTopic(idOf(element), element.hasAttribute("central"));
        putText(topic, ContentKey.TEXT, element.getAttribute("text"));
        readFont(topic, element.getAttribute("fontStyle"));
        readShape(topic, element);
        putText(topic, ContentKey.IMAGE_EMOJI, element.getAttribute("imageEmoji"));
        putText(topic, ContentKey.IMAGE_GALLERY, element.getAttribute("imageGallery").toLowerCase(Locale.ROOT));
        putText(topic, ContentKey.BACKGROUND_COLOR, element.getAttribute("bgColor"));
        final Long line = parseInt(element.getAttribute("connStyle"));
        if (line != null && line >= 0 && line <= LAST_LINE) {
            topic.put(ContentKey.CONNECTION_STYLE, line);
        }
        putText(topic, ContentKey.CONNECTION_COLOR, element.getAttribute("connColor"));
        final Long textWidth = parseInt(element.getAttribute("textWidth"));
        if (textWidth != null && textWidth >= MIN_TEXT_WIDTH && textWidth <= MAX_TEXT_WIDTH) {
            topic.put(ContentKey.TEXT_WIDTH, textWidth);
        }
        putText(topic, ContentKey.BORDER_COLOR, element.getAttribute("brColor"));
        putKnown(topic, ContentKey.BORDER_STYLE, element.getAttribute("brStyle"), STROKES);
        putKnown(topic, ContentKey.BOUNDARY_STYLE, element.getAttribute("boundary"), STROKES);
        putText(topic, ContentKey.BOUNDARY_COLOR, element.getAttribute("boundaryColor"));
        putText(topic, ContentKey.BOUNDARY_TEXT, element.getAttribute("boundaryText"));
        topic.setOrder(parseInt(element.getAttribute("order")));
        // Some maps were saved with the central topic collapsed.
        topic.setCollapsed(!topic.isCentral() && "true".equals(element.getAttribute("shrink")));
        final String[] position = element.getAttribute("position").split(",", -1);
        final Long x = parseInt(position[0]);
        final Long y = position.length > 1 ? parseInt(position[1]) : null;
        if (x != null && y != null) {
            topic.setPosition(new LiveTopic.Position(x, y));
        }
        topic.put(ContentKey.METADATA, attribute(element, "metadata"));

        elementsOf(element).forEach(child -> readContent(topic, child));
        if (!topic.isCentral()) {
            // Some maps were saved with holes.
            topic.children().sort(Comparator.comparingLong(LiveTopic::orderOrZero));
            for (int i = 0; i < topic.children().size(); i++) {
                topic.children().get(i).setOrder((long) i);
            }
        }
        return topic;
    }

    private void readContent(@NotNull LiveTopic topic, @NotNull Element child) {
        final String type = child.getTagName();
        if ("topic".equals(type)) {
            topic.append(readTopic(child));
        } else if (LiveFeature.isSupported(type)) {
            readFeature(topic, child);
        } else if ("text".equals(type)) {
            final String text = characters(child);
            topic.put(ContentKey.TEXT, text == null ? "" : text);
        }
    }

    private static void readFeature(@NotNull LiveTopic topic, @NotNull Element element) {
        final String type = element.getTagName();
        final Map<String, String> attributes = new HashMap<>();
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            final Node attribute = element.getAttributes().item(i);
            attributes.put(attribute.getNodeName(), attribute.getNodeValue());
        }
        final String written = element.getAttribute("text");
        final String text = written.isEmpty() ? characters(element) : unescape(written);
        attributes.put("text", text == null || text.isEmpty() ? " " : text);

        final boolean isIcon = LiveFeature.ICON.equals(type);
        final String icon = element.getAttribute("id");
        final Integer progress = isIcon ? progressOf(icon) : null;
        if (progress != null || LiveFeature.TASK.equals(type)) {
            // One per topic. The progress of a task was an icon before tasks existed.
            if (!topic.hasFeature(LiveFeature.TASK)) {
                topic.features().add(LiveFeature.of(LiveFeature.TASK,
                        progress == null ? attributes : Map.of("progress", progress.toString())));
            }
            return;
        }
        final String emoji = isIcon ? ICON_TO_EMOJI.get(icon) : null;
        topic.features().add(emoji == null ? LiveFeature.of(type, attributes)
                : LiveFeature.of(LiveFeature.EMOJI, Map.of("id", emoji)));
    }

    /** {@code progressOfIcon} of taskProgress.ts, with the only name of IconMapping.ts that is one of a task. */
    @Nullable
    private static Integer progressOf(@NotNull String icon) {
        final String name = icon.toLowerCase(Locale.ROOT);
        final Matcher matcher = TASK_ICON.matcher("check-circle".equals(name) ? "task_100" : name);
        if (!matcher.matches()) {
            return null;
        }
        final int progress = Integer.parseInt(matcher.group(1));
        return TASK_STEPS.contains(progress) ? progress : null;
    }

    private static void readFont(@NotNull LiveTopic topic, @NotNull String font) {
        final String[] parts = font.split(";", -1);
        putText(topic, ContentKey.FONT_FAMILY, parts[0]);
        if (parts.length > 1) {
            topic.put(ContentKey.FONT_SIZE, parseInt(parts[1]));
        }
        if (parts.length > 2) {
            putText(topic, ContentKey.FONT_COLOR, parts[2]);
        }
        if (parts.length > 3) {
            putKnown(topic, ContentKey.FONT_WEIGHT, parts[3], FONT_WEIGHTS);
        }
        if (parts.length > 4) {
            putKnown(topic, ContentKey.FONT_STYLE, parts[4], FONT_STYLES);
        }
    }

    private static void readShape(@NotNull LiveTopic topic, @NotNull Element element) {
        final String shape = element.getAttribute("shape").replaceFirst("rectagle", "rectangle");
        putKnown(topic, ContentKey.SHAPE, shape, SHAPES);
        final String image = element.getAttribute("image");
        if (image.isEmpty() || !IMAGE_SHAPE.equals(shape)) {
            return;
        }
        final int separator = image.indexOf(':');
        topic.put(ContentKey.IMAGE_URL, image.substring(separator + 1));
        final String[] size = image.substring(0, Math.max(separator, 0)).split(",", -1);
        final Long width = parseInt(size[0]);
        final Long height = size.length > 1 ? parseInt(size[1]) : null;
        if (width != null && height != null) {
            topic.put(ContentKey.IMAGE_SIZE, new LiveTopic.Size(width, height));
        }
    }

    private void readRelationships(@NotNull Element root) {
        elementsOf(root).stream().filter(element -> "relationship".equals(element.getTagName())).forEach(element -> {
            final Long from = parseInt(element.getAttribute("srcTopicId"));
            final Long to = parseInt(element.getAttribute("destTopicId"));
            if (from == null || to == null || from.equals(to)
                    || mindmap.find(from) == null || mindmap.find(to) == null) {
                return;
            }
            final String endArrow = attribute(element, "endArrow");
            final String color = element.getAttribute("strokeColor");
            final String style = element.getAttribute("strokeStyle");
            mindmap.relationships().add(new LiveRelationship(from, to, point(element.getAttribute("srcCtrlPoint")),
                    point(element.getAttribute("destCtrlPoint")), "true".equals(element.getAttribute("startArrow")),
                    endArrow == null || "true".equals(endArrow), color.isEmpty() ? null : color,
                    STROKES.contains(style) ? style : DEFAULT_STROKE));
        });
    }

    /** {@code _loadStickyNotes}. A missing or repeated id gets a new one, that no note of the document has. */
    private void readStickyNotes(@NotNull Element root) {
        final List<Element> elements = elementsOf(root).stream()
                .filter(element -> STICKY_NOTE.equals(element.getTagName()))
                .toList();
        final Set<Long> written = new HashSet<>();
        elements.forEach(element -> written.add(parseInt(element.getAttribute("id"))));
        final Map<Long, LiveStickyNote> notes = mindmap.stickyNotes();
        long last = 0;
        for (final Element element : elements) {
            Long id = parseInt(element.getAttribute("id"));
            if (id == null || notes.containsKey(id)) {
                do {
                    last++;
                } while (written.contains(last) || notes.containsKey(last));
                id = last;
            } else {
                last = Math.max(last, id);
            }

            final String[] position = element.getAttribute("position").split(",", -1);
            final Long x = parseInt(position[0]);
            final Long y = position.length > 1 ? parseInt(position[1]) : null;
            final boolean isPlaced = x != null && y != null;
            final String color = element.getAttribute("bgColor");
            mindmap.putStickyNote(new LiveStickyNote(id, isPlaced ? x : 0, isPlaced ? y : 0,
                    stickyNoteText(element), color.isEmpty() ? null : color));
        }
    }

    @Nullable
    private static String stickyNoteText(@NotNull Element element) {
        final String line = element.getAttribute("text");
        if (!line.isEmpty()) {
            return line;
        }
        final String text = elementsOf(element).stream()
                .filter(child -> "text".equals(child.getTagName()))
                .findFirst()
                .map(MindmapReader::characters)
                .orElse(null);
        return text == null || text.isEmpty() ? null : text;
    }

    @Nullable
    private static LiveRelationship.Point point(@NotNull String value) {
        final String[] values = value.split(",", -1);
        final Long x = values.length == 2 ? parseInt(values[0]) : null;
        final Long y = values.length == 2 ? parseInt(values[1]) : null;
        return x == null || y == null ? null : new LiveRelationship.Point(x, y);
    }

    private static void fixMissingPositions(@NotNull LiveTopic topic, @NotNull LiveTopic.Position parentPosition) {
        final LiveTopic.Position position = topic.position() == null ? parentPosition : topic.position();
        topic.setPosition(position);
        topic.children().forEach(child -> fixMissingPositions(child, position));
    }

    /** Pela2TangoMigrator.ts: main topics had one order for both sides, and positions were optional. */
    private void migratePrevious() {
        final LiveTopic central = mindmap.central();
        if (central == null) {
            return;
        }
        central.children().forEach(child -> {
            if (child.position() == null) {
                child.setPosition(new LiveTopic.Position(0, 0));
            }
            fixPreviousPositions(child, child.position());
        });
        final long[] next = {0, 1};
        central.children().stream().sorted(Comparator.comparingLong(LiveTopic::orderOrZero)).forEach(child -> {
            final int side = child.position() != null && child.position().x() < 0 ? 1 : 0;
            child.setOrder(next[side]);
            next[side] += 2;
        });
    }

    private static void fixPreviousPositions(@NotNull LiveTopic topic, @NotNull LiveTopic.Position parentPosition) {
        final LiveTopic.Position position = topic.position() == null
                ? new LiveTopic.Position(parentPosition.x() + (parentPosition.x() < 0 ? -30 : 30), parentPosition.y())
                : topic.position();
        topic.setPosition(position);
        topic.children().forEach(child -> fixPreviousPositions(child, position));
    }

    @NotNull
    private static List<Element> elementsOf(@NotNull Element parent) {
        final List<Element> result = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) {
                result.add(element);
            }
        }
        return result;
    }

    /** Its CDATA sections and text, null when it has none. Blank text is the indentation of the document. */
    @Nullable
    private static String characters(@NotNull Element element) {
        StringBuilder result = null;
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            final boolean isText = child.getNodeType() == Node.TEXT_NODE && !isBlank(child.getNodeValue());
            if (isText || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                result = (result == null ? new StringBuilder() : result).append(child.getNodeValue());
            }
        }
        return result == null ? null : result.toString();
    }

    /** What {@code trim} of a browser takes off. */
    private static boolean isBlank(@NotNull String text) {
        return text.chars().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || c == 0xFEFF);
    }

    /** {@code unescape} of a browser. */
    @NotNull
    private static String unescape(@NotNull String text) {
        return ESCAPED.matcher(text).replaceAll(match -> {
            final String code = match.group(1) == null ? match.group(2) : match.group(1);
            return Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(code, 16)));
        });
    }

    /** {@code parseInt} of a browser: the number a text starts with, null when there is none. */
    @Nullable
    private static Long parseInt(@Nullable String value) {
        final Matcher matcher = INTEGER.matcher(value == null ? "" : value);
        return matcher.find() ? Long.valueOf(matcher.group(1)) : null;
    }

    @Nullable
    private static String attribute(@NotNull Element element, @NotNull String name) {
        return element.hasAttribute(name) ? element.getAttribute(name) : null;
    }

    private static void putText(@NotNull LiveTopic topic, @NotNull ContentKey key, @NotNull String value) {
        topic.put(key, value.isEmpty() ? null : value);
    }

    private static void putKnown(@NotNull LiveTopic topic, @NotNull ContentKey key, @NotNull String value,
                                 @NotNull Set<String> known) {
        topic.put(key, known.contains(value) ? value : null);
    }
}
