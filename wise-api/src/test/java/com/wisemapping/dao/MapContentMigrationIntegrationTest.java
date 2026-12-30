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
import com.wisemapping.model.InactiveMindmap;
import com.wisemapping.model.MindMapHistory;
import com.wisemapping.model.Mindmap;
import com.wisemapping.scheduler.JobResult;
import com.wisemapping.service.MapContentMigrationService;
import com.wisemapping.storage.ContentOrigin;
import com.wisemapping.storage.FileSystemMapBucket;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.storage.RequestRateLimiter;
import com.wisemapping.util.ZipUtils;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ArrayList;

import static com.wisemapping.dao.DaoTestSupport.persistAccount;
import static com.wisemapping.dao.DaoTestSupport.persistHistory;
import static com.wisemapping.dao.DaoTestSupport.persistMindmap;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The jobs that take the maps nobody opens out of the database: the migration, then the release. */
@SpringBootTest(classes = {AppConfig.class}, properties = {
        "app.storage.map-content.type=s3",
        "test.storage.bucket=filesystem"})
@ActiveProfiles("test")
@Transactional
class MapContentMigrationIntegrationTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private MapContentStore store;

    @Autowired
    private MapContentMigrator migrator;

    @Autowired
    private RequestRateLimiter limiter;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private FileSystemMapBucket bucket;

    @Test
    void theMigrationCopiesTheMapsTheirHistoryAndTheArchivedOnes() throws Exception {
        final Account owner = persistAccount(entityManager, "migration-all");
        final Mindmap map = persistMindmap(entityManager, owner, "migrated", false);
        persistHistory(entityManager, map, owner, 60).setZippedXml(ZipUtils.bytesToZip(xml("its past")));
        final InactiveMindmap archived = archived(owner, "archived");
        entityManager.flush();
        entityManager.clear();

        final JobResult result = migration().migrate();

        assertTrue(result.changed() >= 3, "The map, its version and the archived one: " + result.changed());
        final Mindmap moved = reload(map.getId());
        assertEquals(ContentLocation.S3, moved.getContentLocation());
        assertTrue(moved.getMindmapXml().getColumn().length > 0, "The database keeps its copy");
        assertEquals("migration", bucket.get(moved.getMindmapXml().getStorageKey()).orElseThrow().metadata()
                .get(ContentOrigin.SOURCE));
        final MindMapHistory version = mindmapManager.getHistoryFrom(map.getId()).getFirst();
        assertNotNull(version.getStorageKey());
        final InactiveMindmap inactive = entityManager.find(InactiveMindmap.class, archived.getId());
        assertNotNull(inactive.getStorageKey());
        assertEquals(ContentLocation.S3, inactive.getContentLocation());
        assertTrue(new String(ZipUtils.zipToBytes(inactive.getZippedXml()), StandardCharsets.UTF_8).contains("archived"));
    }

    @Test
    void theMigrationTellsWhatItDidAfterEachPage() throws Exception {
        final Account owner = persistAccount(entityManager, "migration-progress");
        persistMindmap(entityManager, owner, "followed", false);
        archived(owner, "followed archived");
        entityManager.flush();
        entityManager.clear();
        final List<int[]> reports = new ArrayList<>();

        final JobResult result = migration().migrate((processed, changed) -> reports.add(new int[]{processed, changed}));

        assertTrue(reports.size() >= 2, "A page of maps and one of archived maps: " + reports.size());
        final int[] lastReport = reports.getLast();
        assertEquals(result.processed(), lastReport[0], "The last report is the result");
        assertEquals(result.changed(), lastReport[1]);
        for (int i = 1; i < reports.size(); i++) {
            assertTrue(reports.get(i)[0] >= reports.get(i - 1)[0], "The counts only grow");
        }
    }

    @Test
    void aSecondRunHasNothingLeftToMove() {
        persistMindmap(entityManager, persistAccount(entityManager, "migration-twice"), "once", false);
        entityManager.flush();
        entityManager.clear();
        migration().migrate();
        entityManager.flush();
        entityManager.clear();

        assertEquals(0, migration().migrate().changed());
    }

    @Test
    void theMigrationRefusesWithoutABucket() {
        final MapContentStore database = mock(MapContentStore.class);
        when(database.writesToBucket()).thenReturn(false);
        final MapContentMigrationService service = new MapContentMigrationService(entityManager, database, migrator,
                limiter, transactions, 1, 180, 0.01);

        final IllegalStateException refused = assertThrows(IllegalStateException.class, service::migrate);
        assertTrue(refused.getMessage().contains("app.storage.map-content.type"));
        assertThrows(IllegalStateException.class, service::release);
    }

    @Test
    void theMigrationStopsWhenTooManyMapsFail() {
        persistMindmap(entityManager, persistAccount(entityManager, "migration-fails"), "fails", false);
        entityManager.flush();
        final MapContentMigrator failing = mock(MapContentMigrator.class);
        when(failing.moveMap(anyInt(), anyString())).thenReturn(new MapContentMigrator.Moved(0, 1));
        final MapContentMigrationService service = new MapContentMigrationService(entityManager, store, failing,
                limiter, transactions, 1, 180, 0.01);

        final IllegalStateException stopped = assertThrows(IllegalStateException.class, service::migrate);
        assertTrue(stopped.getMessage().contains("the run stops"), stopped.getMessage());
    }

    @Test
    void theReleaseEmptiesTheColumnOnceItHasCheckedTheObject() throws Exception {
        final Account owner = persistAccount(entityManager, "release");
        final Mindmap map = persistMindmap(entityManager, owner, "released", false);
        final Mindmap tampered = persistMindmap(entityManager, owner, "tampered", false);
        entityManager.flush();
        entityManager.clear();
        migration().migrate();
        entityManager.flush();
        final String tamperedKey = reload(tampered.getId()).getMindmapXml().getStorageKey();
        bucket.tamper(tamperedKey, ZipUtils.bytesToZip(xml("forged")));
        store.clearCache();
        entityManager.clear();

        final JobResult result = migration().release();

        assertTrue(result.changed() >= 1);
        final Mindmap released = reload(map.getId());
        assertEquals(0, released.getMindmapXml().getColumn().length);
        assertTrue(released.getXmlStr().contains("released"), "It opens from the bucket");
        assertTrue(reload(tampered.getId()).getMindmapXml().getColumn().length > 0,
                "A changed object is never trusted with the only copy");
    }

    @NotNull
    private MapContentMigrationService migration() {
        return new MapContentMigrationService(entityManager, store, migrator, limiter, transactions, 1, 180, 0.01);
    }

    @NotNull
    private InactiveMindmap archived(@NotNull Account owner, @NotNull String title) {
        final Mindmap map = persistMindmap(entityManager, owner, title, false);
        final InactiveMindmap inactive = new InactiveMindmap(map, "test");
        entityManager.persist(inactive);
        mindmapManager.removeMindmap(map);
        entityManager.flush();
        return inactive;
    }

    @NotNull
    private Mindmap reload(int id) {
        entityManager.flush();
        entityManager.clear();
        return entityManager.find(Mindmap.class, id);
    }

    @NotNull
    private static byte[] xml(@NotNull String text) {
        return ("<map name=\"1\" version=\"tango\"><topic central=\"true\" text=\"" + text + "\" id=\"1\"/></map>")
                .getBytes(StandardCharsets.UTF_8);
    }
}
