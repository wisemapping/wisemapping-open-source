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
import com.wisemapping.collaboration.RoomMessages.ShownActivity;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Who is on each map, and which account has its editor seat. Kept in memory: it is right for one API
 * instance only.
 *
 * <p>The seat only restricts who edits among those who may. It never grants anything: callers read the
 * permission of the account from the database, and pass it in.
 *
 * <p>Every method is atomic. None of them waits for anything, so one lock for all the rooms is enough.
 */
class MapRooms {
    /** How long the seat waits for an editor whose connection ended: a reload does not lose it. */
    static final Duration LEAVING_TIME = Duration.ofSeconds(30);
    /** How long a save keeps the seat for an account that is not connected to the room. */
    static final Duration SAVE_TIME = Duration.ofMinutes(2);
    /** An editor who has done nothing for this long gives way to somebody else who can edit. */
    static final Duration IDLE_TIME = Duration.ofMinutes(30);
    /** A browser sends about ten positions per second; the rest are dropped. */
    private static final int MAX_CURSORS_PER_SECOND = 30;
    /** An action too many is dropped: whoever follows the map gets it with the save. */
    private static final int MAX_ACTIONS_PER_SECOND = 30;
    /** A browser sends about five a second. */
    private static final int MAX_ACTIVITIES_PER_SECOND = 15;
    private static final int MAX_SELECTED_TOPICS = 200;

    /** How long the end of a connection is remembered: longer than any of its messages may wait. */
    private static final Duration ENDED_TIME = Duration.ofMinutes(5);

    private final Clock clock;
    private final Map<Integer, Room> rooms = new HashMap<>();
    /** The connections that ended, and when. */
    private final Map<String, Instant> ended = new HashMap<>();

    MapRooms(@NotNull Clock clock) {
        this.clock = clock;
    }

    record Entrance(@NotNull String personId, @NotNull String cursorId, @NotNull Presence presence) {
    }

    /**
     * Enters the room, and takes the seat when it is free and the account can edit the map.
     *
     * @return empty when the connection has ended: its messages wait in a queue, so this one may be read
     * after the end, and nobody would ever take that person out of the room
     */
    @NotNull
    synchronized Optional<Entrance> join(int mapId, @NotNull String sessionId, int accountId, @NotNull String name,
                                         boolean canEdit) {
        if (ended.containsKey(sessionId)) {
            return Optional.empty();
        }
        final Room room = rooms.computeIfAbsent(mapId, id -> new Room());
        final Member member = room.members.computeIfAbsent(accountId, id -> new Member(name, room.freeColor()));
        final Tab tab = member.tabs.computeIfAbsent(sessionId, id -> new Tab());
        member.canEdit = canEdit;
        room.changed();

        if (canEdit) {
            takeSeat(room, accountId, name);
        } else {
            releaseSeat(room, accountId);
        }
        return Optional.of(new Entrance(member.id, tab.cursorId, room.presence()));
    }

    /**
     * @param closed whether the person closed the map. Otherwise the connection ended, which may be a
     *               reload or a network cut: the seat waits for them for a moment.
     * @return the cursor to take off the map, when the person is still there in another tab
     */
    @NotNull
    synchronized Optional<Cursor> leave(int mapId, @NotNull String sessionId, boolean closed) {
        final Room room = rooms.get(mapId);
        final Integer accountId = room != null ? room.accountOf(sessionId) : null;
        if (accountId == null) {
            return Optional.empty();
        }

        final Member member = room.members.get(accountId);
        final Tab tab = member.tabs.remove(sessionId);
        final boolean gone = member.tabs.isEmpty();
        if (gone) {
            room.members.remove(accountId);
            if (room.isSeatOf(accountId)) {
                if (closed) {
                    room.seat = null;
                } else {
                    room.seat.expiresAt = clock.instant().plus(LEAVING_TIME);
                    room.seat.leaving = true;
                }
            }
            room.changed();
        }
        removeIfEmpty(mapId, room);
        return gone ? Optional.empty() : Optional.of(new Cursor(tab.cursorId, member.id, null, null));
    }

    /** A connection ended: it can not enter any room from now on. Returns those it is in, to leave them. */
    @NotNull
    synchronized Set<Integer> end(@NotNull String sessionId) {
        ended.put(sessionId, clock.instant());
        final Set<Integer> result = new HashSet<>();
        rooms.forEach((mapId, room) -> {
            if (room.accountOf(sessionId) != null) {
                result.add(mapId);
            }
        });
        return result;
    }

    /** The accounts connected to the room, and the one with the seat, which may not be. */
    @NotNull
    synchronized Set<Integer> accountsIn(int mapId) {
        final Room room = rooms.get(mapId);
        if (room == null) {
            return Set.of();
        }
        final Set<Integer> result = new HashSet<>(room.members.keySet());
        if (room.seat != null) {
            result.add(room.seat.accountId);
        }
        return result;
    }

