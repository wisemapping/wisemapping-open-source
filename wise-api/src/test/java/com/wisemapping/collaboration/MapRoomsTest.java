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

import com.wisemapping.collaboration.RoomMessages.Activity;
import com.wisemapping.collaboration.RoomMessages.Cursor;
import com.wisemapping.collaboration.RoomMessages.CursorPosition;
import com.wisemapping.collaboration.RoomMessages.Person;
import com.wisemapping.collaboration.RoomMessages.Presence;
import com.wisemapping.collaboration.RoomMessages.SeatState;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class MapRoomsTest {
    private static final int MAP = 1;
    private static final int ANA = 10;
    private static final int BRUNO = 20;
    private static final int CARLA = 30;

    private final TestClock clock = new TestClock();
    private final MapRooms rooms = new MapRooms(clock);

    @Test
    void theFirstWhoCanEditIsTheEditor() {
        assertEquals("Ana", editor(join("ana", ANA, true)));
        final Presence presence = join("bruno", BRUNO, true);

        assertEquals("Ana", editor(presence));
        assertEquals(SeatState.HELD, presence.seat());
        assertEquals(2, presence.people().size());
        assertNotEquals(presence.people().get(0).color(), presence.people().get(1).color());
    }

    @Test
    void aViewerNeverGetsTheSeat() {
        assertEquals(SeatState.FREE, join("bruno", BRUNO, false).seat());
        assertFalse(rooms.claim(MAP, "bruno", false));
        assertEquals(SeatState.FREE, presence().seat());

        assertEquals("Ana", editor(join("ana", ANA, true)));
        rooms.leave(MAP, "ana", true);
        assertFalse(rooms.claim(MAP, "bruno", false));
        assertEquals(SeatState.FREE, presence().seat());
    }

    @Test
    void theTabsOfAnAccountEditTogether() {
        join("ana-1", ANA, true);
        final Presence presence = join("ana-2", ANA, true);
        assertEquals(1, presence.people().size());

        final Optional<Cursor> cursor = rooms.leave(MAP, "ana-1", true);
        assertTrue(cursor.isPresent(), "The cursor of the closed tab is taken off the map");
        assertNull(cursor.get().x());
        assertTrue(rooms.takeSeatToSave(MAP, ANA, "Ana"));
        assertFalse(rooms.takeSeatToSave(MAP, BRUNO, "Bruno"));
        assertEquals(SeatState.HELD, join("bruno", BRUNO, true).seat());
    }

    @Test
    void closingTheMapFreesTheSeatAtOnceAndNobodyGetsItUnasked() {
        join("ana", ANA, true);
        join("bruno", BRUNO, true);
        rooms.leave(MAP, "ana", true);

        assertEquals(SeatState.FREE, presence().seat());
        assertTrue(rooms.claim(MAP, "bruno", true));
        assertEquals("Bruno", editor(presence()));
    }

    @Test
    void aReloadKeepsTheSeat() {
        join("ana", ANA, true);
        join("bruno", BRUNO, true);
        rooms.leave(MAP, "ana", false);

        final Presence left = presence();
        assertEquals(SeatState.LEAVING, left.seat());
        assertEquals("Ana", left.editor());
        assertFalse(rooms.claim(MAP, "bruno", true));

        clock.advance(Duration.ofSeconds(29));
        rooms.expire();
        assertEquals("Ana", editor(join("ana-again", ANA, true)));

        clock.advance(Duration.ofMinutes(5));
        rooms.expire();
        assertEquals("Ana", editor(join("bruno-2", BRUNO, true)));
    }

    @Test
    void theSeatOfALostConnectionIsFreedAfterAWhile() {
        join("ana", ANA, true);
        join("bruno", BRUNO, true);
        rooms.leave(MAP, "ana", false);
        rooms.takeChanges();

        clock.advance(MapRooms.LEAVING_TIME);
        rooms.expire();
        assertEquals(SeatState.FREE, presence().seat());
        assertTrue(rooms.claim(MAP, "bruno", true));
    }

    @Test
    void anIdleEditorGivesWayOnlyToSomebodyWhoCanEdit() {
        join("ana", ANA, true);
        join("carla", CARLA, false);
        clock.advance(MapRooms.IDLE_TIME);
        rooms.expire();
        assertTrue(rooms.takeSeatToSave(MAP, ANA, "Ana"), "Nobody wanted the seat");

        clock.advance(MapRooms.IDLE_TIME);
        assertEquals("Bruno", editor(join("bruno", BRUNO, true)));
    }

    @Test
    void movingTheCursorOrSavingIsActivity() {
        join("ana", ANA, true);
        join("bruno", BRUNO, true);
        clock.advance(Duration.ofMinutes(20));
        rooms.moveCursor(MAP, "ana", new CursorPosition(1.0, 1.0));
        clock.advance(Duration.ofMinutes(20));
        rooms.takeSeatToSave(MAP, ANA, "Ana");
        clock.advance(Duration.ofMinutes(20));
        rooms.expire();
        assertFalse(rooms.claim(MAP, "bruno", true));
    }

    @Test
    void aSaveWithoutAConnectionKeepsTheSeatForAWhile() {
        assertTrue(rooms.takeSeatToSave(MAP, ANA, "Ana"));
        assertFalse(rooms.takeSeatToSave(MAP, BRUNO, "Bruno"));
        final Presence presence = join("bruno", BRUNO, true);
        assertEquals(SeatState.HELD, presence.seat());
        assertEquals("Ana", presence.editor());

        clock.advance(MapRooms.SAVE_TIME);
        assertTrue(rooms.takeSeatToSave(MAP, BRUNO, "Bruno"));
    }

    @Test
    void whoLosesThePermissionLosesTheSeat() {
        join("ana", ANA, true);
        rooms.updatePermission(MAP, ANA, false);
        assertEquals(SeatState.FREE, presence().seat());
        assertFalse(rooms.claim(MAP, "ana", false));

        join("bruno", BRUNO, true);
        assertEquals(Set.of("bruno"), rooms.expel(MAP, BRUNO));
        final Presence presence = presence();
        assertEquals(SeatState.FREE, presence.seat());
        assertEquals(List.of("Ana"), presence.people().stream().map(Person::name).toList());
    }

    @Test
    void whoseConnectionEndedBeforeEnteringDoesNotStay() {
        assertEquals(Set.of(), rooms.end("ana"));
        assertTrue(rooms.join(MAP, "ana", ANA, "Ana", true, false).isEmpty());
        assertEquals(0, rooms.size());

        assertEquals("Ana", editor(join("ana-again", ANA, true)));
        assertEquals(Set.of(MAP), rooms.end("ana-again"));
    }

    @Test
    void theHolderOfTheSeatIsKnownWithoutAConnection() {
        join("ana", ANA, true);
        join("bruno", BRUNO, true);
        rooms.leave(MAP, "ana", false);
        assertEquals(Set.of(ANA, BRUNO), rooms.accountsIn(MAP));

        rooms.updatePermission(MAP, ANA, false);
        assertEquals(SeatState.FREE, presence().seat());
        assertEquals(Set.of(BRUNO), rooms.accountsIn(MAP));
    }

    @Test
    void onlyOneOfManyClaimsWins() throws Exception {
        for (int account = 1; account <= 20; account++) {
            join("tab-" + account, account, false);
        }
        final List<Callable<Boolean>> claims = new ArrayList<>();
        for (int account = 1; account <= 20; account++) {
            final String tab = "tab-" + account;
            claims.add(() -> rooms.claim(MAP, tab, true));
        }
        try (var executor = Executors.newFixedThreadPool(8)) {
            int winners = 0;
            for (final Future<Boolean> claim : executor.invokeAll(claims)) {
                winners += claim.get() ? 1 : 0;
            }
            assertEquals(1, winners);
        }
    }

    @Test
    void onlyTheEditorShowsActionsAndActivity() {
        join("ana", ANA, true);
        join("bruno", BRUNO, true);
        join("carla", CARLA, false);
        final Activity typing = new Activity(List.of(1), 1, "Text");
        for (final String other : List.of("bruno", "carla", "stranger")) {
            assertTrue(admitAction(other).isEmpty(), other);
            assertTrue(rooms.showActivity(MAP, other, typing).isEmpty(), other);
        }
        assertTrue(admitAction("ana").isPresent());
        assertEquals("Text", rooms.showActivity(MAP, "ana", typing).orElseThrow().text());

        rooms.updatePermission(MAP, ANA, false);
        assertTrue(admitAction("ana").isEmpty());
        assertTrue(rooms.showActivity(MAP, "ana", typing).isEmpty());
    }

    @Test
    void actionsAndActivityDoNotFloodTheRoom() {
        join("ana", ANA, true);
        final Activity typing = new Activity(null, 1, "Text");
        for (int i = 0; i < 300; i++) {
            admitAction("ana");
            rooms.showActivity(MAP, "ana", typing);
        }
        assertTrue(admitAction("ana").isEmpty());
        assertTrue(rooms.showActivity(MAP, "ana", typing).isEmpty());
        assertTrue(rooms.showActivity(MAP, "ana", new Activity(null, null, null)).isPresent(),
                "The end of the typing always works");
        clock.advance(Duration.ofSeconds(1));
        assertTrue(admitAction("ana").isPresent());
    }

    @Test
    void cursorsAreShownWithoutFloodingTheRoom() {
        assertTrue(rooms.moveCursor(MAP, "stranger", new CursorPosition(1.0, 1.0)).isEmpty());
        join("ana", ANA, true);
        final Cursor cursor = rooms.moveCursor(MAP, "ana", new CursorPosition(1.5, -2.0)).orElseThrow();
        assertEquals(1.5, cursor.x());
        assertEquals(-2.0, cursor.y());
        assertTrue(rooms.moveCursor(MAP, "ana", new CursorPosition(Double.NaN, 1.0)).isEmpty());

        for (int i = 0; i < 50; i++) {
            rooms.moveCursor(MAP, "ana", new CursorPosition(1.0, 1.0));
        }
        assertTrue(rooms.moveCursor(MAP, "ana", new CursorPosition(1.0, 1.0)).isEmpty());
        assertTrue(rooms.moveCursor(MAP, "ana", new CursorPosition(null, null)).isPresent(), "Hiding always works");
        clock.advance(Duration.ofSeconds(1));
        assertTrue(rooms.moveCursor(MAP, "ana", new CursorPosition(1.0, 1.0)).isPresent());
    }

    @Test
    void severalTabsShareTheMapAndEverybodyWhoCanEditDoes() {
        joinSharing("ana", ANA, true);
        assertFalse(rooms.wantsSharing(MAP), "Alone, the browser edits and saves the map");
        final int slot = joinSharing("ana-2", ANA, true).idSlot();
        assertTrue(rooms.wantsSharing(MAP), "Two tabs of a person are two editors");
        assertNotEquals(slot, joinSharing("bruno", BRUNO, true).idSlot());
        joinSharing("carla", CARLA, false);
        assertEquals(List.of(MAP), rooms.mapsToShare());

        rooms.setShared(MAP, true);
        assertEquals(List.of(), rooms.mapsToShare());
        final Presence presence = presence();
        assertTrue(presence.shared());
        assertEquals(List.of(2, 1, 1), presence.people().stream().map(Person::tabs).toList());
        for (final String tab : List.of("ana", "ana-2", "bruno")) {
            assertTrue(admitAction(tab).isPresent(), tab);
        }
        assertTrue(admitAction("carla").isEmpty(), "A viewer never edits");
        assertTrue(rooms.findEditor(MAP, "carla").isEmpty());

        assertFalse(rooms.takeSeatToSave(MAP, ANA, "Ana"), "Only the API saves it");
        assertFalse(rooms.claim(MAP, "bruno", true));
        assertEquals(Set.of("bruno"), rooms.updatePermission(MAP, BRUNO, false));
        assertTrue(admitAction("bruno").isEmpty());

        rooms.leave(MAP, "ana-2", true);
        rooms.leave(MAP, "bruno", true);
        rooms.leave(MAP, "carla", true);
        assertFalse(rooms.wantsSharing(MAP));
        rooms.setShared(MAP, false);
        assertEquals("Account " + ANA, editor(presence()));
    }

    @Test
    void viewersAloneDoNotShareTheMap() {
        joinSharing("bruno", BRUNO, false);
        joinSharing("carla", CARLA, false);
        assertFalse(rooms.wantsSharing(MAP));
    }

    @Test
    void whoEditsOnAnOldPageDoesItAlone() {
        join("ana", ANA, true);
        joinSharing("bruno", BRUNO, true);
        joinSharing("carla", CARLA, true);
        assertFalse(rooms.wantsSharing(MAP));
        rooms.leave(MAP, "ana", true);
        assertTrue(rooms.wantsSharing(MAP));

        rooms.setShared(MAP, true);
        final Presence presence = join("ana", ANA, true);
        assertEquals(SeatState.HELD, presence.seat());
        assertNull(editor(presence), "The old page views the map");
        assertTrue(admitAction("ana").isEmpty());
        assertTrue(rooms.wantsSharing(MAP));
    }

    @Test
    void versionsGrowAndEmptyRoomsAreForgotten() {
        final long first = join("ana", ANA, true).version();
        assertTrue(join("bruno", BRUNO, true).version() > first);

        rooms.leave(MAP, "ana", false);
        rooms.leave(MAP, "bruno", true);
        assertEquals(1, rooms.size(), "The seat waits for its editor");
        clock.advance(MapRooms.LEAVING_TIME);
        rooms.expire();
        assertEquals(0, rooms.size());
    }

    @Test
    void askingForTopicsAndTheTextShownHaveALimit() {
        join("ana", ANA, true);
        int admitted = 0;
        for (int i = 0; i < 200; i++) {
            admitted += rooms.admitsLock(MAP, "ana") ? 1 : 0;
        }
        assertEquals(50, admitted);
        assertFalse(rooms.admitsLock(MAP, "stranger"));

        final Activity pasted = new Activity(null, 1, "x".repeat(MapRooms.MAX_SHOWN_TEXT * 3));
        assertEquals(MapRooms.MAX_SHOWN_TEXT, rooms.showActivity(MAP, "ana", pasted).orElseThrow().text().length());
    }

    @Test
    void theRoomsOfAnAccountAreThoseItIsInOrHasTheSeatOf() {
        join("ana", ANA, true);
        assertTrue(rooms.takeSeatToSave(2, ANA, "Ana"));
        assertEquals(Set.of(MAP, 2), Set.copyOf(rooms.mapsOf(ANA)));
        assertEquals(List.of(), rooms.mapsOf(BRUNO));
    }

    /** As the service does with each change. */
    private Optional<MapRooms.Editor> admitAction(String tab) {
        return rooms.findEditor(MAP, tab).filter(editor -> rooms.admitsAction(MAP, tab));
    }

    private Presence join(String tab, int account, boolean canEdit) {
        final String name = switch (account) {
            case ANA -> "Ana";
            case BRUNO -> "Bruno";
            default -> "Carla";
        };
        return rooms.join(MAP, tab, account, name, canEdit, false).orElseThrow().presence();
    }

    private MapRooms.Entrance joinSharing(String tab, int account, boolean canEdit) {
        return rooms.join(MAP, tab, account, "Account " + account, canEdit, true).orElseThrow();
    }

    /** Who is in the room now, as told to the room. */
    private Presence presence() {
        return rooms.takeChanges().get(MAP);
    }

    private static String editor(Presence presence) {
        return presence.people().stream().filter(Person::editing).map(Person::name).findFirst().orElse(null);
    }

    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
