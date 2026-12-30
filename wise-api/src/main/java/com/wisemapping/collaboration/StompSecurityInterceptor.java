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

import com.wisemapping.model.MapHash;
import com.wisemapping.security.JwtAuthenticator;
import com.wisemapping.security.UserDetails;
import com.wisemapping.service.MindmapService;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.wisemapping.security.JwtTokenUtil.BEARER_TOKEN_PREFIX;

/**
 * Checks every STOMP frame a browser sends. What is not listed here is refused, and the connection
 * closed.
 *
 * <p>The destinations are matched whole, with the hash of the map: the simple broker accepts wildcards in a
 * subscription ({@code /topic/maps/*} would listen to every room), and delivers what is sent straight to
 * {@code /topic} (a browser could forge the server's messages).
 */
@Component
public class StompSecurityInterceptor implements ChannelInterceptor {
    private static final Logger logger = LoggerFactory.getLogger(StompSecurityInterceptor.class);

    private static final Pattern SUBSCRIPTION = Pattern
            .compile("/topic/maps/(" + MapHash.REGEX + ")(?:/(?:cursors|actions|activity))?|/app/maps/("
                    + MapHash.REGEX + ")/room");
    private static final Pattern MESSAGE = Pattern
            .compile("/app/maps/" + MapHash.REGEX + "/(?:cursor|action|activity|lock|claim|leave)");

    /** A browser subscribes to five destinations when it opens a map. */
    private static final int MAX_QUERIES_PER_SECOND = 30;
    private static final String RATE = StompSecurityInterceptor.class.getName() + ".rate";

    // Lazy: the channels these frames go through are built before the persistence beans.
    @Autowired
    @Lazy
    private JwtAuthenticator jwtAuthenticator;

    @Autowired
    @Lazy
    @Qualifier("mindmapService")
    private MindmapService mindmapService;

    @Autowired
    private MapHashes mapHashes;

    @Autowired
    private StompConnections connections;

    @Override
    @Nullable
    public Message<?> preSend(@NotNull Message<?> message, @NotNull MessageChannel channel) {
        final StompHeaderAccessor headers = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        final StompCommand command = headers != null ? headers.getCommand() : null;
        if (command == null) {
            // A heartbeat, or a message of Spring's own such as the end of the connection.
            return message;
        }

        try {
            check(command, headers);
            return message;
        } catch (AccessDeniedException e) {
            // Not thrown: Spring would log the frame, which may carry a session token.
            logger.debug("STOMP {} refused: {}", command, e.getMessage());
            connections.close(headers.getSessionId(), e.getMessage());
            return null;
        } catch (RuntimeException e) {
            // Not a refusal, such as when the database does not answer: the browser is to try again.
            logger.error("STOMP {} could not be checked", command, e);
            connections.drop(headers.getSessionId());
            return null;
        }
    }

    private void check(@NotNull StompCommand command, @NotNull StompHeaderAccessor headers) {
        switch (command) {
            case CONNECT, STOMP -> headers.setUser(authenticate(headers));
            case SUBSCRIBE -> {
                checkRate(headers);
                checkSubscription(headers.getSessionId(), headers.getUser(), headers.getDestination());
            }
            // Not answered with the room's state: the handlers ignore whoever has not joined it.
            case SEND -> {
                userOf(headers.getUser());
                if (headers.getDestination() == null || !MESSAGE.matcher(headers.getDestination()).matches()) {
                    throw new AccessDeniedException("Destination not allowed");
                }
                if (headers.getDestination().endsWith("/claim")) {
                    checkRate(headers);
                }
            }
            case UNSUBSCRIBE, DISCONNECT -> {
                // Always allowed.
            }
            default -> throw new AccessDeniedException("Frame not allowed: " + command);
        }
    }

    /** Of the frames that read the database. The rest have their own limits, see {@link MapRooms}. */
    private static void checkRate(@NotNull StompHeaderAccessor headers) {
        final Map<String, Object> session = headers.getSessionAttributes();
        // The frames of a connection arrive one after another.
        if (session != null && !((Rate) session.computeIfAbsent(RATE, key -> new Rate(MAX_QUERIES_PER_SECOND)))
                .admits(Instant.now())) {
            throw new AccessDeniedException("Too many requests");
        }
    }

    @NotNull
    private Authentication authenticate(@NotNull StompHeaderAccessor headers) {
        final String header = headers.getFirstNativeHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_TOKEN_PREFIX)) {
            throw new AccessDeniedException("Authentication required");
        }
        final UserDetails user = jwtAuthenticator.authenticate(header.substring(BEARER_TOKEN_PREFIX.length()))
                .orElseThrow(() -> new AccessDeniedException("Authentication required"));
        return new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
    }

    private void checkSubscription(@Nullable String sessionId, @Nullable Principal principal,
                                   @Nullable String destination) {
        final UserDetails user = userOf(principal);
        final Matcher matcher = SUBSCRIPTION.matcher(destination != null ? destination : "");
        if (!matcher.matches()) {
            throw new AccessDeniedException("Destination not allowed");
        }
        final int mapId = mapHashes.findId(matcher.group(1) != null ? matcher.group(1) : matcher.group(2))
                .filter(id -> mindmapService.findMembership(user.getUserId(), id).isPresent())
                .orElseThrow(() -> new AccessDeniedException("The map is not shared with the user"));
        // Whether it joins the room or not: it gets what the map's topics send, until it loses the access.
        if (sessionId != null) {
            connections.listens(sessionId, user.getUserId(), mapId);
        }
    }

    @NotNull
    private static UserDetails userOf(@Nullable Principal principal) {
        if (principal instanceof Authentication authentication
                && authentication.getPrincipal() instanceof UserDetails user) {
            return user;
        }
        throw new AccessDeniedException("Authentication required");
    }
}
