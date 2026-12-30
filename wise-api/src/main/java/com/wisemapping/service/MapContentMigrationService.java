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
import com.wisemapping.scheduler.JobProgress;
import com.wisemapping.scheduler.JobResult;
import com.wisemapping.storage.ContentIntegrityException;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.storage.RequestRateLimiter;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

/**
 * The two jobs that an administrator runs to take the maps that nobody opens out of the database. Both refuse to
 * start unless the maps are kept in a bucket, stop after {@code max-duration-minutes}, and pick up where the last run
 * stopped, as they choose their rows by what is still to do.
 *
 * <ul>
 *     <li>{@link #migrate()} copies to the bucket every map whose {@code content_store} is not {@code s3}, the most
 *     recently edited first, with its history; then the archived maps. The column keeps its bytes.</li>
 *     <li>{@link #release()} empties the column of each row whose object holds, byte for byte, what the column
 *     has. After it, a map can only be read from the bucket.</li>
 * </ul>
 */
@Service
public class MapContentMigrationService {
    private static final Logger logger = LoggerFactory.getLogger(MapContentMigrationService.class);
    private static final int PAGE = 500;
    private static final Calendar NEVER_EDITED = new GregorianCalendar(TimeZone.getTimeZone("UTC"));

    static {
        NEVER_EDITED.setTimeInMillis(0);
    }

    private final EntityManager entityManager;
    private final MapContentStore store;
    private final MapContentMigrator migrator;
    private final RequestRateLimiter limiter;
    private final TransactionTemplate transaction;
    private final int threads;
    private final Duration maxDuration;
    private final double maxFailureRatio;

    public MapContentMigrationService(@NotNull EntityManager entityManager, @NotNull MapContentStore store,
            @NotNull MapContentMigrator migrator, @NotNull RequestRateLimiter limiter,
            @NotNull PlatformTransactionManager transactions,
            @Value("${app.batch.map-content-migration.threads:8}") int threads,
            @Value("${app.batch.map-content-migration.max-duration-minutes:180}") int maxDurationMinutes,
            @Value("${app.batch.map-content-migration.max-failure-ratio:0.01}") double maxFailureRatio) {
        this.entityManager = entityManager;
        this.store = store;
        this.migrator = migrator;
        this.limiter = limiter;
        this.transaction = new TransactionTemplate(transactions);
        this.threads = Math.max(1, threads);
        this.maxDuration = Duration.ofMinutes(Math.max(1, maxDurationMinutes));
        this.maxFailureRatio = maxFailureRatio;
    }

    /** Processed are the maps it looked at, archived ones included; changed the rows it pointed to the bucket. */
    @NotNull
    public JobResult migrate() {
        return migrate(JobProgress.NONE);
    }

    /** @param progress told the counts after each page, so the run shows them before it ends */
    @NotNull
    public JobResult migrate(@NotNull JobProgress progress) {
        checkBucket();
        final Instant deadline = Instant.now().plus(maxDuration);
        int processed = 0;
        int moved = 0;
        // With one thread, in this one.
        final ExecutorService workers = threads == 1 ? null : Executors.newFixedThreadPool(threads,
                Thread.ofPlatform().name("map-content-migration-", 0).daemon(true).factory());
        try {
            Object[] after = null;
            while (Instant.now().isBefore(deadline)) {
                final List<Object[]> page = nextMaps(after);
                if (page.isEmpty()) {
                    break;
                }
                moved += moveAll(workers, page.stream().mapToInt(row -> (Integer) row[0]).toArray(),
                        id -> migrator.moveMap(id, "migration"));
                processed += page.size();
                after = page.getLast();
                progress(progress, processed, moved);
            }
            int afterId = Integer.MIN_VALUE;
            while (Instant.now().isBefore(deadline)) {
                final List<Integer> page = nextInactive(afterId);
                if (page.isEmpty()) {
                    break;
                }
                moved += moveAll(workers, page.stream().mapToInt(Integer::intValue).toArray(),
                        id -> migrator.moveInactive(id, "migration"));
                processed += page.size();
                afterId = page.getLast();
                progress(progress, processed, moved);
            }
        } finally {
            if (workers != null) {
                workers.shutdownNow();
            }
        }
        if (!Instant.now().isBefore(deadline)) {
            logger.info("Map content migration stopped after {} minutes: the next run goes on", maxDuration.toMinutes());
        }
        return new JobResult(processed, moved);
    }

