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

import com.wisemapping.model.MapContentGarbage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.jetbrains.annotations.NotNull;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Calendar;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * The objects of the bucket that rows stop pointing to, and which of them can be deleted. A key can move from one
 * row to another (a map archived and restored keeps its object), so the sweep deletes only the keys that no row
 * points to when it runs.
 */
@Repository
public class MapContentGarbageManager {
    /** What stopped needing an object: the sweep logs how many came from each, so a large run can be explained. */
    public enum Reason {
        /** A save replaced the content of the map. */
        SAVE,
        /** A move uploaded a content that no row took: somebody else moved or saved it meanwhile, or it failed. */
        MOVE,
        MAP_DELETED,
        HISTORY_CLEANUP,
        /** An archived map was deleted, expired or restored (a restored one keeps its object). */
        ARCHIVE,
        ACCOUNT_DELETED,
        /** Left by a failure, found by the reconcile. */
        RECONCILE
    }

    @PersistenceContext
    private EntityManager entityManager;

    /** The keys discarded since the sweep last asked, by reason; counted when their transaction commits. */
    private final AtomicLongArray discarded = new AtomicLongArray(Reason.values().length);

    /** The keys no longer needed by the rows that pointed to them, in the transaction that drops them. */
    public void discard(@NotNull Collection<String> storageKeys, @NotNull Reason reason) {
        int added = 0;
        for (String key : new HashSet<>(storageKeys)) {
            if (key != null && entityManager.find(MapContentGarbage.class, key) == null) {
                entityManager.persist(new MapContentGarbage(key));
                added++;
            }
        }
        if (added > 0) {
            count(reason, added);
        }
    }

    private void count(@NotNull Reason reason, int added) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            discarded.addAndGet(reason.ordinal(), added);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                discarded.addAndGet(reason.ordinal(), added);
            }
        });
    }

    /** The keys discarded since the last call, by reason, and those counts start again (in memory: one instance). */
    @NotNull
    public Map<Reason, Long> drainDiscarded() {
        final Map<Reason, Long> result = new EnumMap<>(Reason.class);
        for (Reason reason : Reason.values()) {
            final long count = discarded.getAndSet(reason.ordinal(), 0);
            if (count > 0) {
                result.put(reason, count);
            }
        }
        return result;
    }

    /** The keys of the map and of its history, before they are deleted. */
    @NotNull
    public List<String> keysOfMap(int mindmapId) {
        final List<String> result = new java.util.ArrayList<>(entityManager.createQuery(
                        "SELECT x.storageKey FROM com.wisemapping.model.MindmapXml x "
                                + "WHERE x.mindmapId = :id AND x.storageKey IS NOT NULL", String.class)
                .setParameter("id", mindmapId)
                .getResultList());
        result.addAll(entityManager.createQuery(
                        "SELECT h.storageKey FROM com.wisemapping.model.MindMapHistory h "
                                + "WHERE h.mindmapId = :id AND h.storageKey IS NOT NULL", String.class)
                .setParameter("id", mindmapId)
                .getResultList());
        return result;
    }

    /** The oldest keys to delete, discarded before that time. */
    @NotNull
    public List<String> findDue(@NotNull Calendar before, int limit) {
        return entityManager.createQuery("SELECT g.storageKey FROM com.wisemapping.model.MapContentGarbage g "
                        + "WHERE g.since < :before ORDER BY g.since, g.storageKey", String.class)
                .setParameter("before", before)
                .setMaxResults(limit)
                .getResultList();
    }

    /** Which of these keys a row still points to. */
    @NotNull
    public Set<String> findReferenced(@NotNull Collection<String> storageKeys) {
        final Set<String> result = new HashSet<>();
        if (storageKeys.isEmpty()) {
            return result;
        }
        for (String entity : List.of("MindmapXml", "MindMapHistory", "InactiveMindmap")) {
            result.addAll(entityManager.createQuery("SELECT e.storageKey FROM com.wisemapping.model." + entity
                            + " e WHERE e.storageKey IN :keys", String.class)
                    .setParameter("keys", storageKeys)
                    .getResultList());
        }
        result.removeIf(Objects::isNull);
        return result;
    }

    /** The keys done with: deleted from the bucket, or pointed to again by a row. */
    public void forget(@NotNull Collection<String> storageKeys) {
        if (storageKeys.isEmpty()) {
            return;
        }
        entityManager.createQuery("DELETE FROM com.wisemapping.model.MapContentGarbage g WHERE g.storageKey IN :keys")
                .setParameter("keys", storageKeys)
                .executeUpdate();
    }

    /** Whether a row points to this key. */
    public boolean isReferenced(@NotNull String storageKey) {
        return !findReferenced(List.of(storageKey)).isEmpty();
    }
}
