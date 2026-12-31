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


package com.wisemapping.dao;

import com.wisemapping.model.Account;
import com.wisemapping.model.ContentLocation;
import com.wisemapping.model.ContentVersion;
import com.wisemapping.model.InactiveMindmap;
import com.wisemapping.model.MapHash;
import com.wisemapping.model.MindMapHistory;
import com.wisemapping.model.Mindmap;
import com.wisemapping.model.MindmapXml;
import com.wisemapping.storage.ContentKind;
import com.wisemapping.storage.ContentOrigin;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.storage.RequestRateLimiter;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Calendar;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Copies to the bucket what a map still has only in the database: its content and each version of its history. The
 * moves on access and the migration job do it with this, one row at a time:
 *
 * <ol>
 *     <li>reads the bytes of the row, in a short transaction;</li>
 *     <li>uploads them as a new object, outside any transaction, in the turn the shared limit gives;</li>
 *     <li>locks the row, and points it to the object only if it is still in the column with the same bytes. If
 *     somebody saved meanwhile, the row is gone, or this transaction fails, the object goes to the garbage.</li>
 * </ol>
 *
 * <p>The column keeps its bytes, so that the map still opens if the bucket is turned off, or the API goes back to a
 * version from before the bucket; {@code map-content-release-database} empties it later, once it has checked the
 * object. Moving a map twice is harmless: the second time it finds nothing in the column only. A map that is being
 * moved (opened while the migration job reaches it) is skipped by the other mover, which would only upload the same
 * contents again and discard them (single API instance).
 */
@Component
public class MapContentMigrator {
    private static final Logger logger = LoggerFactory.getLogger(MapContentMigrator.class);

    /** What a move did: the rows it pointed to the bucket, and those it could not. */
    public record Moved(int rows, int failed) {
        @NotNull
        Moved plus(@NotNull Moved other) {
            return new Moved(rows + other.rows, failed + other.failed);
        }
    }

    private record MapOf(int id, @NotNull String hash, @Nullable Integer creatorId, @Nullable Integer editorId,
                         @NotNull Instant savedAt, boolean currentInColumn, @NotNull List<Integer> historyInColumn) {
    }

    private final EntityManager entityManager;
    private final MapContentStore store;
    private final MapContentGarbageManager garbage;
    private final RequestRateLimiter limiter;
    private final TransactionTemplate transaction;
    /** The maps, and the archived maps, being moved now. */
    private final Set<Integer> moving = ConcurrentHashMap.newKeySet();
    private final Set<Integer> movingInactive = ConcurrentHashMap.newKeySet();

