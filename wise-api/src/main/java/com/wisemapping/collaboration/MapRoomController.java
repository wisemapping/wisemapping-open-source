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
import com.wisemapping.model.Account;
import com.wisemapping.security.UserDetails;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.annotation.SubscribeMapping;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The STOMP messages of the map rooms. {@link StompSecurityInterceptor} has checked who sends them. */
@Controller
public class MapRoomController {
    private static final Logger logger = LoggerFactory.getLogger(MapRoomController.class);

    @Autowired
    private MapRoomService mapRoomService;

    @Autowired
    private StompConnections connections;

    /**
     * What a tab tells when it joins, in headers of its frame: that it can edit along with others, and, when it
     * comes back after a cut, its copy of the map and where it was, as {@code epoch:seq}.
     */
    private static final String SHARES_HEADER = "shares";
    private static final String COPY_HEADER = "copy";
    private static final String POSITION_HEADER = "position";
    private static final Pattern POSITION = Pattern.compile("(\\d{1,18}):(\\d{1,18})");

    /** Not answered when the connection has ended meanwhile. */
    @SubscribeMapping("/maps/{id}/room")
    @Nullable
    public Joined join(@DestinationVariable int id,
                       @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                       SimpMessageHeaderAccessor headers,
                       Principal principal) throws AccessDeniedSecurityException {
        return mapRoomService.join(id, sessionId, accountOf(principal), arrivalOf(headers)).orElse(null);
    }

    @NotNull
    private static Arrival arrivalOf(@NotNull SimpMessageHeaderAccessor headers) {
        if (!"true".equals(headers.getFirstNativeHeader(SHARES_HEADER))) {
            return Arrival.OLD_PAGE;
        }
        final String position = headers.getFirstNativeHeader(POSITION_HEADER);
        final Matcher matcher = POSITION.matcher(position == null ? "" : position);
        final boolean isBack = matcher.matches();
        return new Arrival(true, headers.getFirstNativeHeader(COPY_HEADER),
                isBack ? Long.parseLong(matcher.group(1)) : 0, isBack ? Long.parseLong(matcher.group(2)) : 0);
    }

    @MessageMapping("/maps/{id}/cursor")
    public void moveCursor(@DestinationVariable int id,
                           @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                           @Payload CursorPosition position) {
        mapRoomService.moveCursor(id, sessionId, position);
    }

    @MessageMapping("/maps/{id}/action")
    public void play(@DestinationVariable int id,
                     @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                     @Payload ActionRequest action) {
        mapRoomService.play(id, sessionId, action);
    }

    @MessageMapping("/maps/{id}/lock")
    public void lock(@DestinationVariable int id,
                     @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId,
                     @Payload LockRequest request) {
        mapRoomService.lock(id, sessionId, request);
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

    @MessageExceptionHandler
    public void refused(@NotNull AccessDeniedSecurityException e,
                        @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId) {
        connections.close(sessionId, "The map is not shared with you any more");
    }

    /** A message that can not be read is of a browser that does not behave: it gets nothing. */
    @MessageExceptionHandler
    public void unreadable(@NotNull MessagingException e) {
        logger.debug("STOMP message ignored: {}", e.getMessage());
    }

    /** Such as when the database does not answer. Without this, the browser would wait for ever. */
    @MessageExceptionHandler
    public void failed(@NotNull RuntimeException e,
                       @Header(SimpMessageHeaderAccessor.SESSION_ID_HEADER) String sessionId) {
        logger.error("A message of a map room could not be attended", e);
        connections.drop(sessionId);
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
