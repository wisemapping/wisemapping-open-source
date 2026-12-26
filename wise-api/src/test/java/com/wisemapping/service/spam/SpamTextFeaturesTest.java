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
import com.wisemapping.mindmap.parser.MindmapParser;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpamTextFeaturesTest {

    private static List<String> tokens(String title, String xml) throws Exception {
        final MapModel model = MindmapParser.parseXml(xml);
        return Arrays.asList(SpamTextFeatures.tokens(title, null, model));
    }

    @Test
    void wordsAreLowerCaseAndNumbersBecomeShapes() throws Exception {
        final List<String> t = tokens("Best Dentist", "<map name=\"1\" version=\"tango\"><topic central=\"true\" id=\"1\">"
                + "<text><![CDATA[Call 5551234567 now, 24 hours]]></text></topic></map>");
        assertTrue(t.containsAll(List.of("best", "dentist", "call", "now", "hours", "__num7__", "__num__")), t.toString());
        assertFalse(t.contains("5551234567"));
        assertTrue(t.contains("__topics_1"));
    }

    @Test
    void linksBecomeHostTokensFromTopicsNotesAndText() throws Exception {
        final List<String> t = tokens(null, "<map name=\"1\" version=\"tango\"><topic central=\"true\" id=\"1\">"
                + "<text><![CDATA[Visit www.Example.com/page today]]></text>"
                + "<link url=\"https://shop.example.org/buy?ref=1\" urlType=\"url\"/>"
                + "<note><![CDATA[<p>See <a href=\"https://www.other.net/x\">here</a></p>]]></note>"
                + "</topic></map>");
        assertTrue(t.containsAll(List.of("__host_example.com", "__host_shop.example.org", "__host_other.net")), t.toString());
        assertTrue(t.contains("__links_3"));
        assertTrue(t.contains("__hosts_3"));
        assertFalse(t.contains("www"), "URL text must not leak into the words");
        assertTrue(t.contains("see"), "note text is kept without its HTML");
    }

    @Test
    void topicCountIsBucketed() throws Exception {
        final StringBuilder xml = new StringBuilder("<map name=\"1\" version=\"tango\"><topic central=\"true\" id=\"1\"><text><![CDATA[Root]]></text>");
        for (int i = 2; i <= 8; i++) {
            xml.append("<topic id=\"").append(i).append("\"><text><![CDATA[Child ").append(i).append("]]></text></topic>");
        }
        xml.append("</topic></map>");
        assertTrue(tokens(null, xml.toString()).contains("__topics_6-20"));
    }

    @Test
    void hostIgnoresWordsWithoutADomain() {
        assertNull(SpamTextFeatures.host("localhost"));
        assertNull(SpamTextFeatures.host(""));
        assertEquals("example.com", SpamTextFeatures.host("HTTP://WWW.EXAMPLE.COM./a"));
        assertEquals("example.com", SpamTextFeatures.host("mailto:someone@example.com"));
    }
}