    /** Asks for the seat, with what the account may do on the map now. */
    synchronized boolean claim(int mapId, @NotNull String sessionId, boolean canEdit) {
        final Room room = rooms.get(mapId);
        final Integer accountId = room != null ? room.accountOf(sessionId) : null;
        if (accountId == null) {
            return false;
        }
        updatePermission(mapId, accountId, canEdit);
        return canEdit && takeSeat(room, accountId, room.members.get(accountId).name);
    }

    /**
     * Takes the seat, or keeps it, to save the map. The caller has checked that the account can edit it.
     *
     * @return false when somebody else has it
     */
    synchronized boolean takeSeatToSave(int mapId, int accountId, @NotNull String name) {
        final Room room = rooms.computeIfAbsent(mapId, id -> new Room());
        return takeSeat(room, accountId, name);
    }

    /** An account in the room can now edit the map, or can not any more. */
    synchronized void updatePermission(int mapId, int accountId, boolean canEdit) {
        final Room room = rooms.get(mapId);
        if (room == null) {
            return;
        }
        final Member member = room.members.get(accountId);
        if (member != null && member.canEdit != canEdit) {
            member.canEdit = canEdit;
            room.changed();
        }
        if (!canEdit) {
            releaseSeat(room, accountId);
        }
    }

    /**
     * Takes an account that lost its access out of the room.
     *
     * @return its connections, for the caller to close
     */
    @NotNull
    synchronized Set<String> expel(int mapId, int accountId) {
        final Room room = rooms.get(mapId);
        if (room == null) {
            return Set.of();
        }
        releaseSeat(room, accountId);
        final Member member = room.members.remove(accountId);
        if (member == null) {
            return Set.of();
        }
        room.changed();
        return new HashSet<>(member.tabs.keySet());
    }

    /** The cursor to show to the room, or empty when it is to be dropped. */
    @NotNull
    synchronized Optional<Cursor> moveCursor(int mapId, @NotNull String sessionId, @NotNull CursorPosition position) {
        final Room room = rooms.get(mapId);
        final Integer accountId = room != null ? room.accountOf(sessionId) : null;
        if (accountId == null) {
            return Optional.empty();
        }
        final Instant now = clock.instant();
        if (room.isSeatOf(accountId)) {
            room.seat.lastActivity = now;
        }

        final boolean hidden = position.x() == null || position.y() == null;
        if (!hidden && !(Double.isFinite(position.x()) && Double.isFinite(position.y()))) {
            return Optional.empty();
        }
        final Member member = room.members.get(accountId);
        final Tab tab = member.tabs.get(sessionId);
        // A hidden cursor always goes through, or it would stay on the map.
        if (!tab.cursors.admits(now) && !hidden) {
            return Optional.empty();
        }
        return Optional.of(new Cursor(tab.cursorId, member.id, hidden ? null : position.x(),
                hidden ? null : position.y()));
    }

    /** Whether an action of the connection is to be passed on: only the editor of the map makes them. */
    synchronized boolean admitAction(int mapId, @NotNull String sessionId) {
        final Member editor = editorOf(mapId, sessionId);
        return editor != null && editor.tabs.get(sessionId).actions.admits(clock.instant());
    }

    /** The activity to show to the room, or empty when it is to be dropped. */
    @NotNull
    synchronized Optional<ShownActivity> showActivity(int mapId, @NotNull String sessionId, @NotNull Activity activity) {
        final Member editor = editorOf(mapId, sessionId);
        if (editor == null) {
            return Optional.empty();
        }
        final Tab tab = editor.tabs.get(sessionId);
        // The end of the typing always goes through, or the text would stay on the map.
        if (!tab.activities.admits(clock.instant()) && activity.editing() != null) {
            return Optional.empty();
        }
        final List<Integer> topics = activity.topics() == null ? List.of()
                : activity.topics().stream().filter(Objects::nonNull).limit(MAX_SELECTED_TOPICS).toList();
        return Optional.of(new ShownActivity(tab.cursorId, editor.id, topics, activity.editing(),
                activity.editing() != null ? activity.text() : null));
    }

    /** Who is connected with the session, when it is the editor of the map and may still edit it. */
    @Nullable
    private Member editorOf(int mapId, @NotNull String sessionId) {
        final Room room = rooms.get(mapId);
        final Integer accountId = room != null ? room.accountOf(sessionId) : null;
        if (accountId == null || !room.isSeatOf(accountId) || !room.members.get(accountId).canEdit) {
            return null;
        }
        room.seat.lastActivity = clock.instant();
        return room.members.get(accountId);
    }

    /** Frees the seats nobody came back to, and those of idle editors somebody else could use. */
    synchronized void expire() {
        ended.values().removeIf(end -> end.isBefore(clock.instant().minus(ENDED_TIME)));
        new ArrayList<>(rooms.entrySet()).forEach(entry -> {
            final Room room = entry.getValue();
            final Seat seat = room.seat;
            if (seat != null) {
                final boolean wanted = room.members.entrySet().stream()
                        .anyMatch(e -> e.getKey() != seat.accountId && e.getValue().canEdit);
                if (isExpired(seat) || (wanted && isIdle(seat))) {
                    room.seat = null;
                    room.changed();
                }
            }
            removeIfEmpty(entry.getKey(), room);
        });
    }

