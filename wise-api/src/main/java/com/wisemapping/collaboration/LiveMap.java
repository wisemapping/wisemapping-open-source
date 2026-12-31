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
import com.wisemapping.collaboration.RoomMessages.Live;
import com.wisemapping.collaboration.RoomMessages.LiveState;
import com.wisemapping.collaboration.RoomMessages.Lock;
import com.wisemapping.collaboration.RoomMessages.LockKind;
import com.wisemapping.collaboration.RoomMessages.LockRequest;
import com.wisemapping.collaboration.RoomMessages.Locks;
import com.wisemapping.collaboration.RoomMessages.Reason;
import com.wisemapping.collaboration.RoomMessages.Refusal;
import com.wisemapping.mindmap.live.ActionType;
import com.wisemapping.mindmap.live.LiveMindmap;
import com.wisemapping.mindmap.live.MapAction;
import com.wisemapping.mindmap.live.UnsupportedMapException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * A map while several tabs have it open: the API keeps it in memory, plays on it the changes of everybody in the
 * order they arrive, and saves it shortly after.
 *
 * <p>Not thread-safe: whoever uses it holds its monitor, also while telling the room, so that everybody gets the
 * changes in the same order.
 */
final class LiveMap {
    /**
     * How long after the last change it is saved, by default ({@code app.collaboration.save-delay-seconds})... Each
     * save writes the whole map, a new object of the bucket and one to delete, so not every few seconds. What a crash
     * loses meanwhile is not lost: each browser keeps its own changes until it is told they are saved, and sends them
     * again to the server that starts.
     */
    static final Duration SAVE_DELAY = Duration.ofSeconds(5);
    /** ...and the longest a change waits, while people keep editing ({@code max-save-delay-seconds}). */
    static final Duration MAX_SAVE_DELAY = Duration.ofSeconds(30);
    /** Who works on something says so again more often than this. */
    static final Duration LOCK_TIME = Duration.ofSeconds(90);
    /** The changes that somebody who comes back after a cut may have missed. With more, they download the map. */
    static final int MAX_LOG = 300;
    /** And about how many characters: one change may be many topics, pasted at once. */
    static final int MAX_LOG_SIZE = 1_000_000;
    /** About what each id, or other small thing, of a change takes. */
    private static final int ITEM_SIZE = 20;
    private static final int MAX_LOCKED_TOPICS = 200;

    private static final AtomicLong LAST_EPOCH = new AtomicLong();

    private record HeldLock(@NotNull Lock lock, @NotNull Instant expiresAt) {
    }

    private final int mapId;
    private final Clock clock;
    /** By connection. */
    private final Map<String, HeldLock> locks = new LinkedHashMap<>();
    private long locksVersion = System.currentTimeMillis();

    private LiveMindmap mindmap;
    private long epoch;
    private long seq;
    private final Deque<Action> log = new ArrayDeque<>();
    private long logSize;
    /** The last number accepted of each copy. */
    private final Map<String, Long> accepted = new HashMap<>();

    private long savedSeq;
    private String version;
    @Nullable
    private Integer lastEditorId;
    @Nullable
    private Instant firstUnsaved;
    @Nullable
    private Instant lastChange;
    private final Duration saveDelay;
    private final Duration maxSaveDelay;
    private boolean ended;

    LiveMap(int mapId, @NotNull String xml, @NotNull String version, @NotNull Clock clock)
            throws UnsupportedMapException {
        this(mapId, xml, version, clock, SAVE_DELAY, MAX_SAVE_DELAY);
    }

    LiveMap(int mapId, @NotNull String xml, @NotNull String version, @NotNull Clock clock, @NotNull Duration saveDelay,
            @NotNull Duration maxSaveDelay) throws UnsupportedMapException {
        this.mapId = mapId;
        this.clock = clock;
        this.saveDelay = saveDelay;
        this.maxSaveDelay = maxSaveDelay;
        restart(xml, version);
    }

