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

package com.wisemapping.scheduler;

import com.wisemapping.model.BatchJobRun.Trigger;
import com.wisemapping.storage.MapContentStore;
import org.jetbrains.annotations.NotNull;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the jobs of the bucket on their schedules: the sweep of the objects that no row needs, the monthly reconcile,
 * and, only if a schedule is set for them, the migration and the release of the database. None runs on its schedule
 * when there is no bucket, so a server that keeps the maps in the database records no empty runs; an administrator
 * can still start them, and the migration and the release then refuse.
 */
@Component
public class MapContentCleanupScheduler {
    private final BatchJobRunner jobRunner;
    private final MapContentStore store;

    public MapContentCleanupScheduler(@NotNull BatchJobRunner jobRunner, @NotNull MapContentStore store) {
        this.jobRunner = jobRunner;
        this.store = store;
    }

    /**
     * Every 15 minutes: the objects discarded at least {@code delay-minutes} ago. On a thread of its own, so it does
     * not wait for a move or a release of hours.
     */
    @Scheduled(cron = "${app.batch.map-content-sweep.cron-expression:0 */15 * * * *}")
    @Async(BatchJobRunner.SWEEP_EXECUTOR)
    public void sweep() {
        runWithBucket(BatchJob.MAP_CONTENT_SWEEP);
    }

    /** On the first of each month, at 4 AM: only a report, unless {@code delete} is set. */
    @Scheduled(cron = "${app.batch.map-content-reconcile.cron-expression:0 0 4 1 * *}")
    @Async
    public void reconcile() {
        runWithBucket(BatchJob.MAP_CONTENT_RECONCILE);
    }

    /** None by default ({@code -}): an administrator starts it, or sets a nightly schedule until nothing is left. */
    @Scheduled(cron = "${app.batch.map-content-migration.cron-expression:-}")
    @Async
    public void migrate() {
        runWithBucket(BatchJob.MAP_CONTENT_MIGRATION);
    }

    /** None by default ({@code -}). */
    @Scheduled(cron = "${app.batch.map-content-release-database.cron-expression:-}")
    @Async
    public void releaseDatabase() {
        runWithBucket(BatchJob.MAP_CONTENT_RELEASE_DATABASE);
    }

    private void runWithBucket(@NotNull BatchJob job) {
        if (store.hasBucket() && jobRunner.isEnabled(job)) {
            jobRunner.run(job, Trigger.SCHEDULE);
        }
    }
}
