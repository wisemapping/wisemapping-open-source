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

@Component
@ConditionalOnProperty(name = "app.batch.spam-detection.enabled", havingValue = "true", matchIfMissing = true)
public class SpamDetectionScheduler {

    @Autowired
    private BatchJobRunner jobRunner;

    @Value("${app.batch.spam-detection.startup-enabled:true}")
    private boolean startupEnabled;

    /**
     * Execute spam detection task once at application startup (async to not block startup)
     */
    @EventListener(ApplicationReadyEvent.class)
    @Async
    public void processSpamDetectionOnStartup() {
        if (!startupEnabled) {
            return;
        }
        
        jobRunner.run(BatchJob.SPAM_DETECTION, Trigger.STARTUP);
    }

    /**
     * Scheduled task that runs every 24 hours to check all public maps for spam content
     * and mark them as spam if detected.
     *
     * Cron expression: "0 0 0 * * *" means:
     * - 0 seconds
     * - 0 minutes
     * - 0 hours (midnight)
     * - Every day of month
     * - Every month
     * - Every day of week
     */
    @Scheduled(cron = "${app.batch.spam-detection.cron-expression:0 0 0 * * *}")
    @Async
    public void processSpamDetection() {
        jobRunner.run(BatchJob.SPAM_DETECTION, Trigger.SCHEDULE);
    }
}