    /** Starts another order, from what the database has now. */
    void restart(@NotNull String xml, @NotNull String savedVersion) throws UnsupportedMapException {
        final LiveMindmap saved = LiveMindmap.parse(String.valueOf(mapId), xml).normalized();
        if (!saved.isWithinLimits()) {
            // Nothing done to it could be saved.
            throw new UnsupportedMapException("It has too many topics, or too deep");
        }
        mindmap = saved;
        version = savedVersion;
        // Higher than any of before a restart of the API too.
        epoch = LAST_EPOCH.updateAndGet(last -> Math.max(last + 1, clock.millis()));
        seq = 0;
        savedSeq = 0;
        log.clear();
        logSize = 0;
        accepted.clear();
        firstUnsaved = null;
        lastChange = null;
    }

    @NotNull
    Live announcement() {
        return new Live(epoch, seq, version);
    }

    long epoch() {
        return epoch;
    }

    long seq() {
        return seq;
    }

    @NotNull
    String version() {
        return version;
    }

    @NotNull
    LiveMindmap mindmap() {
        return mindmap;
    }

    @Nullable
    Integer lastEditorId() {
        return lastEditorId;
    }

    boolean isEnded() {
        return ended;
    }

    void end() {
        ended = true;
    }

    /** What a tab that joins needs. */
    @NotNull
    LiveState stateFor(@NotNull RoomMessages.Arrival arrival) {
        final boolean continues = arrival.epoch() == epoch && arrival.seq() <= seq
                && arrival.seq() >= seq - log.size();
        final List<Action> missed = continues
                ? log.stream().filter(action -> action.seq() > arrival.seq()).toList() : null;
        final long number = arrival.copy() == null ? 0 : accepted.getOrDefault(arrival.copy(), 0L);
        return new LiveState(epoch, seq, savedSeq, number, missed, locks(null));
    }

    boolean isKnown(@NotNull String copy, long number) {
        return number <= accepted.getOrDefault(copy, 0L);
    }

    /** An accepted change, unless it is of long ago. */
    @NotNull
    Optional<Action> findAccepted(@NotNull String copy, long number) {
        return log.stream().filter(action -> action.number() == number && action.copy().equals(copy)).findFirst();
    }

    /**
     * Plays a change on the map.
     *
     * @return the change with its place, or empty when it can not be done now: somebody works on that
     * @throws UnsupportedMapException when it is not a change that this map can have
     * @throws ChangeRefusedException  when the map could not be saved with it
     */
    @NotNull
    Optional<Action> play(@NotNull String sessionId, int accountId, @NotNull String copy, long number,
                          @NotNull MapAction action) throws UnsupportedMapException, ChangeRefusedException {
        if (!action.isConsistent()) {
            throw new IllegalArgumentException("Not what " + action.type() + " does");
        }
        if (isLocked(sessionId, action)) {
            return Optional.empty();
        }
        final LiveMindmap changed = mindmap.play(action);
        if (!changed.isWithinLimits()) {
            // Nothing that anybody did after it could be saved either.
            throw new ChangeRefusedException(Reason.SIZE, "Too many topics, or too deep");
        }
        mindmap = changed;
        seq++;
        final Action result = new Action(copy, number, epoch, seq, action);
        accepted.put(copy, number);
        log.addLast(result);
        logSize += sizeOf(action);
        while (log.size() > MAX_LOG || logSize > MAX_LOG_SIZE) {
            logSize -= sizeOf(log.removeFirst().action());
        }
        lastEditorId = accountId;
        lastChange = clock.instant();
        if (firstUnsaved == null) {
            firstUnsaved = lastChange;
        }
        return Optional.of(result);
    }

    /** About how much memory it takes, in characters. */
    private static long sizeOf(@NotNull MapAction action) {
        final long items = action.changed().size() + action.added().size() + action.removed().size()
                + action.floating().size() + action.collapsed().size()
                + action.children().stream().mapToLong(change -> change.after().size() + change.before().size()).sum()
                + action.features().stream().mapToLong(change -> change.places().size()).sum();
        final long signs = action.features().stream()
                .flatMap(change -> change.removed().stream())
                .flatMap(sign -> sign.attributes().values().stream())
                .mapToLong(value -> value == null ? 0 : value.length())
                .sum();
        final long relationships = Stream.concat(action.relationships().removed().stream(),
                action.relationships().changed().stream()).mapToLong(String::length).sum();
        final MapAction.StickyNotes notes = action.stickyNotes();
        final long noteItems = notes == null ? 0
                : notes.removed().size() + notes.changed().size() + notes.added().size();
        return action.part().length() + (items + noteItems) * ITEM_SIZE + signs + relationships;
    }

