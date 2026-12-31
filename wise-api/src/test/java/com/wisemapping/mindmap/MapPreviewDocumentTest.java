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

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapPreviewDocumentTest {

    private static String preview(String content) {
        return MapPreviewDocument.of("<map version=\"tango\">" + content + "</map>").orElseThrow();
    }

    private static String map(String content) {
        return "<map version=\"tango\">" + content + "</map>";
    }

    @Test
    void keepsTheVersionAndTheLookOfTheMap() {
        final String xml = "<map layout=\"tree\" name=\"m\" theme=\"prism\" version=\"pela\">"
                + "<topic bgColor=\"#ff0000\" central=\"true\" fontStyle=\"Arial;12;#000000;bold;;\" id=\"1\" shape=\"line\" text=\"a\" textWidth=\"120\"/>"
                + "</map>";
        assertEquals(xml, MapPreviewDocument.of(xml).orElseThrow());
    }

    @Test
    void keepsTheBoundaries() {
        final String topics = "<topic central=\"true\" id=\"1\"><topic boundary=\"dashed\" boundaryColor=\"#ff0000\" boundaryText=\"a\" id=\"2\"/></topic>";
        assertEquals(map(topics), preview(topics));
    }

    @Test
    void leavesOutWhatIsNotDrawn() {
        assertEquals(map("<topic central=\"true\" id=\"1\" text=\"a\"><topic id=\"2\" text=\"b\"/></topic>"),
                preview("""
                        <!-- a comment -->
                        <topic central="true" id="1" text="a" metadata="{}">
                          <note><![CDATA[a secret]]></note>
                          <link url="https://example.com" urlType="url"/>
                          <icon id="bulb"/><eicon id="x"/><task progress="50"/>
                          <topic id="2" text="b" image="10,10:data:image/png;base64,AAAA" imageEmoji="x" imageGallery="y"/>
                        </topic>"""));
    }

    @Test
    void leavesOutTheTopicsThatAreTooDeep() {
        final String xml = preview("<topic central=\"true\" id=\"1\"><topic id=\"2\"><topic id=\"3\"><topic id=\"4\"/></topic></topic></topic>"
                + "<topic id=\"5\"><topic id=\"6\"><topic id=\"7\"/></topic></topic>");
        assertEquals(map("<topic central=\"true\" id=\"1\"><topic id=\"2\"><topic id=\"3\"/></topic></topic>"
                + "<topic id=\"5\"><topic id=\"6\"/></topic>"), xml);
    }

    @Test
    void leavesOutWhatIsUnderACollapsedTopicButNotUnderTheCentralOne() {
        assertEquals(map("<topic central=\"true\" id=\"1\" shrink=\"true\"><topic id=\"2\" shrink=\"true\"/></topic>"),
                preview("<topic central=\"true\" id=\"1\" shrink=\"true\"><topic id=\"2\" shrink=\"true\"><topic id=\"3\"/></topic></topic>"));
    }

    @Test
    void keepsOnlyTheRelationshipsOfTheTopicsLeft() {
        final String kept = "<relationship destTopicId=\"3\" srcTopicId=\"2\"/>";
        final String xml = preview("<topic central=\"true\" id=\"1\"><topic id=\"2\"/><topic id=\"3\"><topic id=\"4\"><topic id=\"5\"/></topic></topic></topic>"
                + kept + "<relationship destTopicId=\"5\" srcTopicId=\"2\"/>");
        assertTrue(xml.contains(kept));
        assertFalse(xml.contains("destTopicId=\"5\""));
    }

    @Test
    void keepsTheStickyNotesAndCountsThem() {
        final String topic = "<topic central=\"true\" id=\"1\"/>";
        final String note = "<sticky bgColor=\"#ff0000\" id=\"1\" position=\"1,2\"><text><![CDATA[a\nb]]></text></sticky>";
        assertEquals(map(topic + note), preview(topic + note));
        assertTrue(MapPreviewDocument.of(map(topic + note.repeat(MapPreviewDocument.MAX_TOPICS))).isEmpty());
    }

    @Test
    void keepsTheTextAsItWasWritten() throws Exception {
        final String topic = "<topic central=\"true\" id=\"1\"><text><![CDATA[a <b>\n& 😀 日本]]></text>"
                + "<topic id=\"2\" text=\"&lt;x&gt; &amp;&#10;ñ\"/></topic>";
        assertEquals(map(topic), preview(topic));
        assertEquals("😀", centralTextOf(preview("<topic central=\"true\" id=\"1\" text=\"😀\"/>")));
    }

    @Test
    void aBigMapIsMeasuredByWhatIsLeft() {
        final String deep = "<topic id=\"9\"/>".repeat(1000);
        assertTrue(MapPreviewDocument.of(map("<topic central=\"true\" id=\"1\"><topic id=\"2\"><topic id=\"3\">" + deep
                + "</topic></topic></topic>")).isPresent());
        final String wide = "<topic id=\"9\"/>";
        assertTrue(MapPreviewDocument.of(map("<topic central=\"true\" id=\"1\">"
                + wide.repeat(MapPreviewDocument.MAX_TOPICS - 1) + "</topic>")).isPresent());
        assertTrue(MapPreviewDocument.of(map("<topic central=\"true\" id=\"1\">"
                + wide.repeat(MapPreviewDocument.MAX_TOPICS) + "</topic>")).isEmpty());
    }

    @Test
    void aMapThatCanNotBeReadHasNoPreview() {
        assertTrue(MapPreviewDocument.of("<map><topic></map>").isEmpty());
        assertTrue(MapPreviewDocument.of("").isEmpty());
        assertTrue(MapPreviewDocument.of("<!DOCTYPE map [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><map>&e;</map>").isEmpty());
    }

    /** Reads it back: how a character out of the BMP is escaped does not matter. */
    private static String centralTextOf(String xml) throws Exception {
        final Element root = MapDocuments.newParser().parse(new InputSource(new StringReader(xml))).getDocumentElement();
        return ((Element) root.getFirstChild()).getAttribute("text");
    }
}
