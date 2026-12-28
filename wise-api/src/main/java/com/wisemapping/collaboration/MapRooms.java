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
import java.util.concurrent.ThreadLocalRandom;

/**
 * Who is on each map, and which account has its editor seat. Kept in memory: it is right for one API
 * instance only.
 *
 * <p>The seat only restricts who edits among those who may. It never grants anything: callers read the
 * permission of the account from the database, and pass it in.
 *
 * <p>While several tabs have a map open it is shared (see {@link LiveMap}): everybody who can edit it does, and
 * there is no seat.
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
    /** A browser waits for the answer to the ones it sent: this is only for one that does not behave. */
    private static final int MAX_ACTIONS_PER_SECOND = 300;
    /** A browser sends about five a second. */
    private static final int MAX_ACTIVITIES_PER_SECOND = 15;
    /** Somebody asks for a topic when they start to write or to drag, and while they drag it over others. */
    private static final int MAX_LOCKS_PER_SECOND = 50;
    private static final int MAX_SELECTED_TOPICS = 200;
    /** Of the text being typed, that is shown to the rest. */
    static final int MAX_SHOWN_TEXT = 12_000;
    /** More tabs than a map has open at once: each one gives the ids of its new topics from its own share. */
    static final int ID_SLOTS = 1024;

    /** How long the end of a connection is remembered: longer than any of its messages may wait. */
    private static final Duration ENDED_TIME = Duration.ofMinutes(5);

    private final Clock clock;
    private final Map<Integer, Room> rooms = new HashMap<>();
    /** The connections that ended, and when. */
    private final Map<String, Instant> ended = new HashMap<>();

    MapRooms(@NotNull Clock clock) {
        this.clock = clock;
    }

    record Entrance(@NotNull String personId, @NotNull String cursorId, @NotNull Presence presence, int idSlot) {
    }

    /** A tab that may change the map now. */
    record Editor(int accountId, @NotNull String personId, @NotNull String cursorId) {
    }

    /**
     * Enters the room, and takes the seat when it is free and the account can edit the map.
     *
     * @param shares whether the tab can edit the map along with others
     * @return empty when the connection has ended: its messages wait in a queue, so this one may be read
     * after the end, and nobody would ever take that person out of the room
     */
    @NotNull
    synchronized Optional<Entrance> join(int mapId, @NotNull String sessionId, int accountId, @NotNull String name,
                                         boolean canEdit, boolean shares) {
        if (ended.containsKey(sessionId)) {
            return Optional.empty();
        }
        final Room room = rooms.computeIfAbsent(mapId, id -> new Room());
        final Member member = room.members.computeIfAbsent(accountId, id -> new Member(name, room.freeColor()));
        final Tab tab = member.tabs.computeIfAbsent(sessionId, id -> new Tab(shares, room.nextIdSlot()));
        member.canEdit = canEdit;
        room.changed();

        if (canEdit) {
            takeSeat(room, accountId, name);
        } else {
            releaseSeat(room, accountId);
        }
        return Optional.of(new Entrance(member.id, tab.cursorId, room.presence(), tab.idSlot));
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
        // The rest are told how many tabs each one has.
        room.changed();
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

    /** Every room with somebody. */
    @NotNull
    synchronized Set<Integer> mapIds() {
        return new HashSet<>(rooms.keySet());
    }

    /** The rooms that an account is in, or has the seat of. */
    @NotNull
    synchronized List<Integer> mapsOf(int accountId) {
        return rooms.keySet().stream().filter(mapId -> accountsIn(mapId).contains(accountId)).toList();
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

    /**
     * An account in the room can now edit the map, or can not any more.
     *
     * @return its connections, when it can not
     */
    @NotNull
    synchronized Set<String> updatePermission(int mapId, int accountId, boolean canEdit) {
        final Room room = rooms.get(mapId);
        if (room == null) {
            return Set.of();
        }
        final Member member = room.members.get(accountId);
        if (member != null && member.canEdit != canEdit) {
            member.canEdit = canEdit;
            room.changed();
        }
        if (!canEdit) {
            releaseSeat(room, accountId);
        }
        return canEdit || member == null ? Set.of() : new HashSet<>(member.tabs.keySet());
    }

    @NotNull
    synchronized Optional<Presence> presenceOf(int mapId) {
        return Optional.ofNullable(rooms.get(mapId)).map(Room::presence);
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

    /** The tab, when it may change the map now. */
    @NotNull
    synchronized Optional<Editor> findEditor(int mapId, @NotNull String sessionId) {
        final Member member = editorOf(mapId, sessionId);
        return member == null ? Optional.empty() : Optional.of(new Editor(rooms.get(mapId).accountOf(sessionId),
                member.id, member.tabs.get(sessionId).cursorId));
    }

    /** Whether one more change of an editor is let through. */
    synchronized boolean admitsAction(int mapId, @NotNull String sessionId) {
        final Tab tab = tabOf(mapId, sessionId);
        return tab != null && tab.actions.admits(clock.instant());
    }

    /** Whether one more request to work on something is. */
    synchronized boolean admitsLock(int mapId, @NotNull String sessionId) {
        final Tab tab = tabOf(mapId, sessionId);
        return tab != null && tab.locks.admits(clock.instant());
    }

    @Nullable
    private Tab tabOf(int mapId, @NotNull String sessionId) {
        final Room room = rooms.get(mapId);
        final Integer accountId = room != null ? room.accountOf(sessionId) : null;
        return accountId == null ? null : room.members.get(accountId).tabs.get(sessionId);
    }

    /**
     * Whether the map is to be shared: several tabs that know how to have it open, and somebody can edit it. Not
     * while somebody edits it on a page from before that, which would not get the changes of the rest.
     */
    synchronized boolean wantsSharing(int mapId) {
        final Room room = rooms.get(mapId);
        if (room == null) {
            return false;
        }
        final long tabs = room.members.values().stream().mapToLong(Member::sharingTabs).sum();
        final boolean isEditable = room.members.values().stream()
                .anyMatch(member -> member.canEdit && member.sharingTabs() > 0);
        final Member holder = room.seat == null ? null : room.members.get(room.seat.accountId);
        final boolean isHeldByOldPage = holder != null && holder.sharingTabs() < holder.tabs.size();
        return tabs > 1 && isEditable && !isHeldByOldPage;
    }

    /** The maps that are not shared and should be. */
    @NotNull
    synchronized List<Integer> mapsToShare() {
        return rooms.entrySet().stream()
                .filter(entry -> !entry.getValue().shared && wantsSharing(entry.getKey()))
                .map(Map.Entry::getKey)
                .toList();
    }

    /**
     * From now on everybody edits the map, or, when it is not shared, whoever takes the seat.
     *
     * @return whether it was not so already
     */
    synchronized boolean setShared(int mapId, boolean shared) {
        final Room room = rooms.get(mapId);
        if (room == null || room.shared == shared) {
            return false;
        }
        room.shared = shared;
        room.seat = null;
        room.changed();
        if (!shared) {
            room.members.entrySet().stream()
                    .filter(entry -> entry.getValue().canEdit)
                    .findFirst()
                    .ifPresent(entry -> takeSeat(room, entry.getKey(), entry.getValue().name));
        }
        return true;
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
        final String text = activity.editing() == null || activity.text() == null ? null
                : activity.text().substring(0, Math.min(activity.text().length(), MAX_SHOWN_TEXT));
        return Optional.of(new ShownActivity(tab.cursorId, editor.id, topics, activity.editing(), text));
    }

    /** Who is connected with the session, when that tab may change the map now. */
    @Nullable
    private Member editorOf(int mapId, @NotNull String sessionId) {
        final Room room = rooms.get(mapId);
        final Integer accountId = room != null ? room.accountOf(sessionId) : null;
        final Member member = accountId == null ? null : room.members.get(accountId);
        if (member == null || !member.canEdit) {
            return null;
        }
        if (room.shared) {
            return member.tabs.get(sessionId).shares ? member : null;
        }
        if (!room.isSeatOf(accountId)) {
            return null;
        }
        room.seat.lastActivity = clock.instant();
        return member;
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
        if (room.shared) {
            return false;
        }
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
        if (room.members.isEmpty() && room.seat == null && !room.shared) {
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
        private boolean shared;
        /** Starts anywhere: a page may not know yet the topics of one that just left. */
        private int lastIdSlot = ThreadLocalRandom.current().nextInt(ID_SLOTS);
        @Nullable
        private Seat seat;

        int nextIdSlot() {
            lastIdSlot = (lastIdSlot + 1) % ID_SLOTS;
            return lastIdSlot;
        }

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
                    member.canEdit, isSeatOf(accountId), member.tabs.size())));
            if (shared) {
                // The pages from before see that the map is taken, and follow what is saved.
                final String editor = members.values().stream()
                        .filter(member -> member.canEdit && member.sharingTabs() > 0)
                        .map(member -> member.name)
                        .findFirst()
                        .orElse(null);
                return new Presence(version, people, SeatState.HELD, editor, true);
            }
            final SeatState state = seat == null ? SeatState.FREE : seat.leaving ? SeatState.LEAVING : SeatState.HELD;
            return new Presence(version, people, state, seat != null ? seat.name : null, false);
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

        int sharingTabs() {
            return (int) tabs.values().stream().filter(tab -> tab.shares).count();
        }
    }

    private static final class Tab {
        private final String cursorId = UUID.randomUUID().toString();
        private final Rate cursors = new Rate(MAX_CURSORS_PER_SECOND);
        private final Rate actions = new Rate(MAX_ACTIONS_PER_SECOND);
        private final Rate activities = new Rate(MAX_ACTIVITIES_PER_SECOND);
        private final Rate locks = new Rate(MAX_LOCKS_PER_SECOND);
        private final boolean shares;
        private final int idSlot;

        Tab(boolean shares, int idSlot) {
            this.shares = shares;
            this.idSlot = idSlot;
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
