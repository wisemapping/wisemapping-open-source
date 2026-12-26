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

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.KeyPair;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenUtilTest {

    /** The secret application.yml used to ship; it is public. */
    private static final String FORMER_DEFAULT = "dlqxKAg685SaKhsQXIMeM=JWCw3bkl3Ei3Tb7LMlnd19oMd66burPNlJ0Po1qguyjgpakQTk2CN3";
    private static final String CONFIGURED =
            "d2lzZW1hcHBpbmctdGVzdC1vbmx5LWp3dC1zZWNyZXQtZG8tbm90LXVzZS1pbi1wcm9kdWN0aW9u";
    private static final UserDetails USER = User.withUsername("someone@example.org").password("x").build();

    @Test
    @DisplayName("Without a configured secret a random one is generated per instance")
    void generatesSecretWhenNoneIsConfigured() {
        final JwtTokenUtil first = util("");
        final JwtTokenUtil second = util(null);

        final String token = first.generateJwtToken(USER);

        assertThat(first.validateJwtToken(token)).isTrue();
        assertThat(accepts(second, token)).as("each instance must have its own random key").isFalse();
    }

    @Test
    @DisplayName("The former public default is replaced, so tokens forged with it are rejected")
    void formerDefaultSecretIsNotUsed() {
        final JwtTokenUtil util = util(FORMER_DEFAULT);

        assertThat(accepts(util, forge(FORMER_DEFAULT))).isFalse();
    }

    @Test
    @DisplayName("A configured secret is used as is")
    void configuredSecretIsUsed() {
        final JwtTokenUtil util = util(CONFIGURED);

        assertThat(util.validateJwtToken(forge(CONFIGURED))).isTrue();
        assertThat(util.extractFromJwtToken(util.generateJwtToken(USER))).isEqualTo(USER.getUsername());
    }

    @Test
    @DisplayName("A secret shorter than 256 bits stops the startup")
    void weakSecretFailsAtStartup() {
        assertThatThrownBy(() -> util("c2hvcnQ=")) // "short"
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.jwt.secret");
    }

    @Test
    @DisplayName("A compressed token is rejected even with a valid signature: compression is never inflated")
    void compressedTokenIsRejected() {
        final JwtTokenUtil util = util(CONFIGURED);
        final String compressed = Jwts.builder()
                .subject(USER.getUsername())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .compressWith(Jwts.ZIP.DEF)
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(CONFIGURED)))
                .compact();

        assertThat(accepts(util, compressed)).isFalse();
        assertThatThrownBy(() -> util.extractFromJwtToken(compressed)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("An encrypted token (JWE) is rejected, as in the decompression attack of CVE-2026-142242")
    void encryptedTokenIsRejected() {
        final JwtTokenUtil util = util(CONFIGURED);
        final KeyPair recipient = Jwts.SIG.RS256.keyPair().build();
        final String jwe = Jwts.builder()
                .subject(USER.getUsername())
                .compressWith(Jwts.ZIP.DEF)
                .encryptWith(recipient.getPublic(), Jwts.KEY.RSA_OAEP_256, Jwts.ENC.A256GCM)
                .compact();

        assertThat(accepts(util, jwe)).isFalse();
        assertThatThrownBy(() -> util.extractFromJwtToken(jwe)).isInstanceOf(JwtException.class);
    }

    private static JwtTokenUtil util(@Nullable String secret) {
        final JwtTokenUtil util = new JwtTokenUtil();
        ReflectionTestUtils.setField(util, "jwtSecret", secret);
        ReflectionTestUtils.setField(util, "jwtExpirationMin", 10);
        util.initSigningKey();
        return util;
    }

    /** validateJwtToken answers false for some invalid tokens and throws for a bad signature. */
    private static boolean accepts(JwtTokenUtil util, String token) {
        try {
            return util.validateJwtToken(token);
        } catch (JwtException e) {
            return false;
        }
    }

    private static String forge(String secret) {
        return Jwts.builder()
                .subject("admin@wisemapping.org")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(secret)))
                .compact();
    }
}
