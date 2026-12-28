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

package com.wisemapping.rest;

import com.wisemapping.dao.BatchJobRunManager;
import com.wisemapping.exceptions.JobNotStartedException;
import com.wisemapping.rest.model.PaginatedResponse;
import com.wisemapping.rest.model.RestJob;
import com.wisemapping.rest.model.RestJobRun;
import com.wisemapping.scheduler.BatchJob;
import com.wisemapping.scheduler.BatchJobRunner;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/** The scheduled jobs: when each one runs, its last runs, and starting one now. */
@RestController
@RequestMapping("/api/restful/admin/jobs")
@PreAuthorize("isAuthenticated() and hasRole('ROLE_ADMIN')")
public class AdminJobController {
    private static final int MAX_PAGE_SIZE = 200;
    private static final int MAX_PAGE_INDEX = 10_000;

    private final BatchJobRunner runner;
    private final BatchJobRunManager runs;

    public AdminJobController(@NotNull BatchJobRunner runner, @NotNull BatchJobRunManager runs) {
        this.runner = runner;
        this.runs = runs;
    }

    @GetMapping(produces = "application/json")
    public List<RestJob> getJobs() {
        return Arrays.stream(BatchJob.values())
                .map(job -> new RestJob(job.getId(), runner.isEnabled(job),
                        runner.nextRun(job).map(Instant::toString).orElse(null),
                        runs.findLast(job.getId()).map(RestJobRun::of).orElse(null)))
                .toList();
    }

    /** The runs of a job, or of all of them, the last one first. */
    @GetMapping(value = "/runs", produces = "application/json")
    public PaginatedResponse<RestJobRun> getRuns(@RequestParam(required = false) @Nullable String jobId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int pageSize) {
        final String job = jobId == null || jobId.isEmpty() ? null : findJob(jobId).getId();
        final int index = Math.clamp(page, 0, MAX_PAGE_INDEX);
        final int size = Math.clamp(pageSize, 1, MAX_PAGE_SIZE);
        final List<RestJobRun> data = runs.find(job, index * size, size).stream().map(RestJobRun::of).toList();
        return new PaginatedResponse<>(data, index, size, runs.count(job));
    }

    @PostMapping(value = "/{jobId}/runs", produces = "application/json")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RestJobRun startJob(@PathVariable String jobId) throws JobNotStartedException {
        return RestJobRun.of(runner.start(findJob(jobId)));
    }

    @NotNull
    private static BatchJob findJob(@NotNull String jobId) {
        return BatchJob.byId(jobId)
                .orElseThrow(() -> new IllegalArgumentException("Job '" + jobId + "' could not be found"));
    }
}
