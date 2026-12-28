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
import com.wisemapping.collaboration.RoomMessages.Activity;
import com.wisemapping.collaboration.RoomMessages.CursorPosition;
import com.wisemapping.collaboration.RoomMessages.Joined;
import com.wisemapping.exceptions.AccessDeniedSecurityException;
import com.wisemapping.exceptions.MapBeingEditedException;
import com.wisemapping.model.Account;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/**
 * The room of each map: the people who have it open, and which of them edits it.
 *
 * <p>One account at a time has the editor seat. The seat is not a permission: it only chooses among the
 * accounts whose role on the map lets them edit it, which is read from the database each time.
 */
public interface MapRoomService {

    /**
     * Enters the room of a map shared with the account; the first one who can edit it gets the seat.
     *
     * @return empty when the connection ended before it could enter
     */
    @NotNull
    Optional<Joined> join(int mapId, @NotNull String sessionId, @NotNull Account account) throws AccessDeniedSecurityException;

    /** The person closed the map: the seat is free at once. */
    void leave(int mapId, @NotNull String sessionId);

    /** The connection ended: the seat waits a moment for the person to come back. */
    void disconnected(@NotNull String sessionId);

    /** Asks for the seat, which is given only when it is free and the account can edit the map. */
    void claim(int mapId, @NotNull String sessionId, @NotNull Account account);

    /** Shows the cursor of the connection to the rest of the room. */
    void moveCursor(int mapId, @NotNull String sessionId, @NotNull CursorPosition position);

    /** Passes a change of the editor on to the room, before it is saved. Ignored from anybody else. */
    void showAction(int mapId, @NotNull String sessionId, @NotNull Action action);

    /** Shows the room what the editor is doing. Ignored from anybody else. */
    void showActivity(int mapId, @NotNull String sessionId, @NotNull Activity activity);

    /**
     * To be called before the content of a map is changed, once the caller has checked that the account
     * can edit it.
     *
     * @throws MapBeingEditedException when another account is editing the map
     */
    void takeSeatToSave(int mapId, @NotNull Account account) throws MapBeingEditedException;

    /**
     * Tells the room that the content of the map changed. To be called once it is in the database.
     *
     * @param action  the last action of the editor it includes, if it is known: see {@link ActionMark}
     * @param version the version it was saved as, needed only with an action
     */
    void announceSaved(int mapId, @Nullable String action, @Nullable String version);
}
