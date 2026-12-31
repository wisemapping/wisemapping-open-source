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

package com.wisemapping.collaboration;

import com.wisemapping.collaboration.RoomMessages.Action;
import com.wisemapping.collaboration.RoomMessages.Arrival;
import com.wisemapping.collaboration.RoomMessages.LiveState;
import com.wisemapping.collaboration.RoomMessages.LockKind;
import com.wisemapping.collaboration.RoomMessages.LockRequest;
import com.wisemapping.collaboration.RoomMessages.Locks;
import com.wisemapping.mindmap.MapDocuments;
import com.wisemapping.mindmap.live.MapAction;
import com.wisemapping.mindmap.live.UnsupportedMapException;
import com.wisemapping.model.Mindmap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class LiveMapTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String XML = "<map version=\"tango\"><topic central=\"true\" id=\"1\" text=\"C\">"
            + "<topic id=\"2\" order=\"0\" text=\"A\"><topic id=\"3\" order=\"0\" text=\"A1\"/></topic>"
            + "<topic id=\"4\" order=\"1\" text=\"B\"/></topic></map>";
    private static final String NOTHING = "\"style\":[],\"changed\":[],\"features\":[],\"added\":[],\"removed\":[],"
            + "\"children\":[],\"floating\":[],\"collapsed\":[],"
            + "\"relationships\":{\"removed\":[],\"changed\":[],\"added\":0}";

    private Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private LiveMap map;

    @BeforeEach
    void createMap() throws UnsupportedMapException {
        map = new LiveMap(7, XML, "v1", new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        });
    }

    @Test
    void changesAreNumberedInTheOrderTheyArrive() throws Exception {
        final Action first = play("ana", "a", 1, text(2, "One")).orElseThrow();
        final Action second = play("bruno", "b", 1, text(2, "Two")).orElseThrow();
        assertEquals(1, first.seq());
        assertEquals(2, second.seq());
        assertTrue(map.mindmap().toXml().contains("text=\"Two\""));
        assertTrue(map.isKnown("a", 1));
        assertFalse(map.isKnown("a", 2));
        assertFalse(map.isKnown("other", 1));
    }

    @Test
    void whoComesBackGetsWhatTheyMissed() throws Exception {
        play("ana", "a", 1, text(2, "One"));
        play("ana", "a", 2, text(2, "Two"));
        final LiveState back = map.stateFor(new Arrival(true, "a", map.epoch(), 1));
        assertEquals(List.of(2L), back.actions().stream().map(Action::seq).toList());
        assertEquals(2, back.accepted());
        assertEquals(List.of(), map.stateFor(new Arrival(true, "a", map.epoch(), 2)).actions());
        assertNull(map.stateFor(new Arrival(true, "a", map.epoch() - 1, 1)).actions(), "Another order: download it");
        assertNull(map.stateFor(new Arrival(true, "a", map.epoch(), 9)).actions());

        for (int i = 3; i <= LiveMap.MAX_LOG + 3; i++) {
            play("ana", "a", i, text(2, "Text " + i));
        }
        assertNull(map.stateFor(new Arrival(true, "a", map.epoch(), 2)).actions(), "Too far behind");
        assertEquals(LiveMap.MAX_LOG, map.stateFor(new Arrival(true, "a", map.epoch(), 3)).actions().size());
    }

    @Test
    void itIsSavedShortlyAfterTheLastChangeAndNotMuchLaterThanTheFirst() throws Exception {
        assertFalse(map.isSaveDue());
        play("ana", "a", 1, text(2, "One"));
        assertFalse(map.isSaveDue());
        advance(LiveMap.SAVE_DELAY);
        assertTrue(map.isSaveDue());
        map.saved(1, "v2");
        assertFalse(map.isUnsaved());

        // A change before the last one has waited long enough, until the first has waited the longest.
        final Duration step = LiveMap.SAVE_DELAY.dividedBy(2);
        final long changes = LiveMap.MAX_SAVE_DELAY.dividedBy(step);
        for (int i = 2; i < 2 + changes; i++) {
            assertFalse(map.isSaveDue(), "Change " + i);
            play("ana", "a", i, text(2, "Text " + i));
            advance(step);
        }
        assertTrue(map.isSaveDue(), "People keep editing");
        map.saved(5, "v3");
        assertTrue(map.isUnsaved(), "What came while it was being saved is not");
    }

    @Test
    void nobodyChangesWhatSomebodyElseWorksOn() throws Exception {
        assertNull(lock("ana", LockKind.TEXT, List.of(3L), null).refused());
        assertNotNull(lock("bruno", LockKind.NOTE, List.of(3L), null).refused(), "The first one gets it");
        assertEquals(1, map.stateFor(Arrival.OLD_PAGE).locks().locks().size());

        assertTrue(play("bruno", "b", 1, text(3, "No")).isEmpty());
        assertTrue(play("bruno", "b", 2, remove(2)).isEmpty(), "Its branch neither");
        assertTrue(play("bruno", "b", 3, layout()).isEmpty());
        assertNotNull(lock("bruno", LockKind.DRAG, List.of(2L), 4L).refused());
        assertTrue(play("bruno", "b", 4, text(2, "Yes")).isPresent());
        assertTrue(play("ana", "a", 1, text(3, "Mine")).isPresent());

        assertTrue(map.unlock("ana").orElseThrow().locks().isEmpty());
        assertTrue(map.unlock("ana").isEmpty());
        assertNull(lock("bruno", LockKind.DRAG, List.of(3L), 4L).refused());
        assertTrue(play("ana", "a", 2, remove(4)).isEmpty(), "Where it is dragged to");
        assertTrue(play("ana", "a", 3, text(3, "While it is dragged")).isPresent());
        advance(LiveMap.LOCK_TIME.plusSeconds(1));
        assertTrue(map.expireLocks().orElseThrow().locks().isEmpty());
        assertTrue(play("ana", "a", 4, remove(4)).isPresent());
    }

    @Test
    void anActionThatIsNotWhatItSaysChangesNothing() {
        final String before = map.mindmap().toXml();
        final String part = part("<topic id=\"2\" text=\"X\"/>");
        final List<String> wrong = List.of(
                action("changeTheme", part, "\"changed\":[]", "\"changed\":[[2,[\"text\"]]]"),
                action("changeTextToTopic", part, "\"removed\":[],\"children\"", "\"removed\":[2],\"children\""),
                action("changeTextToTopic", "not xml", "\"changed\":[]", "\"changed\":[[2,[\"text\"]]]"),
                action("changeTextToTopic", "<!DOCTYPE a [<!ENTITY b SYSTEM 'file:///etc/hosts'>]>" + part,
                        "\"changed\":[]", "\"changed\":[[2,[\"text\"]]]"));
        wrong.forEach(json -> assertThrows(Exception.class, () -> play("ana", "a", 1, json), json));
        assertEquals(before, map.mindmap().toXml());
        assertEquals(0, map.seq());
    }

    @Test
    void anotherOrderStartsWhenItIsReplaced() throws Exception {
        final long epoch = map.epoch();
        play("ana", "a", 1, text(2, "One"));
        map.restart(XML, "v9");
        assertTrue(map.epoch() > epoch);
        assertEquals(0, map.seq());
        assertFalse(map.isUnsaved());
        assertFalse(map.isKnown("a", 1));
        assertFalse(map.mindmap().toXml().contains("One"));
    }

    @Test
    void aChangeThatCouldNotBeSavedIsRefused() throws Exception {
        final StringBuilder xml = new StringBuilder("<map version=\"tango\"><topic central=\"true\" id=\"1\">");
        for (int i = 2; i < MapDocuments.MAX_TOPICS; i++) {
            xml.append("<topic id=\"").append(i).append("\" order=\"").append(i - 2).append("\"/>");
        }
        final String almostFull = xml.append("</topic></map>").toString();
        map.restart(almostFull, "v2");
        assertTrue(play("ana", "a", 1, add(5000, 1)).isPresent(), "The last one that fits");
        final ChangeRefusedException refused = assertThrows(ChangeRefusedException.class,
                () -> play("ana", "a", 2, add(5001, 1)));
        assertEquals(RoomMessages.Reason.SIZE, refused.reason());
        assertEquals(1, map.seq());
        new Mindmap().setXmlStr(map.mindmap().toXml());
        assertTrue(play("bruno", "b", 1, text(2, "Goes on")).isPresent());

        final String tooBig = almostFull.replace("</topic></map>", "<topic id=\"6000\"/><topic id=\"6001\"/></topic></map>");
        assertThrows(UnsupportedMapException.class, () -> map.restart(tooBig, "v3"));
    }

    @Test
    void aMapIsNotDeeperThanWhatCanBeRead() throws Exception {
        final int deepest = MapDocuments.MAX_DEPTH;
        final StringBuilder xml = new StringBuilder("<map version=\"tango\"><topic central=\"true\" id=\"1\">");
        for (int i = 2; i <= deepest; i++) {
            xml.append("<topic id=\"").append(i).append("\" order=\"0\">");
        }
        map.restart(xml.append("</topic>".repeat(deepest)).append("</map>").toString(), "v2");
        assertThrows(ChangeRefusedException.class, () -> play("ana", "a", 1, add(5000, deepest)));
        assertTrue(play("ana", "a", 1, text(deepest, "Deep")).isPresent());
        assertTrue(play("ana", "a", 2, add(5000, deepest - 1)).isPresent());
        map.restart(map.mindmap().toXml(), "v3");
        assertEquals(1, map.mindmap().branchIds(deepest).size());
    }

    @Test
    void whatIsKeptForWhoComesBackHasASizeToo() throws Exception {
        final String big = "x".repeat(LiveMap.MAX_LOG_SIZE / 4);
        for (int i = 1; i <= 10; i++) {
            play("ana", "a", i, text(2, big));
        }
        assertNull(map.stateFor(new Arrival(true, "a", map.epoch(), 1)).actions());
        assertEquals(1, map.stateFor(new Arrival(true, "a", map.epoch(), 9)).actions().size());
        assertTrue(map.findAccepted("a", 10).isPresent());
        assertTrue(map.findAccepted("a", 1).isEmpty());
        assertTrue(map.findAccepted("b", 10).isEmpty());
    }

    private void advance(Duration duration) {
        now = now.plus(duration);
    }

    private Locks lock(String session, LockKind kind, List<Long> topics, Long target) {
        return map.lock(session, "cursor-" + session, "person-" + session, new LockRequest(1, kind, topics, target));
    }

    private Optional<Action> play(String session, String copy, long number, String json)
            throws UnsupportedMapException, ChangeRefusedException {
        return map.play(session, 1, copy, number, JSON.readValue(json, MapAction.class));
    }

    private static String part(String topics) {
        return "<map version=\"tango\" layout=\"tree\"><topic central=\"true\" id=\"1\"/>" + topics + "</map>";
    }

    static String text(int id, String text) {
        final String part = id == 1
                ? "<map version=\"tango\"><topic central=\"true\" id=\"1\" text=\"" + text + "\"/></map>"
                : part("<topic id=\"" + id + "\" text=\"" + text + "\"/>");
        return action("changeTextToTopic", part,
                "\"changed\":[]", "\"changed\":[[" + id + ",[\"text\"]]]");
    }

    static String add(int id, int parent) {
        return action("addTopics", part("<topic id=\"" + id + "\" text=\"New\" order=\"4\"/>"),
                "\"added\":[]", "\"added\":[" + id + "]")
                .replace("\"children\":[]", "\"children\":[[" + parent + ",[[" + id + ",4]],[]]]");
    }

    private static String remove(int id) {
        return action("deleteEntities", part(""), "\"removed\":[],\"children\"", "\"removed\":[" + id + "],\"children\"");
    }

    private static String layout() {
        return action("changeLayout", part(""), "\"style\":[]", "\"style\":[\"layout\"]");
    }

    private static String action(String type, String part, String field, String value) {
        return "{\"type\":\"" + type + "\",\"part\":" + JSON.writeValueAsString(part) + ","
                + NOTHING.replaceFirst(Pattern.quote(field), Matcher.quoteReplacement(value)) + "}";
    }
}
