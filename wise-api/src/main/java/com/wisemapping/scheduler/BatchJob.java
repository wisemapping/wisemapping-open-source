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

import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.Optional;

/** The jobs that run on a schedule, and that an administrator can start. */
public enum BatchJob {
    SPAM_DETECTION("spam-detection", null),
    SPAM_USER_SUSPENSION("spam-user-suspension", BatchJob.ARGENTINA),
    INACTIVE_USER_SUSPENSION("inactive-user-suspension", BatchJob.ARGENTINA),
    INACTIVE_MINDMAP_MIGRATION("inactive-mindmap-migration", BatchJob.ARGENTINA),
    HISTORY_CLEANUP("history-cleanup", BatchJob.ARGENTINA),
    MAP_CONTENT_SWEEP("map-content-sweep", null),
    MAP_CONTENT_RECONCILE("map-content-reconcile", null),
    MAP_CONTENT_MIGRATION("map-content-migration", null),
    MAP_CONTENT_RELEASE_DATABASE("map-content-release-database", null);

    /** The time zone of the schedules, as their {@code @Scheduled} says. */
    public static final String ARGENTINA = "America/Argentina/Buenos_Aires";

    private final String id;
    private final String zone;

    BatchJob(@NotNull String id, String zone) {
        this.id = id;
        this.zone = zone;
    }

    /** What the API calls it, and the name of its settings: {@code app.batch.<id>}. */
    @NotNull
    public String getId() {
        return id;
    }

    /** The time zone of its schedule; empty for the one of the server. */
    @NotNull
    public Optional<String> getZone() {
        return Optional.ofNullable(zone);
    }

    @NotNull
    public static Optional<BatchJob> byId(@NotNull String id) {
        return Arrays.stream(values()).filter(job -> job.id.equals(id)).findFirst();
    }
}
