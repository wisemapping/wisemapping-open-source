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
import com.wisemapping.collaboration.RoomMessages.Arrival;
import com.wisemapping.collaboration.RoomMessages.LiveEnded;
import com.wisemapping.collaboration.RoomMessages.LiveState;
import com.wisemapping.collaboration.RoomMessages.LockRequest;
import com.wisemapping.collaboration.RoomMessages.Reason;
import com.wisemapping.collaboration.RoomMessages.Rejected;
import com.wisemapping.collaboration.RoomMessages.Saved;
import com.wisemapping.exceptions.InvalidMindmapException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.mindmap.live.LiveMindmap;
import com.wisemapping.mindmap.live.MapAction;
import com.wisemapping.mindmap.live.UnsupportedMapException;
import com.wisemapping.validator.HtmlContentValidator;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.stream.Stream;

/**
 * The maps that several tabs have open: from the second one, and until only one is left, each {@link LiveMap} is
 * kept here, takes the changes of everybody and is saved.
 *
 * <p>There are two locks, always taken in this order. The one of the map's content is held by whoever reads it
 * from the database or writes it there: a save of a browser, the start and the end of the sharing, the saves of
 * the API. The monitor of the {@code LiveMap} is held by each change, and never while waiting for the database.
 */
@Component
class LiveMaps {
    private static final Logger logger = LoggerFactory.getLogger(LiveMaps.class);
    private static final Duration PERIOD = Duration.ofMillis(250);
    /** Few: they only wait for the database. */
    private static final int THREADS = 4;
    /** Several maps may use the same one: they only wait a little more. */
    private static final int CONTENT_LOCKS = 256;
    /**
     * How long a request, or somebody who joins, waits for the content of a map. Requests hold a connection to the
     * database meanwhile: without an end, a few of them on one map left none for the rest.
     */
    private static final Duration CONTENT_WAIT = Duration.ofSeconds(5);
    /** How long it waits after each failed save in a row: the database may be down, and there may be many maps. */
    private static final List<Duration> RETRIES = Stream.of(1, 2, 5, 10, 30).map(Duration::ofSeconds).toList();

    /** What the room of a map does for it. */
    interface Room {
        boolean wantsSharing(int mapId);

        void setShared(int mapId, boolean shared);

        void tell(int mapId, @NotNull Object message);

        /** The map does not exist any more: everybody leaves. */
        void close(int mapId);
    }

    /** Changes the content of a map, knowing whether it is shared. */
    interface Change {
        void run(boolean isShared) throws WiseMappingException, IOException;
    }

    private static final class Entry {
        private final LiveMap map;
        private ScheduledFuture<?> task;
        /** Since when a single tab is left. */
        @Nullable
        private Instant alone;
        /** The saves that failed in a row, and when to try again. */
        private int failures;
        @Nullable
        private volatile Instant retryAt;

        Entry(@NotNull LiveMap map) {
            this.map = map;
        }
    }

    @Autowired
    private LiveMapStore store;

    @Autowired
    private HtmlContentValidator htmlContentValidator;

    @Autowired
    private JsonMapper jsonMapper;

    @Value("${app.collaboration.several-editors:true}")
    private boolean enabled;

    /** How long a map stays shared with a single tab: a reload of the other one does not end it. */
    @Value("${app.collaboration.alone-seconds:15}")
    private int aloneSeconds;

    /** See {@link LiveMap#SAVE_DELAY}. */
    @Value("${app.collaboration.save-delay-seconds:5}")
    private int saveDelaySeconds;

    @Value("${app.collaboration.max-save-delay-seconds:30}")
    private int maxSaveDelaySeconds;

    private final Clock clock = Clock.systemUTC();
    private final Map<Integer, Entry> entries = new ConcurrentHashMap<>();
    /** Those that can not be shared, as they can not be read here: until their content changes. */
    private final Set<Integer> unsupported = ConcurrentHashMap.newKeySet();
    private final ReentrantLock[] contentLocks = new ReentrantLock[CONTENT_LOCKS];
    private Room room;
    private ScheduledExecutorService executor;

    void start(@NotNull Room owner) {
        room = owner;
        for (int i = 0; i < CONTENT_LOCKS; i++) {
            contentLocks[i] = new ReentrantLock();
        }
        executor = Executors.newScheduledThreadPool(THREADS,
                Thread.ofPlatform().name("live-maps-", 0).daemon().factory());
    }

