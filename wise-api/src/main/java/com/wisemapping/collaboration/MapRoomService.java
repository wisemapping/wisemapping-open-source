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

import com.wisemapping.collaboration.RoomMessages.ActionRequest;
import com.wisemapping.collaboration.RoomMessages.Activity;
import com.wisemapping.collaboration.RoomMessages.Arrival;
import com.wisemapping.collaboration.RoomMessages.CursorPosition;
import com.wisemapping.collaboration.RoomMessages.Joined;
import com.wisemapping.collaboration.RoomMessages.LockRequest;
import com.wisemapping.exceptions.AccessDeniedSecurityException;
import com.wisemapping.exceptions.MapBeingEditedException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.Account;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.Optional;

/**
 * The room of each map: the people who have it open, and what they do to it.
 *
 * <p>While a single tab has a map open, that browser edits it and saves it. With more, the map is shared: the API
 * keeps it in memory, takes the changes of everybody, tells them to the rest, and saves it. Somebody whose page is
 * from before that edits it alone, and the rest view it.
 *
 * <p>None of this grants a permission: who can edit a map is read from the database.
 */
public interface MapRoomService {

    /**
     * Enters the room of a map shared with the account.
     *
     * @return empty when the connection ended before it could enter
     */
    @NotNull
    Optional<Joined> join(int mapId, @NotNull String sessionId, @NotNull Account account, @NotNull Arrival arrival)
            throws AccessDeniedSecurityException;

    /** The person closed the map: when it was only theirs to edit, it is free at once. */
    void leave(int mapId, @NotNull String sessionId);

    /** The connection ended: the map waits a moment for the person to come back. */
    void disconnected(@NotNull String sessionId);

    /** Asks to be the one who edits a map that is not shared: given only if nobody is and the account can edit it. */
    void claim(int mapId, @NotNull String sessionId, @NotNull Account account);

    /** Shows the cursor of the connection to the rest of the room. */
    void moveCursor(int mapId, @NotNull String sessionId, @NotNull CursorPosition position);

    /** Plays a change on a shared map and tells the room, or tells its tab to take it back. */
    void play(int mapId, @NotNull String sessionId, @NotNull ActionRequest request);

    /** Keeps what somebody works on from the rest, unless one of them came first. */
    void lock(int mapId, @NotNull String sessionId, @NotNull LockRequest request);

    /** Shows the room what somebody who edits the map is doing. Ignored from anybody else. */
    void showActivity(int mapId, @NotNull String sessionId, @NotNull Activity activity);

    /** Changes the content of a map in the database. */
    interface ContentChange {
        /** @return the version saved, when it is known */
        String save() throws WiseMappingException, IOException;
    }

    /**
     * Changes the content of a map from outside its room, and tells the room. The caller has checked that the
     * account can edit it.
     *
     * @throws MapBeingEditedException when the map is shared, or somebody else is editing it
     */
    void changeContent(int mapId, @NotNull Account account, @NotNull ContentChange change)
            throws WiseMappingException, IOException;

    /**
     * The same, for a change that is meant to take the place of what is there, such as an old version: with a shared
     * map, what everybody did is saved before it, and everybody goes on from the new content.
     */
    void replaceContent(int mapId, @NotNull Account account, @NotNull ContentChange change)
            throws WiseMappingException, IOException;

    /**
     * A shared map as it is now, which may not be in the database yet.
     *
     * @param sequence the last change it has, as {@code epoch:seq}
     */
    record SharedDocument(@NotNull String xml, @NotNull String sequence) {
        /** Tells a browser which is the last change the map it downloads has. */
        public static final String HEADER = "X-Map-Sequence";
    }

    /** Empty when the map is not shared: it is as the database has it. */
    @NotNull
    Optional<SharedDocument> findSharedDocument(int mapId);
}
