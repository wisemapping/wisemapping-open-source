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
import com.wisemapping.storage.ContentIntegrityException;
import com.wisemapping.storage.ContentOrigin;
import com.wisemapping.storage.FileSystemMapBucket;
import com.wisemapping.storage.MapBucket;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.storage.StorageProperties;
import com.wisemapping.util.ZipUtils;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

import static com.wisemapping.dao.DaoTestSupport.persistAccount;
import static com.wisemapping.dao.DaoTestSupport.persistHistory;
import static com.wisemapping.dao.DaoTestSupport.persistMindmap;
import static org.junit.jupiter.api.Assertions.*;

/** The contents of the maps in a bucket: where the repository writes them, and what it reads back. */
@SpringBootTest(classes = {AppConfig.class}, properties = {
        "app.storage.map-content.type=s3",
        "test.storage.bucket=filesystem"})
@ActiveProfiles("test")
@Transactional
class MapContentBucketIntegrationTest {

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private MapContentGarbageManager garbage;

    @Autowired
    private MapContentStore store;

    @Autowired
    private FileSystemMapBucket bucket;

    @Autowired
    private EntityManager entityManager;

    @Test
    void aNewMapIsWrittenToTheBucketWithWhereItComesFrom() throws Exception {
        final Account owner = persistAccount(entityManager, "bucket-new");
        final int id = createMap(owner, "first");

        final Mindmap map = reload(id);
        final String key = map.getMindmapXml().getStorageKey();
        assertNotNull(key);
        assertTrue(key.matches("maps/" + map.getHash() + "/current/\\d{8}T\\d{6}Z-[0-9a-f]{8}\\.zip"), key);
        assertEquals(0, map.getMindmapXml().getColumn().length, "Nothing is left in the column");
        assertEquals(ContentLocation.S3, map.getContentLocation());
        assertTrue(map.getXmlStr().contains("first"));

        final Map<String, String> metadata = bucket.get(key).orElseThrow().metadata();
        assertEquals(Integer.toString(id), metadata.get(ContentOrigin.MAP_ID));
        assertEquals(map.getHash(), metadata.get(ContentOrigin.MAP_HASH));
        assertEquals("current", metadata.get(ContentOrigin.KIND));
        assertEquals(Integer.toString(owner.getId()), metadata.get(ContentOrigin.CREATOR_ID));
        assertEquals("create", metadata.get(ContentOrigin.SOURCE));
        assertEquals(map.getContentVersion(), metadata.get(ContentOrigin.CONTENT_VERSION));
        assertEquals("1", metadata.get(ContentOrigin.FORMAT_KEY));
        assertTrue(metadata.values().stream().noneMatch(value -> value.contains("@")
                || value.contains(owner.getFirstname()) || value.contains("first")), "No personal data: " + metadata);
    }

    @Test
    void aSaveWritesANewObjectAndDiscardsTheOneItReplaces() throws Exception {
        final int id = createMap(persistAccount(entityManager, "bucket-save"), "before");
        final String before = reload(id).getMindmapXml().getStorageKey();

        save(id, "after", false);

        final Mindmap map = reload(id);
        final String after = map.getMindmapXml().getStorageKey();
        assertNotEquals(before, after, "An object is never overwritten");
        assertTrue(map.getXmlStr().contains("after"));
        assertTrue(isDiscarded(before));
        assertFalse(isDiscarded(after));
        assertTrue(bucket.get(before).isPresent(), "It is only deleted by the sweep");
    }

    @Test
    void aSaveOfTheSameContentKeepsItsObject() {
        final int id = createMap(persistAccount(entityManager, "bucket-same"), "unchanged");
        final String before = reload(id).getMindmapXml().getStorageKey();
        final int objects = objectCount();

        save(id, "unchanged", false);

        assertEquals(before, reload(id).getMindmapXml().getStorageKey());
        assertFalse(isDiscarded(before), "Nothing for the sweep");
        assertEquals(objects, objectCount(), "No copy written");
    }

