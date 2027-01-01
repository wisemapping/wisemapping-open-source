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
import com.wisemapping.model.BatchJobRun.Trigger;
import com.wisemapping.service.HistoryPurgeService;
import com.wisemapping.service.InactiveMindmapMigrationService;
import com.wisemapping.service.InactiveUserService;
import com.wisemapping.service.MapContentCleanupService;
import com.wisemapping.service.MapContentMigrationService;
import com.wisemapping.service.SpamDetectionBatchService;
import com.wisemapping.service.SpamUserSuspensionService;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Calendar;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Runs the scheduled jobs and keeps a record of each run, whoever starts it: the schedule, the start of the server
 * or an administrator. A job never runs twice at a time; which ones are running is kept in memory (single API
 * instance).
 *
 * <p>The jobs wait for each other on one thread, except the sweep of the bucket, which has its own: a move or a
 * release of the map contents lasts hours, and the objects discarded meanwhile would wait for it.
 */
@Service
public class BatchJobRunner {
    private static final Logger logger = LoggerFactory.getLogger(BatchJobRunner.class);
    private static final int MONTHS_KEPT = 6;
    /** Longer than two servers are up together in a deploy: none closes what the other has just started. */
    private static final int LOST_AFTER_MINUTES = 10;
    /** The thread of the sweep of the bucket, apart from that of the other jobs. */
    public static final String SWEEP_EXECUTOR = "mapContentSweepExecutor";

    private final BatchJobRunManager runs;
    private final Environment environment;
    private final TaskExecutor taskExecutor;
    private final TaskExecutor sweepExecutor;
    private final SpamDetectionBatchService spamDetection;
    private final SpamUserSuspensionService spamUserSuspension;
    private final InactiveUserService inactiveUsers;
    private final InactiveMindmapMigrationService inactiveMindmaps;
    private final HistoryPurgeService historyPurge;
    private final MapContentCleanupService mapContentCleanup;
    private final MapContentMigrationService mapContentMigration;

    private final Calendar createdAt = Calendar.getInstance();
    private final Set<BatchJob> active = Collections.synchronizedSet(EnumSet.noneOf(BatchJob.class));
    /** The ids of the runs this server has, waiting or running. */
    private final Set<Integer> ownRuns = ConcurrentHashMap.newKeySet();

    public BatchJobRunner(@NotNull BatchJobRunManager runs, @NotNull Environment environment,
            @NotNull @Qualifier("taskExecutor") TaskExecutor taskExecutor,
            @NotNull @Qualifier(SWEEP_EXECUTOR) TaskExecutor sweepExecutor,
            @NotNull SpamDetectionBatchService spamDetection, @NotNull SpamUserSuspensionService spamUserSuspension,
            @NotNull InactiveUserService inactiveUsers, @NotNull InactiveMindmapMigrationService inactiveMindmaps,
            @NotNull HistoryPurgeService historyPurge, @NotNull MapContentCleanupService mapContentCleanup,
            @NotNull MapContentMigrationService mapContentMigration) {
        this.runs = runs;
        this.environment = environment;
        this.taskExecutor = taskExecutor;
        this.sweepExecutor = sweepExecutor;
        this.spamDetection = spamDetection;
        this.spamUserSuspension = spamUserSuspension;
        this.inactiveUsers = inactiveUsers;
        this.inactiveMindmaps = inactiveMindmaps;
        this.historyPurge = historyPurge;
        this.mapContentCleanup = mapContentCleanup;
        this.mapContentMigration = mapContentMigration;
    }

    /** Runs the job in this thread. An error is logged and recorded, never thrown. */
    public void run(@NotNull BatchJob job, @NotNull Trigger trigger) {
        if (!active.add(job)) {
            logger.warn("Job {} not run by {}: it is running already", job.getId(), trigger);
            return;
        }
        try {
            execute(job, new BatchJobRun(job.getId(), trigger));
        } finally {
            active.remove(job);
        }
    }

    /**
     * Leaves the job to run in the background, after those that are running on its thread.
     *
     * @return the run, still waiting for its turn
     */
    @NotNull
    public BatchJobRun start(@NotNull BatchJob job) throws JobNotStartedException {
        if (!isEnabled(job)) {
            throw new JobNotStartedException("Job " + job.getId() + " is disabled");
        }
        if (!active.add(job)) {
            throw new JobNotStartedException("Job " + job.getId() + " is running already");
        }
        boolean submitted = false;
        try {
            final BatchJobRun run = own(runs.save(new BatchJobRun(job.getId(), Trigger.MANUAL)));
            executorOf(job).execute(() -> {
                try {
                    execute(job, run);
                } finally {
                    active.remove(job);
                }
            });
            submitted = true;
            return run;
        } finally {
            if (!submitted) {
                active.remove(job);
            }
        }
    }

    @NotNull
    private TaskExecutor executorOf(@NotNull BatchJob job) {
        return job == BatchJob.MAP_CONTENT_SWEEP ? sweepExecutor : taskExecutor;
    }

