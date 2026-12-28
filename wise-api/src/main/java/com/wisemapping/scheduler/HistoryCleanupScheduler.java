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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduler for cleaning up old mindmap history entries.
 * What it removes is in {@link com.wisemapping.service.HistoryPurgeService}.
 * Uses pagination to prevent memory issues with large datasets.
 */
@Component
@ConditionalOnProperty(name = "app.batch.history-cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class HistoryCleanupScheduler {

    @Autowired
    private BatchJobRunner jobRunner;

    @Value("${app.batch.history-cleanup.startup-enabled:false}")
    private boolean startupEnabled;

    /**
     * Scheduled task that runs every Saturday at 09:00 PM (21:00) Argentina time to clean up old mindmap history entries.
     * Scheduled 6 hours after inactive mindmap migration to spread weekend batch jobs.
     * 
     * Cron expression: "0 0 21 * * SAT" means:
     * - 0 seconds
     * - 0 minutes
     * - 21 hours (9:00 PM / 21:00)
     * - Every day of month
     * - Every month
     * - Saturday only
     */
    @Scheduled(cron = "${app.batch.history-cleanup.cron-expression:0 0 21 * * SAT}", zone = "America/Argentina/Buenos_Aires")
    @Async
    public void cleanupHistory() {
        jobRunner.run(BatchJob.HISTORY_CLEANUP, Trigger.SCHEDULE);
    }

    /**
     * Startup task that runs when the application is ready.
     * Only executes if startupEnabled is true.
     * Runs asynchronously to avoid blocking application startup.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Async
    public void processHistoryCleanupOnStartup() {
        if (!startupEnabled) {
            return;
        }
        
        jobRunner.run(BatchJob.HISTORY_CLEANUP, Trigger.STARTUP);
    }
}