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
import com.wisemapping.model.Account;
import com.wisemapping.security.UserDetails;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.annotation.SubscribeMapping;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;

/** The STOMP messages of the map rooms. {@link StompSecurityInterceptor} has checked who sends them. */
@Controller
public class MapRoomController {

    @Autowired
    private MapRoomService mapRoomService;

    /** Not answered when the connection has ended meanwhile. */
    @SubscribeMapping("/maps/{id}/room")
    @Nullable
    public Joined join(@DestinationVariable int id,
                       @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                       Principal principal) throws AccessDeniedSecurityException {
        return mapRoomService.join(id, sessionId, accountOf(principal)).orElse(null);
    }

    @MessageMapping("/maps/{id}/cursor")
    public void moveCursor(@DestinationVariable int id,
                           @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                           @Payload CursorPosition position) {
        mapRoomService.moveCursor(id, sessionId, position);
    }

    @MessageMapping("/maps/{id}/action")
    public void showAction(@DestinationVariable int id,
                           @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                           @Payload Action action) {
        mapRoomService.showAction(id, sessionId, action);
    }

    @MessageMapping("/maps/{id}/activity")
    public void showActivity(@DestinationVariable int id,
                             @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                             @Payload Activity activity) {
        mapRoomService.showActivity(id, sessionId, activity);
    }

    @MessageMapping("/maps/{id}/claim")
    public void claim(@DestinationVariable int id,
                      @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                      Principal principal) {
        mapRoomService.claim(id, sessionId, accountOf(principal));
    }

    @MessageMapping("/maps/{id}/leave")
    public void leave(@DestinationVariable int id,
                      @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId) {
        mapRoomService.leave(id, sessionId);
    }

    @EventListener
    public void disconnected(@NotNull SessionDisconnectEvent event) {
        mapRoomService.disconnected(event.getSessionId());
    }

    @NotNull
    private static Account accountOf(@NotNull Principal principal) {
        return ((UserDetails) ((Authentication) principal).getPrincipal()).getUser();
    }
}
