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

import com.wisemapping.storage.MapContentStore;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * What the API checks of the bucket when it starts.
 *
 * <ul>
 *     <li>If any row points to an object and no bucket is set up, it refuses to start: those maps would show
 *     up empty, with nothing in the logs until somebody opens one.</li>
 *     <li>If new contents go to the bucket and it does not answer, it says so in the log, and starts anyway: the
 *     maps whose content is still in the database keep working, and the saves retry.</li>
 * </ul>
 */
@Component
public class MapContentStartupCheck {
    private static final Logger logger = LoggerFactory.getLogger(MapContentStartupCheck.class);
    private static final List<String> CONTENT_ENTITIES = List.of("MindmapXml", "MindMapHistory", "InactiveMindmap");

    private final MapContentStore store;
    private final EntityManager entityManager;

    public MapContentStartupCheck(@NotNull MapContentStore store, @NotNull EntityManager entityManager) {
        this.store = store;
        this.entityManager = entityManager;
    }

    @PostConstruct
    void check() {
        if (!store.hasBucket()) {
            final String table = tableWithObjects();
            if (table != null) {
                throw new IllegalStateException("Some maps have their content in a bucket (" + table
                        + "), and no bucket is set up: set app.storage.s3 to the bucket they were written to");
            }
            return;
        }
        if (store.writesToBucket()) {
            try {
                store.check();
            } catch (RuntimeException e) {
                logger.error("The bucket of the maps does not answer: the maps in it can not be opened nor saved "
                        + "until it does ({})", e.getClass().getSimpleName());
            }
        }
    }

    @Nullable
    private String tableWithObjects() {
        for (String entity : CONTENT_ENTITIES) {
            final boolean any = !entityManager.createQuery("SELECT e.storageKey FROM com.wisemapping.model." + entity
                            + " e WHERE e.storageKey IS NOT NULL", String.class)
                    .setMaxResults(1)
                    .getResultList()
                    .isEmpty();
            if (any) {
                return entity;
            }
        }
        return null;
    }
}