    /** Processed are the rows it looked at; changed those whose column it emptied. */
    @NotNull
    public JobResult release() {
        return release(JobProgress.NONE);
    }

    /** @param progress told the counts after each page, so the run shows them before it ends */
    @NotNull
    public JobResult release(@NotNull JobProgress progress) {
        checkBucket();
        final Instant deadline = Instant.now().plus(maxDuration);
        int processed = 0;
        int released = 0;
        for (Table table : Table.values()) {
            int afterId = Integer.MIN_VALUE;
            while (Instant.now().isBefore(deadline)) {
                final List<Integer> page = toRelease(table, afterId);
                if (page.isEmpty()) {
                    break;
                }
                for (int id : page) {
                    if (release(table, id)) {
                        released++;
                    }
                }
                processed += page.size();
                afterId = page.getLast();
                progress(progress, processed, released);
            }
        }
        return new JobResult(processed, released);
    }

    /** The tables whose rows have a content, by the entity and its id. */
    private enum Table {
        CURRENT("MindmapXml", "mindmapId", "mindmap_xml", "mindmap_id"),
        HISTORY("MindMapHistory", "id", "mindmap_history", "id"),
        INACTIVE("InactiveMindmap", "id", "mindmap_inactive_user", "id");

        private final String entity;
        private final String id;
        private final String table;
        private final String idColumn;

        Table(@NotNull String entity, @NotNull String id, @NotNull String table, @NotNull String idColumn) {
            this.entity = "com.wisemapping.model." + entity;
            this.id = id;
            this.table = table;
            this.idColumn = idColumn;
        }
    }

    private void checkBucket() {
        if (!store.writesToBucket()) {
            throw new IllegalStateException("The maps are not kept in a bucket: set app.storage.map-content.type "
                    + "to s3, and app.storage.s3");
        }
        store.check();
    }

    /** The maps not all in the bucket, the most recently edited first, after a map of the last page. */
    @NotNull
    private List<Object[]> nextMaps(@Nullable Object[] after) {
        final String edited = "COALESCE(m.lastModificationTime, :never)";
        final String notMoved = "(m.contentLocation IS NULL OR m.contentLocation <> :s3)";
        return transaction.execute(status -> {
            final var query = entityManager.createQuery("SELECT m.id, " + edited
                    + " FROM com.wisemapping.model.Mindmap m WHERE " + notMoved
                    + (after == null ? "" : " AND (" + edited + " < :edited OR (" + edited + " = :edited AND m.id < :id))")
                    + " ORDER BY " + edited + " DESC, m.id DESC", Object[].class)
                    .setParameter("never", NEVER_EDITED)
                    .setParameter("s3", ContentLocation.S3)
                    .setMaxResults(PAGE);
            if (after != null) {
                query.setParameter("edited", after[1]).setParameter("id", after[0]);
            }
            return query.getResultList();
        });
    }

    @NotNull
    private List<Integer> nextInactive(int afterId) {
        return transaction.execute(status -> entityManager.createQuery("SELECT i.id FROM "
                        + "com.wisemapping.model.InactiveMindmap i WHERE i.storageKey IS NULL AND i.id > :after "
                        + "ORDER BY i.id", Integer.class)
                .setParameter("after", afterId)
                .setMaxResults(PAGE)
                .getResultList());
    }