    /** {@code lockOfChange} of TopicLock.ts. */
    private boolean isLocked(@NotNull String sessionId, @NotNull MapAction action) {
        final List<Lock> others = locksOfOthers(sessionId);
        if (action.type() == ActionType.CHANGE_LAYOUT) {
            return !others.isEmpty();
        }
        return isContentLocked(others, action.editedTopics())
                || areBranchesLocked(others, action.removed())
                || areBranchesLocked(others, action.movedTopics());
    }

    @NotNull
    private List<Lock> locksOfOthers(@NotNull String sessionId) {
        return locks.entrySet().stream()
                .filter(entry -> !entry.getKey().equals(sessionId))
                .map(entry -> entry.getValue().lock())
                .toList();
    }

    private static boolean isContentLocked(@NotNull List<Lock> others, @NotNull Iterable<Long> topics) {
        for (final long topic : topics) {
            if (others.stream().anyMatch(lock -> lock.kind() != LockKind.DRAG && lock.topics().contains(topic))) {
                return true;
            }
        }
        return false;
    }

    /** Whether somebody works on a topic of these branches, or drags one to it. */
    private boolean areBranchesLocked(@NotNull List<Lock> others, @NotNull Iterable<Long> branches) {
        if (others.isEmpty()) {
            return false;
        }
        for (final long branch : branches) {
            final Set<Long> topics = mindmap.branchIds(branch);
            if (others.stream().anyMatch(lock -> lock.topics().stream().anyMatch(topics::contains)
                    || (lock.target() != null && topics.contains(lock.target())))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lets a tab work on some topics, unless somebody else does. The first one to ask gets them.
     *
     * @return what is to be told to the room
     */
    @NotNull
    Locks lock(@NotNull String sessionId, @NotNull String cursorId, @NotNull String personId,
               @NotNull LockRequest request) {
        locks.remove(sessionId);
        final List<Long> topics = request.topics() == null ? List.of()
                : request.topics().stream().filter(Objects::nonNull).limit(MAX_LOCKED_TOPICS).toList();
        if (request.kind() == null || topics.isEmpty()) {
            return changedLocks(null);
        }
        final List<Lock> others = locksOfOthers(sessionId);
        final boolean refused = request.kind() == LockKind.DRAG ? areBranchesLocked(others, topics)
                : isContentLocked(others, topics);
        if (refused) {
            return changedLocks(new Refusal(cursorId, request.request()));
        }
        locks.put(sessionId, new HeldLock(new Lock(cursorId, personId, request.kind(), topics, request.target()),
                clock.instant().plus(LOCK_TIME)));
        return changedLocks(null);
    }

    /** A tab left. */
    @NotNull
    Optional<Locks> unlock(@NotNull String sessionId) {
        return locks.remove(sessionId) == null ? Optional.empty() : Optional.of(changedLocks(null));
    }

    @NotNull
    Optional<Locks> expireLocks() {
        final Instant now = clock.instant();
        return locks.values().removeIf(lock -> lock.expiresAt().isBefore(now)) ? Optional.of(changedLocks(null))
                : Optional.empty();
    }

    @NotNull
    private Locks changedLocks(@Nullable Refusal refusal) {
        locksVersion++;
        return locks(refusal);
    }

    @NotNull
    private Locks locks(@Nullable Refusal refusal) {
        return new Locks(locksVersion, new ArrayList<>(locks.values().stream().map(HeldLock::lock).toList()), refusal);
    }

    boolean isUnsaved() {
        return savedSeq < seq;
    }

    boolean isSaveDue() {
        final Instant now = clock.instant();
        return isUnsaved() && lastChange != null && firstUnsaved != null
                && (!now.isBefore(lastChange.plus(saveDelay)) || !now.isBefore(firstUnsaved.plus(maxSaveDelay)));
    }

    /** The database has the changes up to this one. */
    void saved(long lastSaved, @NotNull String savedVersion) {
        savedSeq = lastSaved;
        version = savedVersion;
        firstUnsaved = isUnsaved() ? clock.instant() : null;
    }
}
