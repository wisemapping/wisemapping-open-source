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

import com.fasterxml.jackson.annotation.JsonValue;
import com.wisemapping.mindmap.live.MapAction;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;

/**
 * The messages of a map's room. They name people, but carry no email and no account id.
 *
 * <p>There are three kinds: changes of the map ({@link Action}), what is saved of it ({@link Saved}), and what
 * people are doing, which is only shown and never saved ({@link Activity}, {@link Cursor}, {@link Locks}).
 */
public final class RoomMessages {

    private RoomMessages() {
    }

    /** Whether somebody is editing the map. */
    public enum SeatState {
        /** Nobody: whoever can edit the map may start. */
        FREE,
        /** Somebody is editing it. */
        HELD,
        /** The editor left without closing the map: it is kept for them for a moment. */
        LEAVING
    }

    /**
     * Somebody on the map, once for all their tabs.
     *
     * @param id    identifies the person in this room only
     * @param color a small number, different for each person in the room
     * @param tabs  how many tabs they have the map open in: each one edits it on its own
     */
    public record Person(@NotNull String id, @NotNull String name, int color, boolean canEdit, boolean editing,
                         int tabs) {
    }

    /**
     * Who is on the map.
     *
     * @param version grows with every change: an older one that arrives late is to be ignored
     * @param editor  the name of who edits the map, or was editing it when it is LEAVING
     * @param shared  whether everybody who can edit the map does at the same time, and not only one of them
     */
    public record Presence(@NotNull String type, long version, @NotNull List<Person> people,
                           @NotNull SeatState seat, @Nullable String editor, boolean shared) {
        public Presence(long version, @NotNull List<Person> people, @NotNull SeatState seat,
                        @Nullable String editor, boolean shared) {
            this("presence", version, people, seat, editor, shared);
        }
    }

    /**
     * What a tab tells of itself when it joins.
     *
     * @param shares whether it can edit the map along with others. The pages open since before that can not
     * @param copy   its open copy of the map, whose changes are numbered from 1
     * @param epoch  where it was, when it comes back after a cut...
     * @param seq    ...and the last change it has
     */
    public record Arrival(boolean shares, @Nullable String copy, long epoch, long seq) {
        static final Arrival OLD_PAGE = new Arrival(false, null, 0, 0);
    }

    /**
     * The answer to joining a room.
     *
     * @param personId    which of the people I am
     * @param cursorId    which of the cursors is mine
     * @param version     what is saved of the map now: a copy made from another one is out of date
     * @param savedByMe   whether the account saved it itself, from this tab or another one
     * @param liveActions only read by the pages that can not edit along with others: they follow the saves
     * @param live        the changes of the map, while several tabs have it open
     * @param idSlot      the ids of the topics this tab adds leave this rest when divided by {@code idSlots}, so
     *                    that no two tabs give the same one
     */
    public record Joined(@NotNull String personId, @NotNull String cursorId, @NotNull Presence presence,
                         @Nullable String version, boolean savedByMe, boolean liveActions, @Nullable LiveState live,
                         int idSlot, int idSlots) {
    }

    /**
     * Where the changes of a map are for a tab that joins.
     *
     * @param epoch    see {@link Live}
     * @param seq      the last change
     * @param savedSeq the last one that is in the database
     * @param accepted the last change of this copy that was accepted: an answer may have been lost
     * @param actions  those that the tab lacks. Without them, it has to download the map
     */
    public record LiveState(long epoch, long seq, long savedSeq, long accepted, @Nullable List<Action> actions,
                            @NotNull Locks locks) {
    }

    /**
     * From now on the API keeps the map and orders its changes.
     *
     * @param epoch   identifies this order: it is another one each time that the map starts being shared, or is
     *                replaced by an old version of it
     * @param seq     the last change, from which the numbers go on
     * @param version the version of the map in the database that it starts from
     */
    public record Live(@NotNull String type, long epoch, long seq, @NotNull String version) {
        Live(long epoch, long seq, @NotNull String version) {
            this("live", epoch, seq, version);
        }
    }

