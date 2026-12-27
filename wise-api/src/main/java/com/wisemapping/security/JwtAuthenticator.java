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

package com.wisemapping.security;

import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * The account a session token belongs to. Shared by the REST API ({@code JwtAuthenticationFilter})
 * and the WebSocket connections, so that both accept exactly the same tokens.
 */
@Component
public class JwtAuthenticator {
    private static final Logger logger = LoggerFactory.getLogger(JwtAuthenticator.class);

    @Autowired
    private UserDetailsService userDetailsService;

    @Autowired
    private JwtTokenUtil jwtTokenUtil;

    /**
     * @return the user of a valid token; empty when the token is not valid, or when its account does
     * not exist any more, is not active or is suspended
     */
    @NotNull
    public Optional<UserDetails> authenticate(@NotNull String token) {
        final Optional<String> email = extractEmail(token);
        if (email.isEmpty() || !jwtTokenUtil.validateJwtToken(token)) {
            return Optional.empty();
        }

        try {
            final UserDetails userDetails = userDetailsService.loadUserByUsername(email.get());
            if (userDetails.isEnabled() && userDetails.isAccountNonLocked()) {
                return Optional.of(userDetails);
            }
            logger.warn("User ID {} is suspended or disabled. Rejecting authentication.", userDetails.getUserId());
        } catch (UsernameNotFoundException e) {
            logger.warn("JWT token of a user that does not exist any more. Rejecting authentication.");
        }
        return Optional.empty();
    }

    @NotNull
    private Optional<String> extractEmail(@NotNull String token) {
        try {
            return Optional.ofNullable(jwtTokenUtil.extractFromJwtToken(token));
        } catch (Exception e) {
            logger.debug("Error extracting email from token: {}", e.getMessage());
            return Optional.empty();
        }
    }
}
