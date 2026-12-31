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

import com.wisemapping.dao.MapContentGarbageManager;
import com.wisemapping.scheduler.JobResult;
import com.wisemapping.storage.MapBucket;
import com.wisemapping.storage.MapContentStore;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Deletes from the bucket the objects that no row needs any more.
 *
 * <ul>
 *     <li>{@link #sweep()}: the keys in {@code map_content_garbage}, a while after they were discarded, so that a
 *     request that read a key a moment before can still read its object. A key a row points to again (a map
 *     archived or restored) is forgotten and kept.</li>
 *     <li>{@link #reconcile()}: the objects that no row points to and that are not in the garbage, left by a crash
 *     between an upload and its commit. It only reports them, unless {@code delete} is set; and even then it does
 *     not touch any if too many look unreferenced, as after a restore of the database from an older backup.</li>
 * </ul>
 */
@Service
public class MapContentCleanupService {
    private static final Logger logger = LoggerFactory.getLogger(MapContentCleanupService.class);

    private final MapContentStore store;
    private final MapContentGarbageManager garbage;
    private final TransactionTemplate transaction;
    private final Duration sweepDelay;
    private final int batchSize;
    private final Duration reconcileMinAge;
    private final boolean reconcileDeletes;
    private final double maxUnreferencedRatio;
    private final int maxUnreferenced;

    public MapContentCleanupService(@NotNull MapContentStore store, @NotNull MapContentGarbageManager garbage,
            @NotNull PlatformTransactionManager transactions,
            @Value("${app.batch.map-content-sweep.delay-minutes:15}") int delayMinutes,
            @Value("${app.batch.map-content-sweep.batch-size:200}") int batchSize,
            @Value("${app.batch.map-content-reconcile.min-age-hours:24}") int minAgeHours,
            @Value("${app.batch.map-content-reconcile.delete:false}") boolean reconcileDeletes,
            @Value("${app.batch.map-content-reconcile.max-unreferenced-ratio:0.01}") double maxUnreferencedRatio,
            @Value("${app.batch.map-content-reconcile.max-unreferenced:100000}") int maxUnreferenced) {
        this.store = store;
        this.garbage = garbage;
        this.transaction = new TransactionTemplate(transactions);
        this.sweepDelay = Duration.ofMinutes(Math.max(0, delayMinutes));
        // The most keys that one DeleteObjects takes.
        this.batchSize = Math.clamp(batchSize, 1, 1000);
        this.reconcileMinAge = Duration.ofHours(Math.max(1, minAgeHours));
        this.reconcileDeletes = reconcileDeletes;
        this.maxUnreferencedRatio = maxUnreferencedRatio;
        this.maxUnreferenced = Math.max(0, maxUnreferenced);
    }

    /** Deletes the objects discarded before the delay; processed are the keys, changed the objects deleted. */
    @NotNull
    public JobResult sweep() {
        if (!store.hasBucket()) {
            return new JobResult(0, 0);
        }
        // Where what it deletes comes from: the keys discarded since the last sweep, which are about those it deletes
        // now, 15 minutes later.
        final Map<MapContentGarbageManager.Reason, Long> sources = garbage.drainDiscarded();
        final Calendar before = Calendar.getInstance();
        before.add(Calendar.SECOND, (int) -sweepDelay.toSeconds());

        int processed = 0;
        int deleted = 0;
        while (true) {
            final int[] done = transaction.execute(status -> {
                final List<String> due = garbage.findDue(before, batchSize);
                final Set<String> referenced = garbage.findReferenced(due);
                final List<String> unused = new ArrayList<>();
                for (String key : due) {
                    if (!referenced.contains(key) && isKey(key)) {
                        unused.add(key);
                    }
                }
                // From the bucket first: if the forget fails, the next run deletes them again, which is harmless.
                store.delete(unused);
                garbage.forget(due);
                return new int[]{due.size(), unused.size()};
            });
            if (done == null || done[0] == 0) {
                break;
            }
            processed += done[0];
            deleted += done[1];
            if (processed % 100_000 < done[0]) {
                logger.info("Map content sweep: {} objects deleted so far", deleted);
            }
        }
        if (processed > 0 || !sources.isEmpty()) {
            logger.info("Map content sweep: {} objects deleted of {} in the queue; discarded since the last sweep: {}",
                    deleted, processed, sources.isEmpty() ? "none" : sources);
        }
        return new JobResult(processed, deleted);
    }

    /**
     * Looks for the objects of the bucket that no row points to; processed are the objects listed, changed those
     * sent to the garbage (none, unless {@code delete} is set).
     */
    @NotNull
    public JobResult reconcile() {
        if (!store.hasBucket()) {
            return new JobResult(0, 0);
        }
        final Instant olderThan = Instant.now().minus(reconcileMinAge);
        final List<String> unreferenced = new ArrayList<>();
        int listed = 0;
        int found = 0;
        Optional<String> after = Optional.empty();
        do {
            final MapBucket.Page page = store.list(after, 1000);
            listed += page.keys().size();
            final List<String> candidates = page.keys().stream()
                    .filter(object -> object.lastModified().isBefore(olderThan))
                    .map(MapBucket.Listed::key)
                    .toList();
            if (!candidates.isEmpty()) {
                final Set<String> referenced = transaction.execute(status -> garbage.findReferenced(candidates));
                for (String key : candidates) {
                    if (!referenced.contains(key)) {
                        found++;
                        if (unreferenced.size() < maxUnreferenced) {
                            unreferenced.add(key);
                        }
                    }
                }
            }
            after = page.next();
        } while (after.isPresent());

        logger.info("Map content reconcile: {} objects in the bucket, {} that no row points to", listed, found);
        if (found == 0 || !reconcileDeletes) {
            return new JobResult(listed, 0);
        }
        if (found > maxUnreferenced || found > listed * maxUnreferencedRatio) {
            logger.error("Map content reconcile deleted nothing: {} of {} objects look unreferenced, more than the "
                    + "limit. Is the database the one of this bucket?", found, listed);
            return new JobResult(listed, 0);
        }
        // To the garbage, so that the sweep checks the references again before it deletes them.
        for (int from = 0; from < unreferenced.size(); from += batchSize) {
            final List<String> batch = unreferenced.subList(from, Math.min(from + batchSize, unreferenced.size()));
            transaction.executeWithoutResult(status -> garbage.discard(batch, MapContentGarbageManager.Reason.RECONCILE));
        }
        return new JobResult(listed, unreferenced.size());
    }

    /** A key that is not one of a map is forgotten without touching the bucket. */
    private boolean isKey(@NotNull String key) {
        try {
            store.keys().check(key);
            return true;
        } catch (IllegalArgumentException e) {
            logger.error("Map content sweep: an entry of the garbage is not a key of a map; it is forgotten");
            return false;
        }
    }
}
