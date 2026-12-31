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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.stream.Stream;

/**
 * Writes the document of a map: {@code toXML} of XMLSerializerTango.ts, and the XMLSerializer of the browser.
 * The attributes go in the same order, so that a map reads the same whoever saved it.
 */
final class MindmapWriter {
    private final StringBuilder out = new StringBuilder();

    private MindmapWriter() {
    }

    @NotNull
    static String write(@NotNull LiveMindmap mindmap) {
        final MindmapWriter writer = new MindmapWriter();
        writer.map(mindmap);
        return writer.out.toString();
    }

    private void map(@NotNull LiveMindmap mindmap) {
        out.append("<map");
        attribute("name", withoutInvalid(mindmap.id()));
        if (!LiveMindmap.CLASSIC_THEME.equals(mindmap.theme())) {
            attribute("theme", mindmap.theme());
        }
        attribute("layout", mindmap.layout());
        final CanvasStyle canvas = mindmap.canvasStyle();
        if (canvas != null) {
            attribute("backgroundColor", canvas.color());
            attribute("backgroundPattern", canvas.pattern());
            attribute("backgroundGridSize", canvas.gridSize());
            attribute("backgroundGridColor", canvas.gridColor());
        }
        if (mindmap.tasksToCentral()) {
            attribute("tasksToCentral", "true");
        }
        attribute("version", MindmapReader.VERSION);
        if (mindmap.branches().isEmpty() && mindmap.stickyNotes().isEmpty()) {
            out.append("/>");
            return;
        }
        out.append('>');
        mindmap.branches().forEach(this::topic);
        mindmap.relationships().stream().filter(mindmap::isWhole).forEach(this::relationship);
        mindmap.stickyNotes().values().forEach(this::stickyNote);
        out.append("</map>");
    }

    private void topic(@NotNull LiveTopic topic) {
        out.append("<topic");
        if (topic.isCentral()) {
            attribute("central", "true");
        } else {
            final LiveTopic.Position position = topic.position();
            if (position != null) {
                attribute("position", position.x() + "," + position.y());
            }
            attribute("order", topic.order());
        }

        final String text = topic.text(ContentKey.TEXT);
        final boolean isLong = text != null && text.indexOf('\n') != -1;
        if (text != null && !isLong) {
            attribute("text", withoutInvalid(text));
        }

        final Object shape = topic.get(ContentKey.SHAPE);
        attribute("shape", shape);
        if (MindmapReader.IMAGE_SHAPE.equals(shape)
                && topic.get(ContentKey.IMAGE_SIZE) instanceof LiveTopic.Size(long width, long height)) {
            final Object url = topic.get(ContentKey.IMAGE_URL);
            attribute("image", width + "," + height + ":" + (url == null ? "undefined" : url));
        }
        attribute("imageEmoji", topic.text(ContentKey.IMAGE_EMOJI));
        final String gallery = topic.text(ContentKey.IMAGE_GALLERY);
        attribute("imageGallery", gallery == null ? null : gallery.toLowerCase(Locale.ROOT));
        if (topic.isCollapsed() && !topic.children().isEmpty() && !topic.isCentral()) {
            attribute("shrink", "true");
        }
        attribute("id", topic.id());
        attribute("fontStyle", font(topic));
        attribute("bgColor", topic.text(ContentKey.BACKGROUND_COLOR));
        attribute("brColor", topic.text(ContentKey.BORDER_COLOR));
        attribute("brStyle", topic.text(ContentKey.BORDER_STYLE));
        attribute("boundary", topic.text(ContentKey.BOUNDARY_STYLE));
        attribute("boundaryColor", topic.text(ContentKey.BOUNDARY_COLOR));
        final String boundaryText = topic.text(ContentKey.BOUNDARY_TEXT);
        attribute("boundaryText", boundaryText == null ? null : withoutInvalid(boundaryText));
        attribute("connStyle", topic.get(ContentKey.CONNECTION_STYLE));
        attribute("connColor", topic.text(ContentKey.CONNECTION_COLOR));
        attribute("textWidth", topic.get(ContentKey.TEXT_WIDTH));
        attribute("metadata", topic.get(ContentKey.METADATA));

        if (!isLong && topic.features().isEmpty() && topic.children().isEmpty()) {
            out.append("/>");
            return;
        }
        out.append('>');
        if (isLong) {
            out.append("<text>");
            cdata(withoutInvalid(text));
            out.append("</text>");
        }
        topic.features().forEach(this::feature);
        topic.children().forEach(this::topic);
        out.append("</topic>");
    }

