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

import com.wisemapping.config.AppConfig;
import com.wisemapping.model.Account;
import com.wisemapping.model.ContentLocation;
import com.wisemapping.model.Mindmap;
import com.wisemapping.service.MapContentMover;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.wisemapping.dao.DaoTestSupport.persistAccount;
import static com.wisemapping.dao.DaoTestSupport.persistMindmap;
import static org.junit.jupiter.api.Assertions.*;

/** A map opened while it is in the database moves to the bucket in the background, once its data is committed. */
@SpringBootTest(classes = {AppConfig.class}, properties = {
        "app.storage.map-content.type=s3",
        "test.storage.bucket=filesystem"})
@ActiveProfiles("test")
class MapContentMoverThreadsIntegrationTest {

    @Autowired
    private MapContentMover mover;

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactions;

    private Integer mapId;
    private Integer accountId;

    @Test
    void aMapOpenedMovesInTheBackground() throws InterruptedException {
        final TransactionTemplate transaction = new TransactionTemplate(transactions);
        final Mindmap map = transaction.execute(status -> {
            final Account owner = persistAccount(entityManager, "mover-threads");
            accountId = owner.getId();
            return persistMindmap(entityManager, owner, "opened", false);
        });
        mapId = map.getId();
        assertEquals(ContentLocation.DATABASE, map.getContentLocation());

        assertTrue(mover.opened(map));

        ContentLocation location = ContentLocation.DATABASE;
        for (int i = 0; i < 100 && location != ContentLocation.S3; i++) {
            Thread.sleep(100);
            location = transaction.execute(status -> entityManager.find(Mindmap.class, mapId).getContentLocation());
        }
        assertEquals(ContentLocation.S3, location);
        assertEquals(0, mover.waiting());
    }

    @AfterEach
    void removeWhatItCommitted() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            if (mapId != null) {
                mindmapManager.removeMindmap(entityManager.find(Mindmap.class, mapId));
            }
            if (accountId != null) {
                entityManager.remove(entityManager.find(Account.class, accountId));
            }
        });
    }
}
