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

import java.util.Calendar;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The objects of the bucket that rows stop pointing to, and which of them can be deleted. A key can move from one
 * row to another (a map archived and restored keeps its object), so the sweep deletes only the keys that no row
 * points to when it runs.
 */
@Repository
public class MapContentGarbageManager {
    @PersistenceContext
    private EntityManager entityManager;

    /** The keys no longer needed by the rows that pointed to them, in the transaction that drops them. */
    public void discard(@NotNull Collection<String> storageKeys) {
        for (String key : new HashSet<>(storageKeys)) {
            if (key != null && entityManager.find(MapContentGarbage.class, key) == null) {
                entityManager.persist(new MapContentGarbage(key));
            }
        }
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
