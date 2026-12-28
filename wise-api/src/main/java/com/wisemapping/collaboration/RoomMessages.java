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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** The messages of a map's room. They name people, but carry no email and no account id. */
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
     */
    public record Person(@NotNull String id, @NotNull String name, int color, boolean canEdit, boolean editing) {
    }

    /**
     * Who is on the map.
     *
     * @param version grows with every change: an older one that arrives late is to be ignored
     * @param editor  the name of who edits the map, or was editing it when it is LEAVING
     */
    public record Presence(@NotNull String type, long version, @NotNull List<Person> people,
                           @NotNull SeatState seat, @Nullable String editor) {
        public Presence(long version, @NotNull List<Person> people, @NotNull SeatState seat,
                        @Nullable String editor) {
            this("presence", version, people, seat, editor);
        }
    }

    /**
     * The answer to joining a room.
     *
     * @param personId             which of the people I am
     * @param cursorId             which of the cursors is mine
     * @param version              what is saved of the map now: a copy made from another one is out of date
     * @param savedByMe            whether the account saved it itself, from this tab or another one
     * @param liveActions          whether this server passes on actions and activity. A browser must not subscribe
     *                             to them otherwise: a server closes the connection on a topic it does not know
     */
    public record Joined(@NotNull String personId, @NotNull String cursorId, @NotNull Presence presence,
                         @Nullable String version, boolean savedByMe, boolean liveActions) {
    }

    /**
     * The content of the map was saved.
     *
     * @param action the last action it includes, as the editor sent it (see {@link ActionMark}). Without it,
     *               the content did not come from an editor that sends its actions
     * @param version the version of the map that has them
     */
    public record Saved(@NotNull String type, @Nullable String action, @Nullable String version) {
        public Saved(@Nullable String action, @Nullable String version) {
            this("saved", action, version);
        }
    }

    /**
     * A finished change, for the rest to see it before it is saved. The save that follows has the last word, so
     * the content of the action is passed on as it comes: it is each browser that checks what it applies.
     *
     * @param copy        the open copy of the map it was made on, whose actions are numbered from 1
     * @param action      what was done
     * @param base        the saved version of the map the copy was last known to be at...
     * @param savedNumber ...and the last action it includes: whoever has that version can apply the next ones
     */
    public record Action(@Nullable String copy, long number, @Nullable Object action, @Nullable String base,
                         long savedNumber) {
    }

    /**
     * What the editor is doing. It is only shown, never applied to the map nor saved.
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