    /** The API stops: nothing is left only in memory. */
    void stop() {
        executor.shutdown();
        entries.forEach((mapId, entry) -> {
            final ReentrantLock lock = lockContent(mapId, CONTENT_WAIT);
            if (lock == null) {
                // Saved anyway: the other choice is to lose it.
                logger.warn("Shared map {} is saved while something else changes it", mapId);
            }
            try {
                save(mapId, entry);
            } finally {
                if (lock != null) {
                    lock.unlock();
                }
            }
        });
    }

    /** @return null when it is still taken after that time */
    @Nullable
    private ReentrantLock lockContent(int mapId, @NotNull Duration wait) {
        final ReentrantLock result = contentLocks[Math.floorMod(mapId, CONTENT_LOCKS)];
        try {
            return result.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS) ? result : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    void shareSoon(int mapId) {
        if (enabled && !unsupported.contains(mapId)) {
            try {
                executor.execute(() -> shareIfWanted(mapId));
            } catch (RejectedExecutionException e) {
                logger.debug("The API is stopping: map {} is not shared", mapId);
            }
        }
    }

    /** Starts to share the map, when several tabs have it open. If it is busy now, it is tried again in a moment. */
    void shareIfWanted(int mapId) {
        if (!enabled || entries.containsKey(mapId) || !room.wantsSharing(mapId)) {
            return;
        }
        final ReentrantLock lock = lockContent(mapId, CONTENT_WAIT);
        if (lock == null) {
            logger.warn("Map {} is not shared yet: its content is busy", mapId);
            return;
        }
        try {
            if (entries.containsKey(mapId) || !room.wantsSharing(mapId)) {
                return;
            }
            final Optional<LiveMapStore.StoredMap> stored = store.load(mapId);
            if (stored.isEmpty()) {
                return;
            }
            final Entry entry = new Entry(new LiveMap(mapId, stored.get().xml(), stored.get().version(), clock,
                    Duration.ofSeconds(saveDelaySeconds), Duration.ofSeconds(maxSaveDelaySeconds)));
            synchronized (entry.map) {
                entries.put(mapId, entry);
                room.setShared(mapId, true);
                room.tell(mapId, entry.map.announcement());
            }
            entry.task = executor.scheduleWithFixedDelay(() -> tend(mapId, entry), PERIOD.toMillis(),
                    PERIOD.toMillis(), TimeUnit.MILLISECONDS);
            unsupported.remove(mapId);
        } catch (UnsupportedMapException e) {
            unsupported.add(mapId);
            logger.warn("Map {} can only be edited by one person at a time: {}", mapId, e.getMessage());
        } catch (IOException | RuntimeException e) {
            logger.error("Map {} could not be shared", mapId, e);
        } finally {
            lock.unlock();
        }
    }

    /** Every moment, while the map is shared. */
    private void tend(int mapId, @NotNull Entry entry) {
        try {
            final boolean isSaveDue;
            synchronized (entry.map) {
                if (entry.map.isEnded()) {
                    return;
                }
                // Everybody may have left for a moment while it started, and taken with them that it is shared.
                room.setShared(mapId, true);
                entry.map.expireLocks().ifPresent(locks -> room.tell(mapId, locks));
                isSaveDue = entry.map.isSaveDue();
            }
            final boolean isWanted = room.wantsSharing(mapId);
            if (isWanted) {
                entry.alone = null;
            } else if (entry.alone == null) {
                entry.alone = clock.instant();
            }
            final boolean isOver = entry.alone != null
                    && !clock.instant().isBefore(entry.alone.plusSeconds(aloneSeconds));
            final boolean isWaiting = entry.retryAt != null && clock.instant().isBefore(entry.retryAt);
            if ((isSaveDue || isOver) && !isWaiting) {
                // Without waiting: whoever has it saves these changes too, or it is taken in the next turn.
                final ReentrantLock lock = lockContent(mapId, Duration.ZERO);
                if (lock == null) {
                    return;
                }
                try {
                    if (save(mapId, entry) && isOver && !room.wantsSharing(mapId)) {
                        end(mapId, entry);
                    }
                } finally {
                    lock.unlock();
                }
            }
        } catch (RuntimeException | Error e) {
            // Tried again in a moment: an exception would stop the task, and nothing would save the map.
            logger.error("Shared map {} could not be tended", mapId, e);
        }
    }

    /** Whoever is left goes on alone. Not when they did something meanwhile: it is to be saved first. */
    private void end(int mapId, @NotNull Entry entry) {
        synchronized (entry.map) {
            if (entry.map.isUnsaved()) {
                return;
            }
            forget(mapId, entry);
            room.setShared(mapId, false);
            room.tell(mapId, new LiveEnded(entry.map.epoch(), entry.map.seq(), entry.map.version()));
        }
    }

    private void forget(int mapId, @NotNull Entry entry) {
        entry.map.end();
        entries.remove(mapId, entry);
        if (entry.task != null) {
            entry.task.cancel(false);
        }
    }

    /**
     * Writes the map to the database. The content of the map is locked.
     *
     * @return false when it failed: the changes stay in memory and it is tried again
     * @see Entry#retryAt
     */
    private boolean save(int mapId, @NotNull Entry entry) {
        final LiveMindmap mindmap;
        final long seq;
        final Integer editorId;
        final String expected;
        synchronized (entry.map) {
            if (entry.map.isEnded() || !entry.map.isUnsaved()) {
                return true;
            }
            mindmap = entry.map.mindmap();
            seq = entry.map.seq();
            editorId = entry.map.lastEditorId();
            expected = entry.map.version();
        }
        try {
            final Optional<String> version = store.save(mapId, mindmap.toXml(), editorId, expected);
            entry.failures = 0;
            entry.retryAt = null;
            if (version.isEmpty()) {
                deleted(mapId, entry);
                return true;
            }
            synchronized (entry.map) {
                entry.map.saved(seq, version.get());
                room.tell(mapId, new Saved(version.get(), entry.map.epoch(), seq));
            }
            return true;
        } catch (WiseMappingException | RuntimeException e) {
            // One that is not valid will not be the next time either, unless somebody changes it.
            final int step = e instanceof InvalidMindmapException ? RETRIES.size() - 1
                    : Math.min(entry.failures, RETRIES.size() - 1);
            entry.retryAt = clock.instant().plus(RETRIES.get(step));
            entry.failures++;
            if (entry.failures == 1) {
                logger.error("Shared map {} could not be saved, it will be tried again", mapId, e);
            } else {
                logger.error("Shared map {} could not be saved, {} times now: {}", mapId, entry.failures, e.toString());
            }
            return false;
        }
    }

    private void deleted(int mapId, @NotNull Entry entry) {
        logger.info("Shared map {} was deleted", mapId);
        synchronized (entry.map) {
            forget(mapId, entry);
            room.setShared(mapId, false);
            room.close(mapId);
        }
    }

    @Nullable
    LiveState stateFor(int mapId, @NotNull Arrival arrival) {
        final Entry entry = entries.get(mapId);
        if (entry == null) {
            return null;
        }
        synchronized (entry.map) {
            return entry.map.isEnded() ? null : entry.map.stateFor(arrival);
        }
    }

    @NotNull
    Optional<MapRoomService.SharedDocument> findDocument(int mapId) {
        final Entry entry = entries.get(mapId);
        if (entry == null) {
            return Optional.empty();
        }
        final LiveMindmap mindmap;
        final String sequence;
        synchronized (entry.map) {
            if (entry.map.isEnded()) {
                return Optional.empty();
            }
            mindmap = entry.map.mindmap();
            sequence = entry.map.epoch() + ":" + entry.map.seq();
        }
        return Optional.of(new MapRoomService.SharedDocument(mindmap.toXml(), sequence));
    }

    void play(int mapId, @NotNull String sessionId, @NotNull MapRooms.Editor editor, @NotNull ActionRequest request) {
        answer(mapId, request, (map, copy) -> play(map, mapId, sessionId, editor, copy, request));
    }

    /** Answers a change that is not even tried. */
    void reject(int mapId, @NotNull ActionRequest request, @NotNull Reason reason) {
        answer(mapId, request, (map, copy) -> new Rejected(copy, request.number(), reason));
    }

    /**
     * Every change of the current order gets an answer. One of a previous order, or of a map that is not shared any
     * more, does not: its tab is told how the map is edited now and sends it again, while with a refusal it would
     * take it back.
     */
    private void answer(int mapId, @NotNull ActionRequest request, @NotNull BiFunction<LiveMap, String, Object> play) {
        final Entry entry = entries.get(mapId);
        final String copy = request.copy();
        if (entry == null || copy == null) {
            return;
        }
        synchronized (entry.map) {
            if (entry.map.isEnded() || request.epoch() != entry.map.epoch()) {
                return;
            }
            if (entry.map.isKnown(copy, request.number())) {
                // Its answer may have been lost. The rest know that they have it by its place.
                entry.map.findAccepted(copy, request.number()).ifPresent(action -> room.tell(mapId, action));
                return;
            }
            room.tell(mapId, play.apply(entry.map, copy));
        }
    }

    /** @return what the room is told: the change, or that it is refused */
    @NotNull
    private Object play(@NotNull LiveMap map, int mapId, @NotNull String sessionId, @NotNull MapRooms.Editor editor,
                        @NotNull String copy, @NotNull ActionRequest request) {
        Reason reason;
        try {
            final MapAction action = jsonMapper.treeToValue(request.action(), MapAction.class);
            // The same checks as when a browser saves the map.
            htmlContentValidator.validateMapXml(mapId, action.part());
            final Optional<Action> played = map.play(sessionId, editor.accountId(), copy, request.number(), action);
            if (played.isPresent()) {
                return played.get();
            }
            reason = Reason.LOCKED;
        } catch (ChangeRefusedException e) {
            reason = e.reason();
            logger.info("Change of map {} refused to account {}: {}", mapId, editor.accountId(), e.getMessage());
        } catch (UnsupportedMapException | WiseMappingException | RuntimeException | StackOverflowError e) {
            // It comes from a browser: anything may be wrong with it. The map stays as it was.
            reason = Reason.CONTENT;
            logger.warn("Change of map {} refused to account {}: {}", mapId, editor.accountId(), e.toString());
        }
        return new Rejected(copy, request.number(), reason);
    }

    void lock(int mapId, @NotNull String sessionId, @NotNull MapRooms.Editor editor, @NotNull LockRequest request) {
        final Entry entry = entries.get(mapId);
        if (entry != null) {
            synchronized (entry.map) {
                room.tell(mapId, entry.map.lock(sessionId, editor.cursorId(), editor.personId(), request));
            }
        }
    }

    void unlock(int mapId, @NotNull String sessionId) {
        final Entry entry = entries.get(mapId);
        if (entry != null) {
            synchronized (entry.map) {
                entry.map.unlock(sessionId).ifPresent(locks -> room.tell(mapId, locks));
            }
        }
    }

    /**
     * Runs a change of the content of a map that does not come from its room. When the map is shared, what everybody
     * did is saved before it, and everybody goes on from what it leaves.
     */
    void change(int mapId, @NotNull Change change) throws WiseMappingException, IOException {
        final ReentrantLock lock = lockContent(mapId, CONTENT_WAIT);
        if (lock == null) {
            throw new IOException("Map " + mapId + " is busy: something else is changing it");
        }
        try {
            final Entry shared = entries.get(mapId);
            if (shared != null && !save(mapId, shared)) {
                throw new IOException("The changes of map " + mapId + " could not be saved");
            }
            // The save may have found that the map was deleted.
            final Entry entry = entries.get(mapId);
            change.run(entry != null);
            unsupported.remove(mapId);
            if (entry != null) {
                restart(mapId, entry);
            }
        } finally {
            lock.unlock();
        }
    }

    private void restart(int mapId, @NotNull Entry entry) throws IOException {
        final Optional<LiveMapStore.StoredMap> stored = store.load(mapId);
        if (stored.isEmpty()) {
            deleted(mapId, entry);
            return;
        }
        synchronized (entry.map) {
            try {
                entry.map.restart(stored.get().xml(), stored.get().version());
                room.tell(mapId, entry.map.announcement());
            } catch (UnsupportedMapException e) {
                logger.warn("Map {} can not be shared any more: {}", mapId, e.getMessage());
                unsupported.add(mapId);
                forget(mapId, entry);
                room.setShared(mapId, false);
                room.tell(mapId, new LiveEnded(entry.map.epoch(), entry.map.seq(), stored.get().version()));
            }
        }
    }

    /** For the tests. */
    @NotNull
    List<Integer> sharedMaps() {
        return List.copyOf(entries.keySet());
    }
}
