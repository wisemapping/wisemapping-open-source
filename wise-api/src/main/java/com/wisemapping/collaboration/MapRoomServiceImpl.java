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
import com.wisemapping.collaboration.RoomMessages.ActionRequest;
import com.wisemapping.collaboration.RoomMessages.Activity;
import com.wisemapping.collaboration.RoomMessages.Arrival;
import com.wisemapping.collaboration.RoomMessages.Cursor;
import com.wisemapping.collaboration.RoomMessages.CursorPosition;
import com.wisemapping.collaboration.RoomMessages.Joined;
import com.wisemapping.collaboration.RoomMessages.LiveState;
import com.wisemapping.collaboration.RoomMessages.LockRequest;
import com.wisemapping.collaboration.RoomMessages.Reason;
import com.wisemapping.collaboration.RoomMessages.Rejected;
import com.wisemapping.collaboration.RoomMessages.Saved;
import com.wisemapping.exceptions.AccessDeniedSecurityException;
import com.wisemapping.exceptions.MapBeingEditedException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.Account;
import com.wisemapping.service.AccountClosedEvent;
import com.wisemapping.service.CollaboratorsChangedEvent;
import com.wisemapping.service.MapMembership;
import com.wisemapping.service.MindmapService;
import com.wisemapping.service.SavedVersion;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Service("mapRoomService")
public class MapRoomServiceImpl implements MapRoomService {
    private static final Logger logger = LoggerFactory.getLogger(MapRoomServiceImpl.class);
    private static final Duration EXPIRATION_PERIOD = Duration.ofSeconds(2);
    /** How often who is on each map is checked again, whatever happened that nobody told the rooms. */
    private static final Duration PERMISSIONS_PERIOD = Duration.ofMinutes(1);
    private static final Duration PERMISSIONS_RETRY = Duration.ofSeconds(2);
    private static final Pattern COPY = Pattern.compile("[A-Za-z0-9-]{1,40}");

    @Autowired
    @Qualifier("mindmapService")
    private MindmapService mindmapService;

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private MapHashes mapHashes;

    @Autowired
    private StompConnections connections;

    @Autowired
    private LiveMaps liveMaps;

    // The broker's own scheduler: the one of the @Scheduled jobs may be busy for hours.
    @Autowired
    @Qualifier("messageBrokerTaskScheduler")
    private TaskScheduler taskScheduler;

    private final MapRooms rooms = new MapRooms(Clock.systemUTC());

    @Nullable
    private ScheduledFuture<?> expiration;

