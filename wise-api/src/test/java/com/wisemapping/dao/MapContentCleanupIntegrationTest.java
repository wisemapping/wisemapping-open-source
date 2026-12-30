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
import com.wisemapping.service.MapContentCleanupService;
import com.wisemapping.model.Account;
import com.wisemapping.model.MapHash;
import com.wisemapping.model.Mindmap;
import com.wisemapping.scheduler.JobResult;
import com.wisemapping.storage.ContentKind;
import com.wisemapping.storage.FileSystemMapBucket;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.util.ZipUtils;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** What the sweep and the reconcile delete from the bucket, and what they never touch. */
@SpringBootTest(classes = {AppConfig.class}, properties = {
        "app.storage.map-content.type=s3",
        "test.storage.bucket=filesystem"})
@ActiveProfiles("test")
@Transactional
class MapContentCleanupIntegrationTest {

    @Autowired
    private MapContentCleanupService cleanup;

    @Autowired
    private MapContentGarbageManager garbage;

    @Autowired
    private MapContentStore store;

    @Autowired
    private FileSystemMapBucket bucket;

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private EntityManager entityManager;

    @Test
    void theSweepDeletesWhatWasDiscardedAWhileAgo() {
        final String old = orphan();
        final String recent = orphan();
        garbage.discard(List.of(old, recent));
        discardedAgo(old, Duration.ofHours(1));

        final JobResult result = cleanup.sweep();

        assertTrue(bucket.get(old).isEmpty(), "Deleted from the bucket");
        assertTrue(garbage.findDue(inAnHour(), 1000).stream().noneMatch(old::equals), "And forgotten");
        assertTrue(bucket.get(recent).isPresent(), "A request may still be reading it");
        assertTrue(garbage.findDue(inAnHour(), 1000).contains(recent));
        assertTrue(result.changed() >= 1);
    }

    @Test
    void theSweepNeverDeletesWhatARowPointsTo() {
        final String key = createMap("still used").getMindmapXml().getStorageKey();
        garbage.discard(List.of(key));
        discardedAgo(key, Duration.ofHours(1));

        cleanup.sweep();

        assertTrue(bucket.get(key).isPresent());
        assertTrue(garbage.findDue(inAnHour(), 1000).stream().noneMatch(key::equals), "Forgotten, not deleted");
    }

    @Test
    void theReconcileOnlyReportsByDefault() {
        final String orphan = orphan();
        bucket.setLastModified(orphan, Instant.now().minus(Duration.ofDays(2)));

        final JobResult result = cleanup.reconcile();

        assertEquals(0, result.changed());
        assertTrue(bucket.get(orphan).isPresent());
        assertFalse(garbage.findDue(inAnHour(), 100_000).contains(orphan));
    }

    @Test
    void theReconcileSendsToTheSweepOnlyOldObjectsThatNoRowPointsTo() {
        final String orphan = orphan();
        final String fresh = orphan();
        final String used = createMap("used").getMindmapXml().getStorageKey();
        bucket.setLastModified(orphan, Instant.now().minus(Duration.ofDays(2)));
        bucket.setLastModified(used, Instant.now().minus(Duration.ofDays(2)));

        reconcileThatDeletes(1.0).reconcile();

        final List<String> due = garbage.findDue(inAnHour(), 100_000);
        assertTrue(due.contains(orphan));
        assertFalse(due.contains(fresh), "Maybe of a save not committed yet");
        assertFalse(due.contains(used));
        assertTrue(bucket.get(orphan).isPresent(), "The sweep deletes it, once it checks again");
    }

    @Test
    void theReconcileDeletesNothingWhenTooManyObjectsLookUnreferenced() {
        final String orphan = orphan();
        final String other = orphan();
        createMap("the only one used");
        bucket.setLastModified(orphan, Instant.now().minus(Duration.ofDays(2)));
        bucket.setLastModified(other, Instant.now().minus(Duration.ofDays(2)));

        final JobResult result = reconcileThatDeletes(0.01).reconcile();

        assertEquals(0, result.changed());
        assertFalse(garbage.findDue(inAnHour(), 100_000).contains(orphan));
    }

    @NotNull
    private MapContentCleanupService reconcileThatDeletes(double maxUnreferencedRatio) {
        return new MapContentCleanupService(store, garbage, transactions, 15, 1000, 24, true,
                maxUnreferencedRatio, 100_000);
    }

    /** An object that no row points to, as a crash between an upload and its commit leaves. */
    @NotNull
    private String orphan() {
        final String key = store.keys().create(MapHash.create(), ContentKind.CURRENT);
        try {
            bucket.put(key, ZipUtils.bytesToZip("<map/>".getBytes(StandardCharsets.UTF_8)), Map.of());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return key;
    }

    private void discardedAgo(@NotNull String key, @NotNull Duration ago) {
        final Calendar since = Calendar.getInstance();
        since.add(Calendar.SECOND, (int) -ago.toSeconds());
        entityManager.flush();
        entityManager.createQuery("UPDATE com.wisemapping.model.MapContentGarbage g SET g.since = :since "
                        + "WHERE g.storageKey = :key")
                .setParameter("since", since)
                .setParameter("key", key)
                .executeUpdate();
        entityManager.clear();
    }

    @NotNull
    private Mindmap createMap(@NotNull String text) {
        final Account owner = DaoTestSupport.persistAccount(entityManager,
                "cleanup-" + System.nanoTime());
        final Mindmap map = new Mindmap();
        map.setTitle(text);
        map.setCreator(owner);
        map.setLastEditor(owner);
        map.setCreationTime(Calendar.getInstance());
        map.setLastModificationTime(Calendar.getInstance());
        map.setUnzipXml(("<map name=\"1\" version=\"tango\"><topic central=\"true\" text=\"" + text
                + "\" id=\"1\"/></map>").getBytes(StandardCharsets.UTF_8));
        mindmapManager.addMindmap(owner, map);
        entityManager.flush();
        return map;
    }

    @NotNull
    private static Calendar inAnHour() {
        final Calendar result = Calendar.getInstance();
        result.add(Calendar.HOUR, 1);
        return result;
    }
}
