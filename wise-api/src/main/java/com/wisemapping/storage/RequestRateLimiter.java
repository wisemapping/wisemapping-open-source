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


package com.wisemapping.storage;

import org.jetbrains.annotations.NotNull;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * The requests per second that the moves of contents to the bucket may make, all together: those on access and the
 * migration job share it, so that the saves of the people editing always have room
 * ({@code app.storage.map-content.move.max-requests-per-second}).
 */
@Component
public class RequestRateLimiter {
    private final long intervalNanos;
    private long next = System.nanoTime();

    public RequestRateLimiter(@NotNull StorageProperties properties) {
        final double perSecond = properties.getMapContent().getMove().getMaxRequestsPerSecond();
        this.intervalNanos = perSecond <= 0 ? 0 : (long) (TimeUnit.SECONDS.toNanos(1) / perSecond);
    }

    /** Waits for the turn of one request. */
    public void acquire() {
        if (intervalNanos == 0) {
            return;
        }
        final long wait;
        synchronized (this) {
            final long now = System.nanoTime();
            // A pause does not let a burst through afterwards.
            next = Math.max(next, now);
            wait = next - now;
            next += intervalNanos;
        }
        if (wait > 0) {
            LockSupport.parkNanos(wait);
        }
    }
}