    @Test
    void aVersionOfTheHistoryHasItsOwnObject() throws Exception {
        final int id = createMap(persistAccount(entityManager, "bucket-history"), "kept");

        save(id, "kept", true);

        final MindMapHistory version = mindmapManager.getHistoryFrom(id).getFirst();
        final String content = text(version.getZippedXml());
        final int column = version.getColumn().length;
        final String current = reload(id).getMindmapXml().getStorageKey();
        assertNotNull(version.getStorageKey());
        assertTrue(version.getStorageKey().contains("/history/"), version.getStorageKey());
        assertNotEquals(current, version.getStorageKey());
        assertTrue(content.contains("kept"));
        assertEquals("history", bucket.get(version.getStorageKey()).orElseThrow().metadata().get(ContentOrigin.KIND));
        assertEquals(0, column);
    }

    @Test
    void aMapStillInTheDatabaseIsMixedOnceSavedAndItsHistoryFollowsTheSave() throws Exception {
        final Account owner = persistAccount(entityManager, "bucket-mixed");
        final Mindmap old = persistMindmap(entityManager, owner, "from before", false);
        // An older version than the map's, so that the save keeps what it replaces.
        final MindMapHistory older = persistHistory(entityManager, old, owner, 60);
        older.setZippedXml(ZipUtils.bytesToZip(xml("older")));
        entityManager.flush();
        entityManager.clear();
        assertEquals(ContentLocation.DATABASE, reload(old.getId()).getContentLocation());

        // Later than the map, so that what it replaces goes to its history.
        saveAt(old.getId(), "edited", true, Calendar.getInstance());

        final Mindmap map = reload(old.getId());
        assertNotNull(map.getMindmapXml().getStorageKey());
        assertEquals(ContentLocation.MIXED, map.getContentLocation(), "Its first version is still in the database");
        final List<MindMapHistory> versions = mindmapManager.getHistoryFrom(old.getId());
        assertTrue(versions.stream().anyMatch(version -> version.getStorageKey() == null
                && text(version.getZippedXml()).contains("older")), "The older version, still in the database");
        assertTrue(versions.stream().anyMatch(version -> version.getStorageKey() != null
                && text(version.getZippedXml()).contains("from before")), "What the save replaced, put from the column");
        assertTrue(versions.stream().anyMatch(version -> version.getStorageKey() != null
                && text(version.getZippedXml()).contains("edited")), "The version it saves, in the bucket");
    }

    @Test
    void aChangedObjectIsNeverShown() throws Exception {
        final int id = createMap(persistAccount(entityManager, "bucket-tamper"), "genuine");
        final String key = reload(id).getMindmapXml().getStorageKey();
        bucket.tamper(key, ZipUtils.bytesToZip("<map name=\"1\" version=\"tango\"><topic central=\"true\" text=\"forged\" id=\"1\"/></map>"
                .getBytes(StandardCharsets.UTF_8)));
        store.clearCache();

        final Mindmap map = reload(id);
        assertThrows(ContentIntegrityException.class, map::getXmlStr);
    }

    @Test
    void anObjectOfAnotherMapIsNeverShown() {
        final Account owner = persistAccount(entityManager, "bucket-swap");
        final int mine = createMap(owner, "mine");
        final int other = createMap(owner, "other");
        final String key = reload(mine).getMindmapXml().getStorageKey();
        final MapBucket.StoredObject foreign = bucket.get(reload(other).getMindmapXml().getStorageKey()).orElseThrow();
        bucket.put(key, foreign.content(), foreign.metadata());
        store.clearCache();

        assertThrows(ContentIntegrityException.class, () -> reload(mine).getXmlStr());
    }

    @Test
    void deletingAMapDiscardsTheObjectsOfItsContentAndHistory() {
        final int id = createMap(persistAccount(entityManager, "bucket-delete"), "gone");
        save(id, "gone", true);
        final Mindmap map = reload(id);
        final List<String> keys = garbage.keysOfMap(id);
        assertEquals(2, keys.size(), keys::toString);

        mindmapManager.removeMindmap(map);

        assertTrue(keys.stream().allMatch(this::isDiscarded));
        assertTrue(garbage.findReferenced(keys).isEmpty(), "No row points to them any more");
    }

