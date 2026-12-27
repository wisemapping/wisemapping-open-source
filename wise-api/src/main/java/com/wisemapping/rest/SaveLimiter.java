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

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import org.jetbrains.annotations.NotNull;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How often an account saves maps. Each one has its own limit ({@code mindmapUpdateLimiter}): with a
 * single one for all, the people editing shared maps, saved about once a second, would use it up and the
 * saves of everybody else would be refused.
 */
@Component
class SaveLimiter {
    private static final String CONFIGURATION = "mindmapUpdateLimiter";
    /** More accounts than save within a second. Forgetting them only gives each one a new second. */
    private static final int MAX_ACCOUNTS = 10_000;

    private final RateLimiterConfig config;
    private final Map<Integer, RateLimiter> limiters = new ConcurrentHashMap<>();

    SaveLimiter(@NotNull RateLimiterRegistry registry) {
        this.config = registry.rateLimiter(CONFIGURATION).getRateLimiterConfig();
    }

    /** @throws RequestNotPermitted when the account saves too often */
    void check(int accountId) {
        if (limiters.size() >= MAX_ACCOUNTS) {
            limiters.clear();
        }
        final RateLimiter limiter = limiters.computeIfAbsent(accountId,
                id -> RateLimiter.of(CONFIGURATION + "-" + id, config));
        RateLimiter.waitForPermission(limiter);
    }
}
