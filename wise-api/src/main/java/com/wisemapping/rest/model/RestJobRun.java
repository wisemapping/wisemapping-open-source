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

package com.wisemapping.rest.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.wisemapping.model.BatchJobRun;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Calendar;

/** A run of a scheduled job, for the administrators. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RestJobRun(int id, @NotNull String jobId, @NotNull String status, @NotNull String trigger,
                         @NotNull String requestedAt, @Nullable String startedAt, @Nullable Long durationMs,
                         @Nullable Integer itemsProcessed, @Nullable Integer itemsChanged,
                         @Nullable String errorMessage) {

    @NotNull
    public static RestJobRun of(@NotNull BatchJobRun run) {
        final Calendar startedAt = run.getStartedAt();
        return new RestJobRun(run.getId(), run.getJobId(), run.getStatus().name(), run.getTrigger().name(),
                run.getRequestedAt().toInstant().toString(), startedAt == null ? null : startedAt.toInstant().toString(),
                run.getDurationMs(), run.getItemsProcessed(), run.getItemsChanged(), run.getErrorMessage());
    }
}
