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

import com.wisemapping.mindmap.parser.MindmapParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class MapDocumentsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "2 | <map><topic id='1'><topic/></topic></map>",
            "1 | <map><topic><note><![CDATA[a <topic> and <topic/>]]></note></topic></map>",
            "2 | <map><!-- <![CDATA[ --><topic/><topic/></map>",
            "2 | <map><?a <![CDATA[ ?><topic/><topic/></map>",
            "1 | <map><![CDATA[<topic/></map>",
            "3 | <map><topic/><sticky id='1'/><sticky><text/></sticky></map>",
            "0 | <map><topics/></map>"
    })
    void topicsAreCountedAndNotWhatOnlyTalksOfThem(int expected, String xml) {
        assertEquals(expected, MapDocuments.countTopics(xml));
    }

    /** With one parser for everybody, a save was refused when another one was being read. */
    @Test
    void severalMapsAreReadAtOnce() throws Exception {
        final String xml = "<map version='tango'><topic central='true' text='a'>"
                + "<topic text='b'><note><![CDATA[c]]></note></topic>".repeat(200) + "</topic></map>";
        final List<Callable<Integer>> readers = IntStream.range(0, 400)
                .mapToObj(i -> (Callable<Integer>) () -> MindmapParser.parseXml(xml).getTotalTopicCount())
                .toList();
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (final Future<Integer> read : threads.invokeAll(readers)) {
                assertEquals(201, read.get());
            }
        }
    }
}