    public MapContentMigrator(@NotNull EntityManager entityManager, @NotNull MapContentStore store,
            @NotNull MapContentGarbageManager garbage, @NotNull RequestRateLimiter limiter,
            @NotNull PlatformTransactionManager transactions) {
        this.entityManager = entityManager;
        this.store = store;
        this.garbage = garbage;
        this.limiter = limiter;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Moves what the map has only in the database, and records where its content is then.
     *
     * @param source what moves it, for the metadata of the objects: {@code access} or {@code migration}
     */
    @NotNull
    public Moved moveMap(int mindmapId, @NotNull String source) {
        if (!store.writesToBucket() || !moving.add(mindmapId)) {
            return new Moved(0, 0);
        }
        try {
            return moveMapNow(mindmapId, source);
        } finally {
            moving.remove(mindmapId);
        }
    }

    @NotNull
    private Moved moveMapNow(int mindmapId, @NotNull String source) {
        final MapOf map = transaction.execute(status -> find(mindmapId));
        if (map == null) {
            return new Moved(0, 0);
        }
        Moved result = new Moved(0, 0);
        try {
            if (map.currentInColumn()) {
                result = result.plus(moveCurrent(map, source));
            }
            for (int historyId : map.historyInColumn()) {
                result = result.plus(moveHistory(map, historyId, source));
            }
        } catch (RuntimeException e) {
            // The bucket fails: the rest of the map waits for the next time.
            logger.warn("The content of map {} could not be moved to the bucket ({}): it stays in the database",
                    mindmapId, e.getClass().getSimpleName());
            result = result.plus(new Moved(0, 1));
        }
        if (result.rows() > 0) {
            transaction.executeWithoutResult(status -> refreshLocation(mindmapId));
        }
        return result;
    }

    /** Moves the content of an archived map, which has no history of its own. */
    @NotNull
    public Moved moveInactive(int inactiveId, @NotNull String source) {
        if (!store.writesToBucket() || !movingInactive.add(inactiveId)) {
            return new Moved(0, 0);
        }
        try {
            return moveInactiveNow(inactiveId, source);
        } finally {
            movingInactive.remove(inactiveId);
        }
    }

    @NotNull
    private Moved moveInactiveNow(int inactiveId, @NotNull String source) {
        final Object[] read = transaction.execute(status -> {
            final InactiveMindmap inactive = entityManager.find(InactiveMindmap.class, inactiveId);
            if (inactive == null || inactive.getStorageKey() != null || !MapHash.isValid(inactive.getHash())) {
                return null;
            }
            final Calendar savedAt = inactive.getLastModificationTime() != null ? inactive.getLastModificationTime()
                    : inactive.getCreationTime();
            return new Object[]{inactive.getColumn(), inactive.getOriginalMindmapId(), inactive.getHash(),
                    idOf(inactive.getCreator()), idOf(inactive.getLastEditor()),
                    savedAt == null ? Instant.EPOCH : savedAt.toInstant()};
        });
        if (read == null || ((byte[]) read[0]).length == 0) {
            return new Moved(0, 0);
        }
        final byte[] column = (byte[]) read[0];
        final String version = ContentVersion.ofZipped(column);
        try {
            final String key = upload(new ContentOrigin((Integer) read[1], (String) read[2], ContentKind.CURRENT,
                    (Integer) read[3], (Integer) read[4], (Instant) read[5], source, version), column);
            final boolean taken = attach(key, status -> {
                final InactiveMindmap inactive = entityManager.find(InactiveMindmap.class, inactiveId,
                        LockModeType.PESSIMISTIC_WRITE);
                if (inactive == null || inactive.getStorageKey() != null
                        || !version.equals(ContentVersion.ofZipped(inactive.getColumn()))) {
                    garbage.discard(List.of(key), MapContentGarbageManager.Reason.MOVE);
                    return false;
                }
                entityManager.createQuery("UPDATE com.wisemapping.model.InactiveMindmap i SET i.storageKey = :key, "
                                + "i.contentVersion = :version, i.contentLocation = :location WHERE i.id = :id")
                        .setParameter("key", key)
                        .setParameter("version", version)
                        .setParameter("location", ContentLocation.S3)
                        .setParameter("id", inactiveId)
                        .executeUpdate();
                return true;
            });
            return new Moved(taken ? 1 : 0, 0);
        } catch (RuntimeException e) {
            logger.warn("The content of archived map {} could not be moved to the bucket ({}): it stays in the "
                    + "database", inactiveId, e.getClass().getSimpleName());
            return new Moved(0, 1);
        }
    }

    @Nullable
    private MapOf find(int mindmapId) {
        final Mindmap map = entityManager.find(Mindmap.class, mindmapId);
        if (map == null) {
            return null;
        }
        if (!MapHash.isValid(map.getHash())) {
            logger.warn("Map {} has no hash: its content stays in the database", mindmapId);
            return null;
        }
        final List<String> current = entityManager.createQuery("SELECT x.storageKey FROM "
                        + "com.wisemapping.model.MindmapXml x WHERE x.mindmapId = :id", String.class)
                .setParameter("id", mindmapId)
                .getResultList();
        final List<Integer> history = entityManager.createQuery("SELECT h.id FROM com.wisemapping.model.MindMapHistory h "
                        + "WHERE h.mindmapId = :id AND h.storageKey IS NULL ORDER BY h.id", Integer.class)
                .setParameter("id", mindmapId)
                .getResultList();
        final Calendar savedAt = map.getLastModificationTime() != null ? map.getLastModificationTime()
                : map.getCreationTime();
        return new MapOf(mindmapId, map.getHash(), idOf(map.getCreator()), idOf(map.getLastEditor()),
                savedAt == null ? Instant.EPOCH : savedAt.toInstant(), current.size() == 1 && current.getFirst() == null,
                history);
    }

    @NotNull
    private Moved moveCurrent(@NotNull MapOf map, @NotNull String source) {
        final byte[] column = transaction.execute(status -> {
            final MindmapXml xml = entityManager.find(MindmapXml.class, map.id());
            return xml == null || xml.getStorageKey() != null ? null : xml.getColumn();
        });
        if (column == null || column.length == 0) {
            return new Moved(0, 0);
        }
        final String version = ContentVersion.ofZipped(column);
        final String key = upload(new ContentOrigin(map.id(), map.hash(), ContentKind.CURRENT, map.creatorId(),
                map.editorId(), map.savedAt(), source, version), column);
        final boolean taken = attach(key, status -> {
            final MindmapXml xml = entityManager.find(MindmapXml.class, map.id(), LockModeType.PESSIMISTIC_WRITE);
            if (xml == null || xml.getStorageKey() != null || !version.equals(ContentVersion.ofZipped(xml.getColumn()))) {
                garbage.discard(List.of(key), MapContentGarbageManager.Reason.MOVE);
                return false;
            }
            // Without writing the column again.
            entityManager.createQuery("UPDATE com.wisemapping.model.MindmapXml x SET x.storageKey = :key, "
                            + "x.contentVersion = :version WHERE x.mindmapId = :id")
                    .setParameter("key", key)
                    .setParameter("version", version)
                    .setParameter("id", map.id())
                    .executeUpdate();
            return true;
        });
        return new Moved(taken ? 1 : 0, 0);
    }

    @NotNull
    private Moved moveHistory(@NotNull MapOf map, int historyId, @NotNull String source) {
        final Object[] read = transaction.execute(status -> {
            final MindMapHistory history = entityManager.find(MindMapHistory.class, historyId);
            if (history == null || history.getStorageKey() != null) {
                return null;
            }
            final Calendar created = history.getCreationTime();
            return new Object[]{history.getColumn(), idOf(history.getEditor()),
                    created == null ? map.savedAt() : created.toInstant()};
        });
        if (read == null || ((byte[]) read[0]).length == 0) {
            return new Moved(0, 0);
        }
        final byte[] column = (byte[]) read[0];
        final String version = ContentVersion.ofZipped(column);
        final String key = upload(new ContentOrigin(map.id(), map.hash(), ContentKind.HISTORY, map.creatorId(),
                (Integer) read[1], (Instant) read[2], source, version), column);
        final boolean taken = attach(key, status -> {
            final MindMapHistory history = entityManager.find(MindMapHistory.class, historyId,
                    LockModeType.PESSIMISTIC_WRITE);
            if (history == null || history.getStorageKey() != null
                    || !version.equals(ContentVersion.ofZipped(history.getColumn()))) {
                garbage.discard(List.of(key), MapContentGarbageManager.Reason.MOVE);
                return false;
            }
            entityManager.createQuery("UPDATE com.wisemapping.model.MindMapHistory h SET h.storageKey = :key, "
                            + "h.contentVersion = :version WHERE h.id = :id")
                    .setParameter("key", key)
                    .setParameter("version", version)
                    .setParameter("id", historyId)
                    .executeUpdate();
            return true;
        });
        return new Moved(taken ? 1 : 0, 0);
    }

    /**
     * Points a row to the object just uploaded, in a transaction of its own. If that transaction fails (the row stays
     * locked by a save past the wait, a deadlock, the database goes away), nothing points to the object, so it goes
     * to the garbage; the sweep deletes it only if no row points to it, so a commit whose answer was lost keeps it.
     */
    boolean attach(@NotNull String key, @NotNull TransactionCallback<Boolean> pointTo) {
        try {
            return Boolean.TRUE.equals(transaction.execute(pointTo));
        } catch (RuntimeException e) {
            try {
                transaction.executeWithoutResult(status -> garbage.discard(List.of(key), MapContentGarbageManager.Reason.MOVE));
            } catch (RuntimeException discardFailed) {
                logger.warn("An object moved to the bucket could not be discarded ({}): the reconcile finds it",
                        discardFailed.getClass().getSimpleName());
            }
            throw e;
        }
    }

    /** Outside any transaction, so no connection waits on the bucket. */
    @NotNull
    private String upload(@NotNull ContentOrigin origin, @NotNull byte[] column) {
        limiter.acquire();
        return store.put(origin, column);
    }

    private void refreshLocation(int mindmapId) {
        final Mindmap map = entityManager.find(Mindmap.class, mindmapId);
        if (map == null) {
            return;
        }
        // From the database: the rows were changed by an update, not through the entities.
        final boolean currentInBucket = !entityManager.createQuery("SELECT x.storageKey FROM "
                        + "com.wisemapping.model.MindmapXml x WHERE x.mindmapId = :id AND x.storageKey IS NOT NULL",
                        String.class)
                .setParameter("id", mindmapId)
                .getResultList()
                .isEmpty();
        map.setContentLocation(ContentLocations.of(entityManager, mindmapId, currentInBucket));
    }

    @Nullable
    private static Integer idOf(@Nullable Account account) {
        return account == null ? null : account.getId();
    }
}