    /** One thread of its own: it waits for the database, and the broker's scheduler also sends the heartbeats. */
    private final ScheduledExecutorService permissions = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("room-permissions").daemon().factory());
    /** The maps whose permissions could not be read, to be tried again. */
    private final Set<Integer> retries = ConcurrentHashMap.newKeySet();

    @PostConstruct
    void start() {
        liveMaps.start(new LiveMaps.Room() {
            @Override
            public boolean wantsSharing(int mapId) {
                return rooms.wantsSharing(mapId);
            }

            @Override
            public void setShared(int mapId, boolean shared) {
                if (rooms.setShared(mapId, shared)) {
                    announceChanges();
                }
            }

            @Override
            public void close(int mapId) {
                rooms.accountsIn(mapId).forEach(accountId -> expel(mapId, accountId, "The map was deleted"));
                announceChanges();
            }

            @Override
            public void tell(int mapId, @NotNull Object message) {
                final boolean isAction = message instanceof Action || message instanceof Rejected;
                send(mapId, isAction ? "/actions" : "", message);
            }
        });
        expiration = taskScheduler.scheduleWithFixedDelay(() -> {
            rooms.expire();
            announceChanges();
            rooms.mapsToShare().forEach(liveMaps::shareSoon);
        }, EXPIRATION_PERIOD);
        permissions.scheduleWithFixedDelay(this::updateAllPermissions, PERMISSIONS_PERIOD.toMillis(),
                PERMISSIONS_PERIOD.toMillis(), TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        if (expiration != null) {
            expiration.cancel(false);
        }
        permissions.shutdownNow();
        liveMaps.stop();
    }

    /** Sends a message to those who have the map open. */
    private void send(int mapId, @NotNull String topic, @NotNull Object message) {
        mapHashes.hashOf(mapId).ifPresent(
                hash -> messagingTemplate.convertAndSend("/topic/maps/" + hash + topic, message));
    }

    @Override
    @NotNull
    public Optional<Joined> join(int mapId, @NotNull String sessionId, @NotNull Account account,
                                 @NotNull Arrival arrival) throws AccessDeniedSecurityException {
        final MapMembership membership = mindmapService.findMembership(account.getId(), mapId)
                .orElseThrow(() -> new AccessDeniedSecurityException(mapId, account));
        final Optional<MapRooms.Entrance> entrance = rooms.join(mapId, sessionId, account.getId(),
                account.getFullName(), membership.canEdit(), arrival.shares());
        if (entrance.isEmpty()) {
            return Optional.empty();
        }
        // Before answering, so that whoever comes knows at once how the map is edited.
        liveMaps.shareIfWanted(mapId);
        announceChanges();

        // Read once the seat is taken: the previous editor may have saved in between, and whoever edits
        // next must start from that version.
        final Optional<SavedVersion> saved = mindmapService.findSavedVersion(mapId);
        final LiveState live = arrival.shares() ? liveMaps.stateFor(mapId, arrival) : null;
        return Optional.of(new Joined(entrance.get().personId(), entrance.get().cursorId(),
                rooms.presenceOf(mapId).orElse(entrance.get().presence()),
                saved.map(SavedVersion::version).orElse(null),
                saved.map(version -> version.isSavedBy(account.getId())).orElse(false), false, live,
                entrance.get().idSlot(), MapRooms.ID_SLOTS));
    }

    @Override
    public void leave(int mapId, @NotNull String sessionId) {
        leave(mapId, sessionId, true);
        announceChanges();
    }

    @Override
    public void disconnected(@NotNull String sessionId) {
        rooms.end(sessionId).forEach(mapId -> leave(mapId, sessionId, false));
        announceChanges();
    }

    @Override
    public void claim(int mapId, @NotNull String sessionId, @NotNull Account account) {
        final boolean canEdit = mindmapService.findMembership(account.getId(), mapId)
                .map(MapMembership::canEdit)
                .orElse(false);
        if (!rooms.claim(mapId, sessionId, canEdit)) {
            logger.debug("Seat of map {} not given to account {} (can edit: {})", mapId, account.getId(), canEdit);
        }
        announceChanges();
    }

    @Override
    public void moveCursor(int mapId, @NotNull String sessionId, @NotNull CursorPosition position) {
        rooms.moveCursor(mapId, sessionId, position).ifPresent(cursor -> showCursor(mapId, cursor));
    }

    @Override
    public void play(int mapId, @NotNull String sessionId, @NotNull ActionRequest request) {
        final String copy = request.copy();
        if (copy == null || !COPY.matcher(copy).matches() || request.number() <= 0) {
            // It does not say which change it is, so there is nothing to answer to.
            return;
        }
        final Optional<MapRooms.Editor> editor = rooms.findEditor(mapId, sessionId);
        if (editor.isEmpty()) {
            liveMaps.reject(mapId, request, Reason.PERMISSION);
        } else if (!rooms.admitsAction(mapId, sessionId)) {
            liveMaps.reject(mapId, request, Reason.RATE);
        } else {
            liveMaps.play(mapId, sessionId, editor.get(), request);
        }
    }

    @Override
    public void lock(int mapId, @NotNull String sessionId, @NotNull LockRequest request) {
        // What somebody stops working on always goes through, or nobody else could for a while.
        if (request.kind() == null || rooms.admitsLock(mapId, sessionId)) {
            rooms.findEditor(mapId, sessionId).ifPresent(editor -> liveMaps.lock(mapId, sessionId, editor, request));
        }
    }

    @Override
    public void showActivity(int mapId, @NotNull String sessionId, @NotNull Activity activity) {
        rooms.showActivity(mapId, sessionId, activity)
                .ifPresent(shown -> send(mapId, "/activity", shown));
    }

    @Override
    public void changeContent(int mapId, @NotNull Account account, @NotNull ContentChange change)
            throws WiseMappingException, IOException {
        liveMaps.change(mapId, isShared -> {
            final boolean allowed = !isShared && rooms.takeSeatToSave(mapId, account.getId(), account.getFullName());
            announceChanges();
            if (!allowed) {
                throw new MapBeingEditedException(mapId, account);
            }
            announceSaved(mapId, change.save());
        });
    }

    @Override
    public void replaceContent(int mapId, @NotNull Account account, @NotNull ContentChange change)
            throws WiseMappingException, IOException {
        liveMaps.change(mapId, isShared -> {
            if (!isShared && !rooms.takeSeatToSave(mapId, account.getId(), account.getFullName())) {
                throw new MapBeingEditedException(mapId, account);
            }
            announceChanges();
            announceSaved(mapId, change.save());
        });
    }

    @Override
    @NotNull
    public Optional<SharedDocument> findSharedDocument(int mapId) {
        return liveMaps.findDocument(mapId);
    }

    private void announceSaved(int mapId, @Nullable String version) {
        send(mapId, "", new Saved(version, 0, 0));
    }

    /** On another thread: the database session of this one still has the map as it was. */
    @TransactionalEventListener(fallbackExecution = true)
    void collaboratorsChanged(@NotNull CollaboratorsChangedEvent event) {
        permissions.execute(() -> updatePermissions(event.mapId()));
    }

    /** An account was suspended or removed: it leaves every room at once. */
    @TransactionalEventListener(fallbackExecution = true)
    void accountClosed(@NotNull AccountClosedEvent event) {
        permissions.execute(() -> {
            final Set<Integer> mapIds = new HashSet<>(rooms.mapsOf(event.accountId()));
            mapIds.addAll(connections.mapsListenedBy(event.accountId()));
            mapIds.forEach(this::updatePermissions);
        });
    }

    void updateAllPermissions() {
        final Set<Integer> mapIds = new HashSet<>(rooms.mapIds());
        mapIds.addAll(connections.mapIds());
        mapIds.forEach(this::updatePermissions);
    }

    private void updatePermissions(int mapId) {
        try {
            applyPermissions(mapId);
        } catch (RuntimeException e) {
            logger.error("The permissions on map {} could not be read, it will be tried again", mapId, e);
            if (retries.add(mapId)) {
                permissions.schedule(() -> {
                    retries.remove(mapId);
                    updatePermissions(mapId);
                }, PERMISSIONS_RETRY.toMillis(), TimeUnit.MILLISECONDS);
            }
        }
    }

    /**
     * Whoever can not edit the map any more stops doing it, and whoever has no access leaves the room. That includes
     * the connections that only listen to the map's topics, without having joined the room.
     */
    private void applyPermissions(int mapId) {
        final Set<Integer> accountIds = new HashSet<>(rooms.accountsIn(mapId));
        accountIds.addAll(connections.accountsListening(mapId));
        for (final int accountId : accountIds) {
            final Optional<MapMembership> membership = mindmapService.findMembership(accountId, mapId);
            if (membership.isPresent()) {
                rooms.updatePermission(mapId, accountId, membership.get().canEdit())
                        .forEach(sessionId -> liveMaps.unlock(mapId, sessionId));
            } else {
                expel(mapId, accountId, "The map is not shared with you any more");
            }
        }
        announceChanges();
    }

    /** Leaving the room is not enough: the connection would still get what its topics send. */
    private void expel(int mapId, int accountId, @NotNull String reason) {
        rooms.expel(mapId, accountId).forEach(sessionId -> {
            liveMaps.unlock(mapId, sessionId);
            connections.close(sessionId, reason);
        });
        connections.closeListeners(mapId, accountId, reason);
    }

    private void leave(int mapId, @NotNull String sessionId, boolean closed) {
        rooms.leave(mapId, sessionId, closed).ifPresent(cursor -> showCursor(mapId, cursor));
        liveMaps.unlock(mapId, sessionId);
    }

    private void showCursor(int mapId, @NotNull Cursor cursor) {
        send(mapId, "/cursors", cursor);
    }

    private void announceChanges() {
        rooms.takeChanges().forEach((mapId, presence) -> send(mapId, "", presence));
    }
}