    /** The map is not shared any more: everything is saved, and whoever stays edits and saves it alone. */
    public record LiveEnded(@NotNull String type, long epoch, long seq, @NotNull String version) {
        LiveEnded(long epoch, long seq, @NotNull String version) {
            this("live-ended", epoch, seq, version);
        }
    }

    /**
     * The content of the map is in the database.
     *
     * @param version what was saved, when it is known
     * @param epoch   the order the save belongs to, 0 when the map is not shared
     * @param seq     the last change it has
     */
    public record Saved(@NotNull String type, @Nullable String version, long epoch, long seq) {
        Saved(@Nullable String version, long epoch, long seq) {
            this("saved", version, epoch, seq);
        }
    }

    /**
     * A finished change, as a tab sends it.
     *
     * @param copy   the open copy of the map it was done on, whose changes are numbered from 1
     * @param epoch  the order it belongs to. One of a previous order is dropped: its tab sends it again
     * @param action a {@link MapAction}
     */
    public record ActionRequest(@Nullable String copy, long number, long epoch, @Nullable JsonNode action) {
    }

    /**
     * A change of the map, that everybody plays in the order of {@code seq}. The tab that did it knows it by its
     * copy and number.
     */
    public record Action(@NotNull String copy, long number, long epoch, long seq, @NotNull MapAction action) {
    }

    /** Why a change was not accepted. */
    public enum Reason {
        /** Somebody works on what it changes. */
        LOCKED,
        /** Who did it can not edit the map now. */
        PERMISSION,
        /** Too many in a second. */
        RATE,
        /** The map would have more topics, or deeper, than a map may. */
        SIZE,
        /** It is not a valid change, or has something that no map may have. */
        CONTENT;

        @JsonValue
        @NotNull
        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** A change that was not accepted: its tab takes it back. */
    public record Rejected(@NotNull String copy, long number, boolean rejected, @NotNull Reason reason) {
        Rejected(@NotNull String copy, long number, @NotNull Reason reason) {
            this(copy, number, true, reason);
        }
    }

    /** What somebody works on, which nobody else can change meanwhile. */
    public enum LockKind {
        TEXT, NOTE, LINK, DRAG
    }

    /**
     * Asks to work on some topics, instead of on those asked for before. To be sent again while it goes on.
     *
     * @param request numbers the requests of a tab, to know which one is refused
     * @param kind    without it, the tab works on nothing now
     * @param target  where they are being dragged to
     */
    public record LockRequest(long request, @Nullable LockKind kind, @Nullable List<Long> topics,
                              @Nullable Long target) {
    }

    /** What a tab of a person works on. */
    public record Lock(@NotNull String cursorId, @NotNull String personId, @NotNull LockKind kind,
                       @NotNull List<Long> topics, @Nullable Long target) {
    }

    /** The tab whose request came after somebody else's. */
    public record Refusal(@NotNull String cursorId, long request) {
    }

    /**
     * Everything being worked on.
     *
     * @param version grows with each change: an older one that arrives late is to be ignored
     */
    public record Locks(@NotNull String type, long version, @NotNull List<Lock> locks, @Nullable Refusal refused) {
        Locks(long version, @NotNull List<Lock> locks, @Nullable Refusal refused) {
            this("locks", version, locks, refused);
        }
    }

    /**
     * What somebody who edits the map is doing. It is only shown, never applied to the map nor saved.
     *
     * @param topics  the selected topics
     * @param editing the topic whose text is being typed
     * @param text    the text typed so far
     */
    public record Activity(@Nullable List<Integer> topics, @Nullable Integer editing, @Nullable String text) {
    }

    /** The activity of a tab of a person. */
    public record ShownActivity(@NotNull String cursorId, @NotNull String personId, @NotNull List<Integer> topics,
                                @Nullable Integer editing, @Nullable String text) {
    }

    /** Where a pointer is, in map coordinates. Without a position, it is not on the map. */
    public record CursorPosition(@Nullable Double x, @Nullable Double y) {
    }

    /** The cursor of one tab of a person. */
    public record Cursor(@NotNull String cursorId, @NotNull String personId, @Nullable Double x,
                         @Nullable Double y) {
    }
}