    /** Who is in the room, for each room that changed since the last call. */
    @NotNull
    synchronized Map<Integer, Presence> takeChanges() {
        final Map<Integer, Presence> result = new LinkedHashMap<>();
        rooms.forEach((mapId, room) -> {
            if (room.dirty) {
                room.dirty = false;
                result.put(mapId, room.presence());
            }
        });
        return result;
    }

    synchronized int size() {
        return rooms.size();
    }

    private boolean takeSeat(@NotNull Room room, int accountId, @NotNull String name) {
        final Seat current = room.seat;
        if (current != null && current.accountId != accountId && !isExpired(current) && !isIdle(current)) {
            return false;
        }

        final Instant now = clock.instant();
        final boolean connected = room.members.containsKey(accountId);
        if (current == null || current.accountId != accountId || current.leaving) {
            room.changed();
        }
        room.seat = new Seat(accountId, name, now);
        room.seat.expiresAt = connected ? null : now.plus(SAVE_TIME);
        return true;
    }

    private static void releaseSeat(@NotNull Room room, int accountId) {
        if (room.isSeatOf(accountId)) {
            room.seat = null;
            room.changed();
        }
    }

    private boolean isExpired(@NotNull Seat seat) {
        return seat.expiresAt != null && !clock.instant().isBefore(seat.expiresAt);
    }

    private boolean isIdle(@NotNull Seat seat) {
        return !clock.instant().isBefore(seat.lastActivity.plus(IDLE_TIME));
    }

    private void removeIfEmpty(int mapId, @NotNull Room room) {
        if (room.members.isEmpty() && room.seat == null) {
            rooms.remove(mapId);
        }
    }

    private static final class Room {
        /** By account, in the order they came. */
        private final Map<Integer, Member> members = new LinkedHashMap<>();
        // Starts from the clock, so that a room built again (a restart of the API, or after everybody
        // left) continues with higher versions than the ones the browsers saw.
        private long version = System.currentTimeMillis();
        private boolean dirty;
        @Nullable
        private Seat seat;

        void changed() {
            version++;
            dirty = true;
        }

        boolean isSeatOf(int accountId) {
            return seat != null && seat.accountId == accountId;
        }

        @Nullable
        Integer accountOf(@NotNull String sessionId) {
            return members.entrySet().stream()
                    .filter(entry -> entry.getValue().tabs.containsKey(sessionId))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(null);
        }

        int freeColor() {
            int color = 0;
            while (isColorUsed(color)) {
                color++;
            }
            return color;
        }

        private boolean isColorUsed(int color) {
            return members.values().stream().anyMatch(member -> member.color == color);
        }

        @NotNull
        Presence presence() {
            final List<Person> people = new ArrayList<>();
            members.forEach((accountId, member) -> people.add(new Person(member.id, member.name, member.color,
                    member.canEdit, isSeatOf(accountId))));
            final SeatState state = seat == null ? SeatState.FREE : seat.leaving ? SeatState.LEAVING : SeatState.HELD;
            return new Presence(version, people, state, seat != null ? seat.name : null);
        }
    }

    private static final class Member {
        private final String id = UUID.randomUUID().toString();
        private final String name;
        private final int color;
        private final Map<String, Tab> tabs = new HashMap<>();
        private boolean canEdit;

        Member(@NotNull String name, int color) {
            this.name = name;
            this.color = color;
        }
    }

    private static final class Tab {
        private final String cursorId = UUID.randomUUID().toString();
        private final Rate cursors = new Rate(MAX_CURSORS_PER_SECOND);
        private final Rate actions = new Rate(MAX_ACTIONS_PER_SECOND);
        private final Rate activities = new Rate(MAX_ACTIVITIES_PER_SECOND);
    }

    /** How many messages of a kind are let through each second. */
    private static final class Rate {
        private final int limit;
        private long second;
        private int count;

        Rate(int limit) {
            this.limit = limit;
        }

        boolean admits(@NotNull Instant now) {
            if (now.getEpochSecond() != second) {
                second = now.getEpochSecond();
                count = 0;
            }
            count++;
            return count <= limit;
        }
    }

    private static final class Seat {
        private final int accountId;
        private final String name;
        private Instant lastActivity;
        /** Set while the account is not connected to the room. */
        @Nullable
        private Instant expiresAt;
        /** Its connection ended and it may come back. */
        private boolean leaving;

        Seat(int accountId, @NotNull String name, @NotNull Instant lastActivity) {
            this.accountId = accountId;
            this.name = name;
            this.lastActivity = lastActivity;
        }
    }
}
