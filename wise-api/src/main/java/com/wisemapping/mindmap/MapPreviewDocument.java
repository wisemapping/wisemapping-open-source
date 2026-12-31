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

package com.wisemapping.mindmap;

import org.jetbrains.annotations.NotNull;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The document of a map with only what its preview draws: the same format and version, without the notes, links,
 * icons, tasks and images, nor the topics that are too deep to be seen or are under a collapsed one.
 * <p>
 * What is drawn is decided by {@code createMapPreview} of wisemapping-frontend (mapPreview.ts): its picture has to
 * be the same with this document as with the whole one.
 */
public final class MapPreviewDocument {
    /** With more, what is left would only be a blur at the size of a preview. DEFAULT_MAX_TOPICS there. */
    static final int MAX_TOPICS = 200;
    /** The central topic, and this many levels under it. {@code levels} there. */
    private static final int LEVELS = 2;
    private static final List<String> NOT_DRAWN = List.of("image", "imageEmoji", "imageGallery", "metadata");

    private final Set<String> topicIds = new HashSet<>();
    private int topics;

    private MapPreviewDocument() {
    }

    /** Empty when the map has no preview: it is too big, or it can not be read. */
    @NotNull
    public static Optional<String> of(@NotNull String xml) {
        try {
            final Element map = MapDocuments.newParser().parse(new InputSource(new StringReader(xml)))
                    .getDocumentElement();
            final MapPreviewDocument preview = new MapPreviewDocument();
            preview.simplify(map);
            return preview.topics > MAX_TOPICS ? Optional.empty() : Optional.of(write(map));
        } catch (ParserConfigurationException | SAXException | IOException | TransformerException e) {
            return Optional.empty();
        }
    }

    private void simplify(@NotNull Element map) {
        for (final Node child : childrenOf(map)) {
            if (isElement(child, "topic")) {
                final Element topic = (Element) child;
                // A floating topic is as important as a main one.
                simplifyTopic(topic, topic.hasAttribute("central") ? LEVELS : LEVELS - 1);
            } else if (isElement(child, "sticky")) {
                topics++;
            } else if (!isElement(child, "relationship")) {
                map.removeChild(child);
            }
        }
        // Now that it is known which topics are left.
        for (final Node child : childrenOf(map)) {
            if (isElement(child, "relationship") && !joinsWhatIsLeft((Element) child)) {
                map.removeChild(child);
            }
        }
    }

    private void simplifyTopic(@NotNull Element topic, int levelsBelow) {
        topics++;
        topicIds.add(topic.getAttribute("id"));
        NOT_DRAWN.forEach(topic::removeAttribute);

        // The central topic is never collapsed, although some old maps say so.
        final boolean collapsed = "true".equals(topic.getAttribute("shrink")) && !topic.hasAttribute("central");
        for (final Node child : childrenOf(topic)) {
            if (isElement(child, "topic") && levelsBelow > 0 && !collapsed) {
                simplifyTopic((Element) child, levelsBelow - 1);
            } else if (!isElement(child, "text")) {
                topic.removeChild(child);
            }
        }
    }

    private boolean joinsWhatIsLeft(@NotNull Element relationship) {
        return topicIds.contains(relationship.getAttribute("srcTopicId"))
                && topicIds.contains(relationship.getAttribute("destTopicId"));
    }

    private static boolean isElement(@NotNull Node node, @NotNull String name) {
        return node.getNodeType() == Node.ELEMENT_NODE && name.equals(node.getNodeName());
    }

    /** A copy: they are removed while they are gone through. */
    @NotNull
    private static List<Node> childrenOf(@NotNull Node node) {
        final List<Node> result = new ArrayList<>();
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            result.add(child);
        }
        return result;
    }

    @NotNull
    private static String write(@NotNull Element map) throws TransformerException {
        final TransformerFactory factory = TransformerFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        final Transformer transformer = factory.newTransformer();
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
        final StringWriter result = new StringWriter();
        transformer.transform(new DOMSource(map), new StreamResult(result));
        return result.toString();
    }
}
