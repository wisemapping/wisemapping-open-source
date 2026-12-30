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

package com.wisemapping.model;

import jakarta.persistence.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Calendar;

/** One run of a scheduled job: when, how long, who asked for it and what it did. */
@Entity
@Table(name = "batch_job_run")
public class BatchJobRun {
    private static final int MAX_ERROR_LENGTH = 1000;

    public enum Status {
        /** Waiting for its turn: the jobs run one at a time. */
        QUEUED,
        RUNNING,
        SUCCEEDED,
        FAILED,
        /** The server stopped before it finished. */
        INTERRUPTED
    }

    public enum Trigger {
        SCHEDULE,
        STARTUP,
        MANUAL
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "job_id", nullable = false, length = 50)
    private String jobId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    // "trigger" is a reserved word of SQL.
    @Enumerated(EnumType.STRING)
    @Column(name = "started_by", nullable = false, length = 20)
    private Trigger trigger;

    @Column(name = "requested_at", nullable = false)
    private Calendar requestedAt;

    @Column(name = "started_at")
    private Calendar startedAt;

    // Not from the dates: some databases keep them without the milliseconds.
    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "items_processed")
    private Integer itemsProcessed;

    @Column(name = "items_changed")
    private Integer itemsChanged;

    @Column(name = "error_message", length = MAX_ERROR_LENGTH)
    private String errorMessage;

    protected BatchJobRun() {
    }

    public BatchJobRun(@NotNull String jobId, @NotNull Trigger trigger) {
        this.jobId = jobId;
        this.trigger = trigger;
        this.status = Status.QUEUED;
        this.requestedAt = Calendar.getInstance();
    }

    public void start() {
        status = Status.RUNNING;
        startedAt = Calendar.getInstance();
    }

    /** What it did so far, while it runs: the counts the end replaces. */
    public void progress(int processed, int changed) {
        itemsProcessed = processed;
        itemsChanged = changed;
    }

    public void succeed(long durationMs, @Nullable Integer processed, int changed) {
        status = Status.SUCCEEDED;
        this.durationMs = durationMs;
        itemsProcessed = processed;
        itemsChanged = changed;
    }

    public void fail(long durationMs, @NotNull Throwable error) {
        status = Status.FAILED;
        this.durationMs = durationMs;
        final String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        errorMessage = message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
    }

    @Nullable
    public Integer getId() {
        return id;
    }

    @NotNull
    public String getJobId() {
        return jobId;
    }

    @NotNull
    public Status getStatus() {
        return status;
    }

    @NotNull
    public Trigger getTrigger() {
        return trigger;
    }

    @NotNull
    public Calendar getRequestedAt() {
        return requestedAt;
    }

    @Nullable
    public Calendar getStartedAt() {
        return startedAt;
    }

    @Nullable
    public Long getDurationMs() {
        return durationMs;
    }

    @Nullable
    public Integer getItemsProcessed() {
        return itemsProcessed;
    }

    @Nullable
    public Integer getItemsChanged() {
        return itemsChanged;
    }

    @Nullable
    public String getErrorMessage() {
        return errorMessage;
    }
}
