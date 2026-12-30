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

package com.wisemapping.service;

import com.wisemapping.dao.MapContentMigrator;
import com.wisemapping.model.ContentLocation;
import com.wisemapping.model.Mindmap;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.storage.StorageProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Which maps the queue of the moves on access takes. Its threads are not started here. */
class MapContentMoverTest {
    private final MapContentStore store = mock(MapContentStore.class);
    private final MapContentMigrator migrator = mock(MapContentMigrator.class);

    @Test
    void aMapOpenedManyTimesIsQueuedOnce() {
        final MapContentMover mover = mover(true, 10);

        assertTrue(mover.opened(map(1, ContentLocation.DATABASE)));
        for (int i = 0; i < 50; i++) {
            assertFalse(mover.opened(map(1, ContentLocation.DATABASE)));
        }
        assertEquals(1, mover.waiting());
    }

    @Test
    void aMapAlreadyInTheBucketIsNotQueued() {
        final MapContentMover mover = mover(true, 10);

        assertFalse(mover.opened(map(1, ContentLocation.S3)));
        assertTrue(mover.opened(map(2, ContentLocation.MIXED)));
        assertEquals(1, mover.waiting());
    }

    @Test
    void aFullQueueLeavesTheMapForLater() {
        final MapContentMover mover = mover(true, 1);

        assertTrue(mover.opened(map(1, ContentLocation.DATABASE)));
        mover.opened(map(2, ContentLocation.DATABASE));

        assertEquals(1, mover.waiting());
        // Dropped, it may be queued again once there is room.
        assertFalse(mover.opened(map(1, ContentLocation.DATABASE)));
    }

    @Test
    void nothingMovesWhenItIsOff() {
        assertFalse(mover(false, 10).opened(map(1, ContentLocation.DATABASE)));

        when(store.writesToBucket()).thenReturn(false);
        final StorageProperties properties = new StorageProperties();
        assertFalse(new MapContentMover(store, migrator, properties, noMeters()).opened(map(1, ContentLocation.DATABASE)),
                "Nor when new contents go to the database");
    }

    @NotNull
    private MapContentMover mover(boolean moveOnAccess, int queueSize) {
        when(store.writesToBucket()).thenReturn(true);
        final StorageProperties properties = new StorageProperties();
        properties.getMapContent().setMoveOnAccess(moveOnAccess);
        properties.getMapContent().getMove().setQueueSize(queueSize);
        return new MapContentMover(store, migrator, properties, noMeters());
    }

    @NotNull
    private static org.springframework.beans.factory.ObjectProvider<MeterRegistry> noMeters() {
        return new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class);
    }

    @NotNull
    private static Mindmap map(int id, @NotNull ContentLocation location) {
        final Mindmap map = new Mindmap();
        map.setId(id);
        map.setContentLocation(location);
        return map;
    }
}