    /**
     * Moves a page in parallel; the run stops when too many of them fail, so as not to keep pounding a bucket that
     * fails.
     */
    private int moveAll(@Nullable ExecutorService workers, int[] ids,
                        @NotNull IntFunction<MapContentMigrator.Moved> move) {
        final List<Future<MapContentMigrator.Moved>> results = new ArrayList<>(ids.length);
        for (int id : ids) {
            results.add(workers == null ? inline(move, id) : workers.submit(() -> move.apply(id)));
        }
        int moved = 0;
        int failed = 0;
        for (Future<MapContentMigrator.Moved> result : results) {
            try {
                final MapContentMigrator.Moved done = result.get();
                moved += done.rows();
                failed += done.failed() > 0 ? 1 : 0;
            } catch (ExecutionException e) {
                failed++;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("The map content migration was interrupted", e);
            }
        }
        if (failed > ids.length * maxFailureRatio) {
            throw new IllegalStateException(failed + " of " + ids.length + " maps could not be moved to the bucket: "
                    + "the run stops. What it moved stays moved");
        }
        return moved;
    }

    @NotNull
    private static Future<MapContentMigrator.Moved> inline(@NotNull IntFunction<MapContentMigrator.Moved> move, int id) {
        try {
            return CompletableFuture.completedFuture(move.apply(id));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** The rows in the bucket that still have their bytes in the column, after a row of the last page. */
    @NotNull
    private List<Integer> toRelease(@NotNull Table table, int afterId) {
        // In SQL: Hibernate's octet_length takes only text, and the four databases take bytes too.
        final List<?> ids = transaction.execute(status -> entityManager.createNativeQuery("SELECT " + table.idColumn
                        + " FROM " + table.table + " WHERE storage_key IS NOT NULL AND OCTET_LENGTH(xml) > 0 AND "
                        + table.idColumn + " > ?1 ORDER BY " + table.idColumn)
                .setParameter(1, afterId)
                .setMaxResults(PAGE)
                .getResultList());
        return ids == null ? List.of() : ids.stream().map(id -> ((Number) id).intValue()).toList();
    }

    /** Empties the column of a row only when its object holds the same bytes, and the row still points to it. */
    private boolean release(@NotNull Table table, int id) {
        final Object[] row = transaction.execute(status -> entityManager.createQuery("SELECT e.storageKey, "
                        + "e.contentVersion, e.zippedXml FROM " + table.entity + " e WHERE e." + table.id + " = :id",
                        Object[].class)
                .setParameter("id", id)
                .getResultStream()
                .findFirst()
                .orElse(null));
        if (row == null || row[0] == null || row[1] == null || ((byte[]) row[2]).length == 0) {
            return false;
        }
        final String key = (String) row[0];
        final byte[] column = (byte[]) row[2];
        try {
            limiter.acquire();
            final byte[] object = store.fetchFromBucket(key, (String) row[1]);
            if (!Arrays.equals(object, column)) {
                throw new ContentIntegrityException("The object is not the bytes of the column");
            }
        } catch (RuntimeException e) {
            // Counted by the store when the object is not what its row says.
            logger.error("Map content release: row {} of {} is kept in the database, as its object can not be "
                    + "checked ({})", id, table, e.getClass().getSimpleName());
            return false;
        }
        final Integer changed = transaction.execute(status -> entityManager.createQuery("UPDATE " + table.entity
                        + " e SET e.zippedXml = :empty WHERE e." + table.id + " = :id AND e.storageKey = :key")
                .setParameter("empty", new byte[]{})
                .setParameter("id", id)
                .setParameter("key", key)
                .executeUpdate());
        return changed != null && changed == 1;
    }

    /** After each page: to the run, and to the log. */
    private static void progress(@NotNull JobProgress progress, int processed, int changed) {
        logger.info("Map content: {} looked at, {} changed so far", processed, changed);
        try {
            progress.report(processed, changed);
        } catch (RuntimeException e) {
            // The run goes on: only what it shows waits for the next page.
            logger.warn("The progress of the map content job could not be recorded ({})", e.getClass().getSimpleName());
        }
    }
}