    @Test
    void anArchivedMapKeepsItsObject() {
        final int id = createMap(persistAccount(entityManager, "bucket-archive"), "archived");
        final Mindmap map = reload(id);
        final String key = map.getMindmapXml().getStorageKey();

        final InactiveMindmap archived = new InactiveMindmap(map, "test");
        entityManager.persist(archived);
        mindmapManager.removeMindmap(map);
        entityManager.flush();

        assertEquals(key, archived.getStorageKey());
        assertEquals(ContentLocation.S3, archived.getContentLocation());
        assertTrue(garbage.findReferenced(List.of(key)).contains(key), "The sweep leaves it");
        assertTrue(text(archived.getZippedXml()).contains("archived"));
    }

    private int createMap(@NotNull Account owner, @NotNull String text) {
        final Mindmap map = new Mindmap();
        map.setTitle(text);
        map.setCreator(owner);
        map.setLastEditor(owner);
        map.setCreationTime(Calendar.getInstance());
        map.setLastModificationTime(Calendar.getInstance());
        map.setUnzipXml(xml(text));
        mindmapManager.addMindmap(owner, map);
        entityManager.flush();
        entityManager.clear();
        return map.getId();
    }

    private void save(int id, @NotNull String text, boolean history) {
        final Calendar later = Calendar.getInstance();
        later.add(Calendar.DAY_OF_MONTH, 1);
        saveAt(id, text, history, later);
    }

    private void saveAt(int id, @NotNull String text, boolean history, @NotNull Calendar when) {
        final Mindmap map = mindmapManager.reloadMindmap(id);
        map.setUnzipXml(xml(text));
        map.setLastModificationTime(when);
        mindmapManager.updateMindmap(map, history);
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void theApiDoesNotStartWithoutTheBucketItsMapsAreIn() {
        createMap(persistAccount(entityManager, "bucket-startup"), "somewhere");
        entityManager.flush();

        final IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> new MapContentStartupCheck(storeWithoutBucket(), entityManager).check());
        assertTrue(refused.getMessage().contains("app.storage.s3"), refused.getMessage());
    }

    @Test
    void theApiStartsWithoutABucketWhenNoMapIsInOne() {
        entityManager.createQuery("UPDATE com.wisemapping.model.MindmapXml x SET x.storageKey = NULL").executeUpdate();
        entityManager.createQuery("UPDATE com.wisemapping.model.MindMapHistory h SET h.storageKey = NULL").executeUpdate();
        entityManager.createQuery("UPDATE com.wisemapping.model.InactiveMindmap i SET i.storageKey = NULL").executeUpdate();

        assertDoesNotThrow(() -> new MapContentStartupCheck(storeWithoutBucket(), entityManager).check());
    }

    @NotNull
    private static MapContentStore storeWithoutBucket() {
        final StaticListableBeanFactory none = new StaticListableBeanFactory();
        return new MapContentStore(new StorageProperties(), none.getBeanProvider(MapBucket.class),
                none.getBeanProvider(MeterRegistry.class));
    }

    @NotNull
    private Mindmap reload(int id) {
        entityManager.clear();
        return entityManager.find(Mindmap.class, id);
    }

    @NotNull
    private static byte[] xml(@NotNull String text) {
        return ("<map name=\"1\" version=\"tango\"><topic central=\"true\" text=\"" + text + "\" id=\"1\"/></map>")
                .getBytes(StandardCharsets.UTF_8);
    }

    @NotNull
    private static String text(@NotNull byte[] zipped) {
        try {
            return new String(ZipUtils.zipToBytes(zipped), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }


    private int objectCount() {
        return bucket.list("", java.util.Optional.empty(), Integer.MAX_VALUE).keys().size();
    }

    /** Whether the key waits in the garbage for the sweep. */
    private boolean isDiscarded(@NotNull String key) {
        entityManager.flush();
        return entityManager.find(com.wisemapping.model.MapContentGarbage.class, key) != null;
    }
}
