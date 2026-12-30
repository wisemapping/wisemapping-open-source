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
import com.wisemapping.model.MindMapHistory;
import com.wisemapping.model.Mindmap;
import com.wisemapping.storage.ContentOrigin;
import com.wisemapping.storage.FileSystemMapBucket;
import com.wisemapping.util.ZipUtils;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static com.wisemapping.dao.DaoTestSupport.persistAccount;
import static com.wisemapping.dao.DaoTestSupport.persistHistory;
import static com.wisemapping.dao.DaoTestSupport.persistMindmap;
import static org.junit.jupiter.api.Assertions.*;

/** A map whose content is still in the database, moved to the bucket with its history. */
@SpringBootTest(classes = {AppConfig.class}, properties = {
        "app.storage.map-content.type=s3",
        "test.storage.bucket=filesystem"})
@ActiveProfiles("test")
@Transactional
class MapContentMoveIntegrationTest {

    @Autowired
    private MapContentMigrator migrator;

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private FileSystemMapBucket bucket;

    @Autowired
    private EntityManager entityManager;

    @Test
    void aMapInTheDatabaseMovesWithItsHistoryAndKeepsItsColumn() throws Exception {
        final Account owner = persistAccount(entityManager, "move-all");
        final Mindmap old = persistMindmap(entityManager, owner, "now", false);
        final MindMapHistory before = persistHistory(entityManager, old, owner, 60);
        before.setZippedXml(ZipUtils.bytesToZip(xml("before")));
        entityManager.flush();
        final int id = old.getId();
        entityManager.clear();

        final MapContentMigrator.Moved moved = migrator.moveMap(id, "access");

        assertEquals(new MapContentMigrator.Moved(2, 0), moved);
        final Mindmap map = reload(id);
        assertEquals(ContentLocation.S3, map.getContentLocation());
        final String key = map.getMindmapXml().getStorageKey();
        assertNotNull(key);
        assertTrue(map.getMindmapXml().getColumn().length > 0, "Kept until the release job");
        assertTrue(map.getXmlStr().contains("now"));
        final Map<String, String> metadata = bucket.get(key).orElseThrow().metadata();
        assertEquals("access", metadata.get(ContentOrigin.SOURCE));
        assertEquals("current", metadata.get(ContentOrigin.KIND));
        assertEquals(String.valueOf(id), metadata.get(ContentOrigin.MAP_ID));

        final MindMapHistory version = mindmapManager.getHistoryFrom(id).getFirst();
        assertNotNull(version.getStorageKey());
        assertTrue(version.getStorageKey().contains("/history/"));
        assertTrue(new String(ZipUtils.zipToBytes(version.getZippedXml()), StandardCharsets.UTF_8).contains("before"));
        assertTrue(version.getColumn().length > 0);
    }

    @Test
    void movingAMapTwiceDoesNothingTheSecondTime() {
        final Mindmap old = persistMindmap(entityManager, persistAccount(entityManager, "move-twice"), "once", false);
        final int id = old.getId();
        entityManager.clear();

        assertEquals(1, migrator.moveMap(id, "access").rows());
        final String key = reload(id).getMindmapXml().getStorageKey();
        entityManager.clear();

        assertEquals(new MapContentMigrator.Moved(0, 0), migrator.moveMap(id, "access"));
        assertEquals(key, reload(id).getMindmapXml().getStorageKey());
    }

    @Test
    void aMapMovedOpensFromItsColumnWhenTheBucketLosesTheObject() throws Exception {
        final Mindmap old = persistMindmap(entityManager, persistAccount(entityManager, "move-lost"), "safe", false);
        final int id = old.getId();
        entityManager.clear();
        migrator.moveMap(id, "access");
        final String key = reload(id).getMindmapXml().getStorageKey();

        bucket.delete(List.of(key));
        entityManager.clear();
        storeCacheCleared();

        assertTrue(reload(id).getXmlStr().contains("safe"));
    }

    @Test
    void aMapThatIsGoneIsNotMoved() {
        assertEquals(new MapContentMigrator.Moved(0, 0), migrator.moveMap(Integer.MAX_VALUE, "access"));
    }

    @Autowired
    private com.wisemapping.storage.MapContentStore store;

    private void storeCacheCleared() {
        store.clearCache();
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
