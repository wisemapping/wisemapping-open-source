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

import com.wisemapping.model.InactiveMindmap;
import com.wisemapping.storage.ContentOrigin;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.storage.RequestRateLimiter;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PessimisticLockException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What the move does when it can not point the row to the object it uploaded. */
class MapContentMigratorTest {
    private static final String KEY = "maps/0123456789abcdef0123456789abcdef/current/20261230T101530Z-0a1b2c3d.zip";

    @Test
    void anObjectThatNoRowCouldTakeGoesToTheGarbage() {
        final EntityManager entityManager = mock(EntityManager.class);
        final InactiveMindmap inactive = new InactiveMindmap();
        inactive.setOriginalMindmapId(7);
        inactive.setHash("0123456789abcdef0123456789abcdef");
        inactive.setCreationTime(Calendar.getInstance());
        inactive.setZippedXml("zipped".getBytes(StandardCharsets.UTF_8));
        when(entityManager.find(InactiveMindmap.class, 3)).thenReturn(inactive);
        // A save holds the row longer than the database waits for it.
        when(entityManager.find(InactiveMindmap.class, 3, LockModeType.PESSIMISTIC_WRITE))
                .thenThrow(new PessimisticLockException("Lock wait timeout exceeded"));
        final MapContentStore store = mock(MapContentStore.class);
        when(store.writesToBucket()).thenReturn(true);
        when(store.put(any(ContentOrigin.class), any(byte[].class))).thenReturn(KEY);
        final MapContentGarbageManager garbage = mock(MapContentGarbageManager.class);
        final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        final MapContentMigrator migrator = new MapContentMigrator(entityManager, store, garbage,
                mock(RequestRateLimiter.class), transactions);

        assertEquals(new MapContentMigrator.Moved(0, 1), migrator.moveInactive(3, "migration"));
        verify(garbage).discard(eq(List.of(KEY)), eq(MapContentGarbageManager.Reason.MOVE));
    }

    @Test
    void aMapBeingMovedIsSkippedByTheOtherMover() {
        final EntityManager entityManager = mock(EntityManager.class);
        final InactiveMindmap inactive = new InactiveMindmap();
        inactive.setOriginalMindmapId(7);
        inactive.setHash("0123456789abcdef0123456789abcdef");
        inactive.setCreationTime(Calendar.getInstance());
        inactive.setZippedXml("zipped".getBytes(StandardCharsets.UTF_8));
        when(entityManager.find(InactiveMindmap.class, 3)).thenReturn(inactive);
        final MapContentStore store = mock(MapContentStore.class);
        when(store.writesToBucket()).thenReturn(true);
        final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        final MapContentMigrator migrator = new MapContentMigrator(entityManager, store,
                mock(MapContentGarbageManager.class), mock(RequestRateLimiter.class), transactions);
        final List<MapContentMigrator.Moved> whileUploading = new java.util.ArrayList<>();
        // The map is opened while the migration job uploads it.
        when(store.put(any(ContentOrigin.class), any(byte[].class))).thenAnswer(call -> {
            whileUploading.add(migrator.moveInactive(3, "access"));
            return KEY;
        });

        migrator.moveInactive(3, "migration");

        assertEquals(List.of(new MapContentMigrator.Moved(0, 0)), whileUploading);
        verify(store, times(1)).put(any(ContentOrigin.class), any(byte[].class));
    }
}
