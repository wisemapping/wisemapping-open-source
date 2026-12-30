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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompEncoder;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketSessionDecorator;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Ends the connections of browsers. For a browser an ERROR frame is final, and it does not come back; after any
 * other end it connects again.
 *
 * <p>Also knows which maps each connection listens to: a subscription to a map's topics gets what they send
 * whether its browser joined the room or not, so whoever loses the access to a map must lose these connections
 * too, not only the tabs in its room.
 */
@Component
class StompConnections {
    private static final Logger logger = LoggerFactory.getLogger(StompConnections.class);
    /** How long the reason waits for what is being sent, before the connection is closed without it. */
    private static final long REASON_WAIT_MS = 2_000;

    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    /** For each map, the connections subscribed to its destinations, with their accounts. */
    private final Map<Integer, Map<String, Integer>> listeners = new HashMap<>();
    private final StompEncoder encoder = new StompEncoder();

    /** Knows the connections, to be able to end them. */
    @NotNull
    WebSocketHandler follow(@NotNull WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(@NotNull WebSocketSession session) throws Exception {
                final Connection connection = new Connection(session);
                connections.put(session.getId(), connection);
                super.afterConnectionEstablished(connection);
            }

            @Override
            public void afterConnectionClosed(@NotNull WebSocketSession session, @NotNull CloseStatus status)
                    throws Exception {
                forget(session.getId());
                super.afterConnectionClosed(session, status);
            }
        };
    }

    /**
     * For a browser that may not have the connection: sends an ERROR frame with the reason, and closes it.
     *
     * <p>Not through the channel of the messages: when another one is being sent to the same browser, Spring puts
     * the frame in a queue and closes the connection without sending it.
     */
    void close(@NotNull String sessionId, @NotNull String reason) {
        final StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.ERROR);
        headers.setMessage(reason);
        final Connection connection = forget(sessionId);
        if (connection != null) {
            connection.end(new TextMessage(encoder.encode(headers.getMessageHeaders(), new byte[0])));
        }
    }

    /**
     * For a message that could not be attended because of the API, such as when the database does not answer: the
     * browser would wait for its answer for ever, and this way it tries again.
     */
    void drop(@NotNull String sessionId) {
        final Connection connection = forget(sessionId);
        if (connection != null) {
            connection.end(CloseStatus.SERVER_ERROR);
        }
    }

    /**
     * A subscription to a destination of the map was accepted. It counts until the connection ends: after an
     * UNSUBSCRIBE the connection is still taken for a listener, and closing it only makes the browser connect
     * again.
     */
    synchronized void listens(@NotNull String sessionId, int accountId, int mapId) {
        // Not for one that has already ended: nothing would forget it.
        if (connections.containsKey(sessionId)) {
            listeners.computeIfAbsent(mapId, id -> new HashMap<>()).put(sessionId, accountId);
        }
    }

    /** The accounts with a connection that listens to the map. */
    @NotNull
    synchronized Set<Integer> accountsListening(int mapId) {
        return new HashSet<>(listeners.getOrDefault(mapId, Map.of()).values());
    }

    /** The maps that a connection listens to. */
    @NotNull
    synchronized Set<Integer> mapIds() {
        return new HashSet<>(listeners.keySet());
    }

    /** The maps that a connection of the account listens to. */
    @NotNull
    synchronized Set<Integer> mapsListenedBy(int accountId) {
        final Set<Integer> result = new HashSet<>();
        listeners.forEach((mapId, sessions) -> {
            if (sessions.containsValue(accountId)) {
                result.add(mapId);
            }
        });
        return result;
    }

    /** Closes, with the reason, every connection of the account that listens to the map. */
    void closeListeners(int mapId, int accountId, @NotNull String reason) {
        final Set<String> sessionIds = new HashSet<>();
        synchronized (this) {
            listeners.getOrDefault(mapId, Map.of()).forEach((sessionId, account) -> {
                if (account == accountId) {
                    sessionIds.add(sessionId);
                }
            });
        }
        // Outside the lock: it waits for what is being sent.
        sessionIds.forEach(sessionId -> close(sessionId, reason));
    }

    @Nullable
    private synchronized Connection forget(@NotNull String sessionId) {
        listeners.values().removeIf(sessions -> sessions.remove(sessionId) != null && sessions.isEmpty());
        return connections.remove(sessionId);
    }

    /** Sends one message at a time, also those of this class. */
    private static final class Connection extends WebSocketSessionDecorator {
        private final ReentrantLock sending = new ReentrantLock();

        Connection(@NotNull WebSocketSession session) {
            super(session);
        }

        @Override
        public void sendMessage(@NotNull WebSocketMessage<?> message) throws IOException {
            sending.lock();
            try {
                super.sendMessage(message);
            } finally {
                sending.unlock();
            }
        }

        void end(@NotNull TextMessage reason) {
            try {
                if (sending.tryLock(REASON_WAIT_MS, TimeUnit.MILLISECONDS)) {
                    try {
                        super.sendMessage(reason);
                    } finally {
                        sending.unlock();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException e) {
                logger.debug("Connection {} ended before knowing why: {}", getId(), e.getMessage());
            }
            // The status that STOMP closes with after an ERROR frame.
            end(CloseStatus.PROTOCOL_ERROR);
        }

        void end(@NotNull CloseStatus status) {
            try {
                close(status);
            } catch (IOException e) {
                logger.debug("Connection {} was already closed: {}", getId(), e.getMessage());
            }
        }
    }
}