    @Nullable
    private static String font(@NotNull LiveTopic topic) {
        final Object size = topic.get(ContentKey.FONT_SIZE);
        final String[] values = {topic.text(ContentKey.FONT_FAMILY),
                size == null || size.equals(0L) ? null : size.toString(), topic.text(ContentKey.FONT_COLOR),
                topic.text(ContentKey.FONT_WEIGHT), topic.text(ContentKey.FONT_STYLE)};
        final boolean isSet = Stream.of(ContentKey.FONT_FAMILY, ContentKey.FONT_SIZE, ContentKey.FONT_COLOR,
                ContentKey.FONT_WEIGHT, ContentKey.FONT_STYLE).anyMatch(key -> topic.get(key) != null);
        if (!isSet) {
            return null;
        }
        final StringBuilder result = new StringBuilder();
        for (final String value : values) {
            result.append(value == null ? "" : value).append(';');
        }
        return result.toString();
    }

    private void feature(@NotNull LiveFeature feature) {
        out.append('<').append(feature.type());
        feature.attributes().forEach((name, value) -> {
            if (!"text".equals(name)) {
                attribute(name, value);
            }
        });
        final String text = feature.attributes().get("text");
        if (text == null) {
            out.append("/>");
            return;
        }
        out.append('>');
        cdata(withoutInvalid(text));
        out.append("</").append(feature.type()).append('>');
    }

    private void relationship(@NotNull LiveRelationship relationship) {
        out.append("<relationship");
        attribute("srcTopicId", relationship.from());
        attribute("destTopicId", relationship.to());
        // Not read back: the value that saved maps have always had.
        attribute("lineType", "3");
        final LiveRelationship.Point source = relationship.sourcePoint();
        attribute("srcCtrlPoint", source == null ? null : source.x() + "," + source.y());
        final LiveRelationship.Point target = relationship.targetPoint();
        attribute("destCtrlPoint", target == null ? null : target.x() + "," + target.y());
        attribute("endArrow", relationship.endArrow());
        attribute("startArrow", relationship.startArrow());
        attribute("strokeColor", relationship.color());
        attribute("strokeStyle", relationship.style());
        out.append("/>");
    }

    private void stickyNote(@NotNull LiveStickyNote note) {
        out.append('<').append(MindmapReader.STICKY_NOTE);
        attribute("id", note.id());
        attribute("position", note.x() + "," + note.y());
        final String text = note.text();
        final boolean isLong = text != null && text.indexOf('\n') != -1;
        if (text != null && !isLong) {
            attribute("text", withoutInvalid(text));
        }
        attribute("bgColor", note.color() == null ? null : withoutInvalid(note.color()));
        if (!isLong) {
            out.append("/>");
            return;
        }
        out.append("><text>");
        cdata(withoutInvalid(text));
        out.append("</text></").append(MindmapReader.STICKY_NOTE).append('>');
    }

    /** Left out when it has no value. */
    private void attribute(@NotNull String name, @Nullable Object value) {
        if (value == null) {
            return;
        }
        out.append(' ').append(name).append("=\"");
        value.toString().chars().forEach(c -> {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\t' -> out.append("&#x9;");
                case '\n' -> out.append("&#xA;");
                case '\r' -> out.append("&#xD;");
                default -> out.append((char) c);
            }
        });
        out.append('"');
    }

    /** A CDATA section can not contain its own end: the text is split there, and read back as one. */
    private void cdata(@NotNull String text) {
        out.append("<![CDATA[").append(text.replace("]]>", "]]]]><![CDATA[>")).append("]]>");
    }

    /** {@code _rmXmlInv}: without what an XML document can not have. */
    @NotNull
    private static String withoutInvalid(@NotNull String text) {
        return text.codePoints()
                .filter(c -> c == '\t' || c == '\n' || c == '\r' || (c >= 0x20 && c <= 0xD7FF)
                        || (c >= 0xE000 && c <= 0xFFFD) || c >= 0x10000)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
    }
}
