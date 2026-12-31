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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class MapContentGarbageManagerTest {
    private static final String KEY = "maps/0123456789abcdef0123456789abcdef/current/20261230T101530Z-0a1b2c3d.zip";
    private static final String OTHER = "maps/0123456789abcdef0123456789abcdef/current/20261230T101531Z-0a1b2c3e.zip";

    private final MapContentGarbageManager garbage = new MapContentGarbageManager();

    MapContentGarbageManagerTest() {
        ReflectionTestUtils.setField(garbage, "entityManager", mock(EntityManager.class));
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void theSweepIsToldWhereWhatItDeletesComesFromOnce() {
        garbage.discard(List.of(KEY), MapContentGarbageManager.Reason.SAVE);
        garbage.discard(List.of(OTHER), MapContentGarbageManager.Reason.MOVE);

        assertEquals(Map.of(MapContentGarbageManager.Reason.SAVE, 1L, MapContentGarbageManager.Reason.MOVE, 1L),
                garbage.drainDiscarded());
        assertTrue(garbage.drainDiscarded().isEmpty(), "Counted once");
    }

    @Test
    void aDiscardIsCountedOnlyWhenItsTransactionCommits() {
        TransactionSynchronizationManager.initSynchronization();
        garbage.discard(List.of(KEY), MapContentGarbageManager.Reason.SAVE);
        final List<TransactionSynchronization> pending = TransactionSynchronizationManager.getSynchronizations();

        assertTrue(garbage.drainDiscarded().isEmpty(), "Not before the commit");
        pending.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        assertTrue(garbage.drainDiscarded().isEmpty(), "Nor after a rollback");
        pending.forEach(TransactionSynchronization::afterCommit);
        assertEquals(Map.of(MapContentGarbageManager.Reason.SAVE, 1L), garbage.drainDiscarded());
    }

    @Test
    void aKeyAlreadyInTheGarbageIsNotCountedAgain() {
        final EntityManager entityManager = mock(EntityManager.class);
        org.mockito.Mockito.when(entityManager.find(MapContentGarbage.class, KEY)).thenReturn(new MapContentGarbage(KEY));
        ReflectionTestUtils.setField(garbage, "entityManager", entityManager);

        garbage.discard(List.of(KEY), MapContentGarbageManager.Reason.SAVE);

        assertTrue(garbage.drainDiscarded().isEmpty());
    }
}
