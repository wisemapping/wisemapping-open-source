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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.Mockito.*;

/** Each schedule runs its own job; how a job runs is in {@link BatchJobRunnerTest}. */
@ExtendWith(MockitoExtension.class)
class SchedulerUnitTest {

    @Mock
    private BatchJobRunner jobRunner;

    @InjectMocks
    private SpamDetectionScheduler spamDetection;

    @InjectMocks
    private SpamUserSuspensionScheduler spamUserSuspension;

    @InjectMocks
    private InactiveUserSuspensionScheduler inactiveUserSuspension;

    @InjectMocks
    private InactiveMindmapMigrationScheduler inactiveMindmapMigration;

    @InjectMocks
    private HistoryCleanupScheduler historyCleanup;

    @Mock
    private MapContentStore store;

    @Test
    void eachScheduleRunsItsJob() {
        spamDetection.processSpamDetection();
        spamUserSuspension.processSpamUserSuspension();
        inactiveUserSuspension.processInactiveUserSuspension();
        inactiveMindmapMigration.processInactiveMindmapMigration();
        historyCleanup.cleanupHistory();
        when(store.hasBucket()).thenReturn(true);
        when(jobRunner.isEnabled(any())).thenReturn(true);
        final MapContentCleanupScheduler mapContentCleanup = new MapContentCleanupScheduler(jobRunner, store);
        mapContentCleanup.sweep();
        mapContentCleanup.reconcile();
        mapContentCleanup.migrate();
        mapContentCleanup.releaseDatabase();

        for (BatchJob job : BatchJob.values()) {
            verify(jobRunner).run(job, Trigger.SCHEDULE);
        }
        verify(jobRunner, times(4)).isEnabled(any());
        verifyNoMoreInteractions(jobRunner);
    }

    @Test
    void theCleanupOfTheBucketDoesNotRunWithoutOne() {
        final MapContentCleanupScheduler mapContentCleanup = new MapContentCleanupScheduler(jobRunner, store);
        mapContentCleanup.sweep();
        mapContentCleanup.reconcile();
        mapContentCleanup.migrate();
        mapContentCleanup.releaseDatabase();

        verifyNoInteractions(jobRunner);
    }

    @Test
    void theStartOfTheServerRunsAJobOnlyWhenItsSettingsSaySo() {
        ReflectionTestUtils.setField(historyCleanup, "startupEnabled", false);
        historyCleanup.processHistoryCleanupOnStartup();
        verifyNoInteractions(jobRunner);

        ReflectionTestUtils.setField(historyCleanup, "startupEnabled", true);
        historyCleanup.processHistoryCleanupOnStartup();
        verify(jobRunner).run(BatchJob.HISTORY_CLEANUP, Trigger.STARTUP);
    }
}
