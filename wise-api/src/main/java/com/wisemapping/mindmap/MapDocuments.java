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
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The XML documents of the maps: what they may have, and how they are read. */
public final class MapDocuments {
    /** With more, a map is not saved. Its sticky notes count too. */
    public static final int MAX_TOPICS = 4000;
    /**
     * How many topics may hang one from another. Java stops at 100 elements by itself, which people reach; without
     * any limit, a crafted map would exhaust the stack of whoever goes through it.
     */
    public static final int MAX_DEPTH = 500;
    /** The map around the topics, and what a topic has inside. */
    private static final int OTHER_LEVELS = 10;

    /** A topic or a sticky note, or the start of what may only talk of one, such as a note, with how each of those ends. */
    private static final Pattern TOPIC = Pattern.compile("<(?:topic|sticky)[\\s/>]|<!\\[CDATA\\[|<!--|<\\?");
    private static final Map<String, String> ENDS = Map.of("<![CDATA[", "]]>", "<!--", "-->", "<?", "?>");

    private MapDocuments() {
    }

    /** How many topics and sticky notes a document has, without parsing it. */
    public static int countTopics(@NotNull String xml) {
        final Matcher matcher = TOPIC.matcher(xml);
        int result = 0;
        int position = 0;
        while (matcher.find(position)) {
            final String end = ENDS.get(matcher.group());
            position = matcher.end();
            if (end == null) {
                result++;
            } else if (xml.indexOf(end, position) >= 0) {
                position = xml.indexOf(end, position) + end.length();
            }
        }
        return result;
    }

    /** A new one each time: a parser can only read one document at once. */
    @NotNull
    public static DocumentBuilder newParser() throws ParserConfigurationException {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute("jdk.xml.maxElementDepth", String.valueOf(MAX_DEPTH + OTHER_LEVELS));
        final DocumentBuilder result = factory.newDocumentBuilder();
        // It writes to the console otherwise.
        result.setErrorHandler(new DefaultHandler());
        return result;
    }
}
