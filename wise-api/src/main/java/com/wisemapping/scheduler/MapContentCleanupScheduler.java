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
 * Runs the sweep of the objects that no row needs, and the monthly reconcile of the bucket. Neither runs on its
 * schedule when there is no bucket, so a server that keeps the maps in the database records no empty runs; an
 * administrator can still start them.
 */
@Component
public class MapContentCleanupScheduler {
    private final BatchJobRunner jobRunner;
    private final MapContentStore store;

    public MapContentCleanupScheduler(@NotNull BatchJobRunner jobRunner, @NotNull MapContentStore store) {
        this.jobRunner = jobRunner;
        this.store = store;
    }

    /** Every 15 minutes: the objects discarded at least {@code delay-minutes} ago. */
    @Scheduled(cron = "${app.batch.map-content-sweep.cron-expression:0 */15 * * * *}")
    @Async
    public void sweep() {
        if (store.hasBucket() && jobRunner.isEnabled(BatchJob.MAP_CONTENT_SWEEP)) {
            jobRunner.run(BatchJob.MAP_CONTENT_SWEEP, Trigger.SCHEDULE);
        }
    }

    /** On the first of each month, at 4 AM: only a report, unless {@code delete} is set. */
    @Scheduled(cron = "${app.batch.map-content-reconcile.cron-expression:0 0 4 1 * *}")
    @Async
    public void reconcile() {
        if (store.hasBucket() && jobRunner.isEnabled(BatchJob.MAP_CONTENT_RECONCILE)) {
            jobRunner.run(BatchJob.MAP_CONTENT_RECONCILE, Trigger.SCHEDULE);
        }
    }
}
