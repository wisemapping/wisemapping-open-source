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

import com.wisemapping.model.ContentLocation;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;

/** Where the content of a map and of its history is, from its rows: what {@code mindmap.content_store} says. */
final class ContentLocations {
    private ContentLocations() {
    }

    @NotNull
    static ContentLocation of(@NotNull EntityManager entityManager, int mindmapId, boolean currentInBucket) {
        // How many versions it has, and how many of them are in the bucket.
        final Object[] counts = entityManager.createQuery("SELECT COUNT(h), COUNT(h.storageKey) "
                        + "FROM com.wisemapping.model.MindMapHistory h WHERE h.mindmapId = :id", Object[].class)
                .setParameter("id", mindmapId)
                .getSingleResult();
        final long all = ((Number) counts[0]).longValue();
        final long inBucket = ((Number) counts[1]).longValue();
        return ContentLocation.of(currentInBucket, all > inBucket, inBucket > 0);
    }
}
