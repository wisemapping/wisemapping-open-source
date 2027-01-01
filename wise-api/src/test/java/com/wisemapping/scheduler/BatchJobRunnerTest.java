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

import com.wisemapping.dao.BatchJobRunManager;
import com.wisemapping.exceptions.JobNotStartedException;
import com.wisemapping.model.BatchJobRun;
import com.wisemapping.model.BatchJobRun.Status;
import com.wisemapping.model.BatchJobRun.Trigger;
import com.wisemapping.service.HistoryPurgeService;
import com.wisemapping.service.MapContentCleanupService;
import com.wisemapping.service.MapContentMigrationService;
import com.wisemapping.service.InactiveMindmapMigrationService;
import com.wisemapping.service.InactiveUserService;
import com.wisemapping.service.SpamDetectionBatchService;
import com.wisemapping.service.SpamUserSuspensionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BatchJobRunnerTest {

    @Mock
    private BatchJobRunManager runs;
    @Mock
    private SpamDetectionBatchService spamDetection;
    @Mock
    private SpamUserSuspensionService spamUserSuspension;
    @Mock
    private InactiveUserService inactiveUsers;
    @Mock
    private InactiveMindmapMigrationService inactiveMindmaps;
    @Mock
    private HistoryPurgeService historyPurge;
    @Mock
    private MapContentCleanupService mapContentCleanup;
    @Mock
    private MapContentMigrationService mapContentMigration;

    private final MockEnvironment environment = new MockEnvironment();
    /** What was left to the background, run by hand. */
    private final List<Runnable> background = new ArrayList<>();
    /** What was left to the thread of the sweep. */
    private final List<Runnable> sweepBackground = new ArrayList<>();
    private final List<Status> recorded = new ArrayList<>();
    private BatchJobRun last;
    private BatchJobRunner runner;

    @BeforeEach
    void setUp() {
        lenient().when(runs.save(any())).thenAnswer(call -> {
            last = call.getArgument(0);
            recorded.add(last.getStatus());
            return last;
        });
        runner = new BatchJobRunner(runs, environment, background::add, sweepBackground::add, spamDetection, spamUserSuspension,
                inactiveUsers, inactiveMindmaps, historyPurge, mapContentCleanup,
                mapContentMigration);
    }

    @Test
    void recordsWhatARunDid() {
        when(spamDetection.processPublicMapsSpamDetection()).thenReturn(new JobResult(120, 7));

        runner.run(BatchJob.SPAM_DETECTION, Trigger.SCHEDULE);

        assertEquals(List.of(Status.RUNNING, Status.SUCCEEDED), recorded);
        assertEquals("spam-detection", last.getJobId());
        assertEquals(Trigger.SCHEDULE, last.getTrigger());
        assertEquals(120, last.getItemsProcessed());
        assertEquals(7, last.getItemsChanged());
        assertNotNull(last.getStartedAt());
        assertNotNull(last.getDurationMs());
    }

    @Test
    void aLongJobRecordsWhatItDidWhileItRuns() {
        final List<String> whileRunning = new ArrayList<>();
        when(mapContentMigration.migrate(any())).thenAnswer(call -> {
            final JobProgress progress = call.getArgument(0);
            progress.report(500, 40);
            whileRunning.add(last.getStatus() + " " + last.getItemsProcessed() + "/" + last.getItemsChanged());
            progress.report(1000, 90);
            whileRunning.add(last.getStatus() + " " + last.getItemsProcessed() + "/" + last.getItemsChanged());
            return new JobResult(1200, 100);
        });

        runner.run(BatchJob.MAP_CONTENT_MIGRATION, Trigger.MANUAL);

        assertEquals(List.of("RUNNING 500/40", "RUNNING 1000/90"), whileRunning);
        assertEquals(List.of(Status.RUNNING, Status.RUNNING, Status.RUNNING, Status.SUCCEEDED), recorded);
        assertEquals(1200, last.getItemsProcessed());
        assertEquals(100, last.getItemsChanged());
    }

    @Test
    void recordsAFailureAndLetsTheJobRunAgain() {
        when(historyPurge.purgeHistory()).thenThrow(new IllegalStateException("Database gone")).thenReturn(3);

        assertDoesNotThrow(() -> runner.run(BatchJob.HISTORY_CLEANUP, Trigger.SCHEDULE));
        assertEquals(Status.FAILED, last.getStatus());
        assertEquals("Database gone", last.getErrorMessage());

        runner.run(BatchJob.HISTORY_CLEANUP, Trigger.SCHEDULE);
        assertEquals(Status.SUCCEEDED, last.getStatus());
        assertEquals(3, last.getItemsChanged());
    }

    @Test
    void aJobRunsEvenWhenItsRecordCanNotBeWritten() {
        doThrow(new IllegalStateException("No table")).when(runs).save(any());
        when(spamUserSuspension.processSpamUserSuspension()).thenReturn(new JobResult(null, 0));

        assertDoesNotThrow(() -> runner.run(BatchJob.SPAM_USER_SUSPENSION, Trigger.SCHEDULE));

        verify(spamUserSuspension).processSpamUserSuspension();
    }

    @Test
    void startedByHandItWaitsForItsTurnAndIsNotStartedTwice() throws Exception {
        when(spamDetection.processPublicMapsSpamDetection()).thenReturn(new JobResult(1, 0));

        final BatchJobRun run = runner.start(BatchJob.SPAM_DETECTION);

        assertEquals(Status.QUEUED, run.getStatus());
        assertEquals(Trigger.MANUAL, run.getTrigger());
        verifyNoInteractions(spamDetection);
        assertThrows(JobNotStartedException.class, () -> runner.start(BatchJob.SPAM_DETECTION));
        runner.run(BatchJob.SPAM_DETECTION, Trigger.SCHEDULE);
        verifyNoInteractions(spamDetection);

        background.removeFirst().run();
        assertEquals(List.of(Status.QUEUED, Status.RUNNING, Status.SUCCEEDED), recorded);
        assertDoesNotThrow(() -> runner.start(BatchJob.SPAM_DETECTION));
    }

    @Test
    void theSweepDoesNotWaitForAMoveThatLastsHours() throws Exception {
        when(mapContentCleanup.sweep()).thenReturn(new JobResult(3, 3));

        runner.start(BatchJob.MAP_CONTENT_MIGRATION);
        runner.start(BatchJob.MAP_CONTENT_SWEEP);

        assertEquals(1, background.size());
        assertEquals(1, sweepBackground.size());
        sweepBackground.removeFirst().run();
        assertEquals(Status.SUCCEEDED, last.getStatus());
        assertEquals("map-content-sweep", last.getJobId());
        verifyNoInteractions(mapContentMigration);
    }

    @Test
    void aJobThatCouldNotBeQueuedCanBeStartedAgain() {
        doThrow(new IllegalStateException("Database gone")).doAnswer(call -> call.getArgument(0)).when(runs).save(any());

        assertThrows(IllegalStateException.class, () -> runner.start(BatchJob.SPAM_DETECTION));

        assertDoesNotThrow(() -> runner.start(BatchJob.SPAM_DETECTION));
    }

    @Test
    void closesTheLostRunsButNotThoseItHas() throws Exception {
        doAnswer(call -> {
            final BatchJobRun run = call.getArgument(0);
            ReflectionTestUtils.setField(run, "id", 7);
            return run;
        }).when(runs).save(any());
        when(spamDetection.processPublicMapsSpamDetection()).thenAnswer(call -> {
            runner.closeLostRuns();
            return new JobResult(1, 0);
        });

        runner.start(BatchJob.SPAM_DETECTION);
        runner.closeLostRuns();
        background.removeFirst().run();
        verify(runs, times(2)).interruptUnfinished(any(), eq(Set.of(7)));

        runner.closeLostRuns();
        final ArgumentCaptor<Calendar> before = ArgumentCaptor.forClass(Calendar.class);
        verify(runs).interruptUnfinished(before.capture(), eq(Set.of()));
        assertTrue(before.getValue().toInstant().isBefore(Instant.now().minusSeconds(9 * 60)));
    }

    @Test
    void aDisabledJobIsNotStarted() {
        environment.setProperty("app.batch.spam-detection.enabled", "false");
        environment.setProperty("app.batch.spam-detection.cron-expression", "0 0 0 * * *");

        assertThrows(JobNotStartedException.class, () -> runner.start(BatchJob.SPAM_DETECTION));
        assertTrue(runner.nextRun(BatchJob.SPAM_DETECTION).isEmpty());
        assertTrue(background.isEmpty());
    }

    @Test
    void theNextRunIsInTheTimeZoneOfTheSchedule() {
        environment.setProperty("app.batch.spam-user-suspension.cron-expression", "0 0 18 * * *");

        final Instant next = runner.nextRun(BatchJob.SPAM_USER_SUSPENSION).orElseThrow();

        assertTrue(next.isAfter(Instant.now()));
        assertEquals(18, next.atZone(ZoneId.of(BatchJob.ARGENTINA)).getHour());
    }

    @Test
    void aJobWithoutScheduleHasNoNextRun() {
        environment.setProperty("app.batch.history-cleanup.cron-expression", "-");

        assertTrue(runner.nextRun(BatchJob.HISTORY_CLEANUP).isEmpty());
    }
}
