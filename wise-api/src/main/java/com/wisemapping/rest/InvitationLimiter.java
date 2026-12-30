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
 * How many invitation emails an account sends ({@code collaborationInviteLimiter}): each new collaborator and
 * each change of role sends one, from WiseMapping's address, to whatever address the owner of a map gives.
 * Each account has its own limit.
 */
@Component
class InvitationLimiter {
    private static final String CONFIGURATION = "collaborationInviteLimiter";
    /** Forgetting them gives each one a new period: a spammer would need this many accounts to make it happen. */
    private static final int MAX_ACCOUNTS = 10_000;

    private final RateLimiterConfig config;
    private final Map<Integer, RateLimiter> limiters = new ConcurrentHashMap<>();

    InvitationLimiter(@NotNull RateLimiterRegistry registry) {
        this.config = registry.rateLimiter(CONFIGURATION).getRateLimiterConfig();
    }

    /**
     * Takes all the emails of a request at once, before anything changes: a refused request changes nothing.
     *
     * @throws RequestNotPermitted when the account would send more than its limit
     */
    void check(int accountId, int emails) {
        if (emails == 0) {
            return;
        }
        if (limiters.size() >= MAX_ACCOUNTS) {
            limiters.clear();
        }
        final RateLimiter limiter = limiters.computeIfAbsent(accountId,
                id -> RateLimiter.of(CONFIGURATION + "-" + id, config));
        if (!limiter.acquirePermission(emails)) {
            throw RequestNotPermitted.createRequestNotPermitted(limiter);
        }
    }
}