    public boolean isEnabled(@NotNull BatchJob job) {
        return environment.getProperty(setting(job, "enabled"), Boolean.class, true);
    }

    /** When the schedule runs it next; empty if it does not. */
    @NotNull
    public Optional<Instant> nextRun(@NotNull BatchJob job) {
        final String cron = environment.getProperty(setting(job, "cron-expression"), "");
        if (!isEnabled(job) || !CronExpression.isValidExpression(cron)) {
            return Optional.empty();
        }
        final ZoneId zone = job.getZone().map(ZoneId::of).orElseGet(ZoneId::systemDefault);
        return Optional.ofNullable(CronExpression.parse(cron).next(ZonedDateTime.now(zone))).map(ZonedDateTime::toInstant);
    }

    /** Before any job of the start of the server. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public void closeInterruptedRuns() {
        try {
            final int closed = runs.interruptUnfinished(createdAt);
            if (closed > 0) {
                logger.warn("{} job runs were cut by the last stop of the server", closed);
            }
        } catch (RuntimeException e) {
            logger.error("The job runs cut by the last stop of the server could not be closed", e);
        }
    }

    /**
     * Closes the runs that no server has any more. The start of the server is not enough: in a deploy the previous one
     * is still up then, and can start a job, or record the progress of one that was closed, before it is stopped.
     */
    @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void closeLostRuns() {
        final Calendar limit = Calendar.getInstance();
        limit.add(Calendar.MINUTE, -LOST_AFTER_MINUTES);
        try {
            final int closed = runs.interruptUnfinished(limit, Set.copyOf(ownRuns));
            if (closed > 0) {
                logger.warn("{} job runs were cut by the stop of another server", closed);
            }
        } catch (RuntimeException e) {
            logger.error("The job runs cut by the stop of another server could not be closed", e);
        }
    }

    @NotNull
    private BatchJobRun own(@NotNull BatchJobRun run) {
        if (run.getId() != null) {
            ownRuns.add(run.getId());
        }
        return run;
    }

    private void disown(@NotNull BatchJobRun run) {
        if (run.getId() != null) {
            ownRuns.remove(run.getId());
        }
    }

    private void execute(@NotNull BatchJob job, @NotNull BatchJobRun requested) {
        requested.start();
        final BatchJobRun run = own(record(requested));
        logger.info("Job {} started by {}", job.getId(), run.getTrigger());

        final long start = System.nanoTime();
        try {
            final JobResult result = work(job, (processed, changed) -> {
                run.progress(processed, changed);
                record(run);
            });
            run.succeed(elapsedMs(start), result.processed(), result.changed());
            logger.info("Job {} finished in {} ms: {} processed, {} changed", job.getId(), run.getDurationMs(),
                    result.processed(), result.changed());
        } catch (Exception e) {
            run.fail(elapsedMs(start), e);
            logger.error("Job {} failed after {} ms", job.getId(), run.getDurationMs(), e);
        } catch (Error e) {
            run.fail(elapsedMs(start), e);
            throw e;
        } finally {
            record(run);
            disown(run);
            deleteOldRuns();
        }
    }

    @NotNull
    private JobResult work(@NotNull BatchJob job, @NotNull JobProgress progress) {
        return switch (job) {
            case SPAM_DETECTION -> spamDetection.processPublicMapsSpamDetection();
            case SPAM_USER_SUSPENSION -> spamUserSuspension.processSpamUserSuspension();
            case INACTIVE_USER_SUSPENSION -> inactiveUsers.processInactiveUsers();
            case INACTIVE_MINDMAP_MIGRATION -> inactiveMindmaps.processInactiveMindmapMigration();
            case HISTORY_CLEANUP -> new JobResult(null, historyPurge.purgeHistory());
            case MAP_CONTENT_SWEEP -> mapContentCleanup.sweep();
            case MAP_CONTENT_RECONCILE -> mapContentCleanup.reconcile();
            case MAP_CONTENT_MIGRATION -> mapContentMigration.migrate(progress);
            case MAP_CONTENT_RELEASE_DATABASE -> mapContentMigration.release(progress);
        };
    }

    /** A job runs even when its record can not be written. */
    @NotNull
    private BatchJobRun record(@NotNull BatchJobRun run) {
        try {
            return runs.save(run);
        } catch (RuntimeException e) {
            logger.error("The run of job {} could not be recorded", run.getJobId(), e);
            return run;
        }
    }

    private void deleteOldRuns() {
        final Calendar limit = Calendar.getInstance();
        limit.add(Calendar.MONTH, -MONTHS_KEPT);
        try {
            runs.deleteBefore(limit);
        } catch (RuntimeException e) {
            logger.error("The old job runs could not be deleted", e);
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    @NotNull
    private static String setting(@NotNull BatchJob job, @NotNull String name) {
        return "app.batch." + job.getId() + "." + name;
    }
}
