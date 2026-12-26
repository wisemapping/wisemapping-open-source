package com.wisemapping.security;

import com.wisemapping.model.Account;
import com.wisemapping.service.MetricsService;
import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

import javax.crypto.SecretKey;
import java.io.Serializable;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;

@Component
public class JwtTokenUtil implements Serializable {
    final private Logger logger = LoggerFactory.getLogger(JwtTokenUtil.class);
    public final static String BEARER_TOKEN_PREFIX = "Bearer ";
    /**
     * The secret application.yml shipped until it stopped carrying one. It is public, so an
     * overlay that copied it is treated as if no secret had been configured.
     */
    private static final String FORMER_DEFAULT_JWT_SECRET = "dlqxKAg685SaKhsQXIMeM=JWCw3bkl3Ei3Tb7LMlnd19oMd66burPNlJ0Po1qguyjgpakQTk2CN3";
    private static final int GENERATED_SECRET_BYTES = 64;

    @Value("${app.jwt.secret:}")
    private String jwtSecret;

    private SecretKey signingKey;

    // Accepts only tokens signed with the key above. Compression is disabled: WiseMapping never compresses its
    // tokens, and JJWT through 0.13.0 inflates compressed tokens without a size limit (CVE-2026-142242), so a
    // small crafted token could exhaust the heap. Built once: JJWT parsers are immutable and thread-safe.
    private transient JwtParser parser;

    @PostConstruct
    public void initSigningKey() {
        if (jwtSecret == null || jwtSecret.isBlank() || FORMER_DEFAULT_JWT_SECRET.equals(jwtSecret.trim())) {
            // Generated at startup rather than shipped or baked into the image: a key every
            // installation shares lets anyone forge a token for any account, the admin included.
            final byte[] random = new byte[GENERATED_SECRET_BYTES];
            new SecureRandom().nextBytes(random);
            jwtSecret = Base64.getEncoder().encodeToString(random);
            logger.warn("######################################################################");
            logger.warn("# No JWT secret configured: generated a random one for this run.      #");
            logger.warn("# Users are signed out whenever the API restarts, and instances that  #");
            logger.warn("# share a load balancer reject each other's tokens. Set a fixed       #");
            logger.warn("# secret with APP_JWT_SECRET or app.jwt.secret, for example the       #");
            logger.warn("# output of: openssl rand -base64 64                                   #");
            logger.warn("######################################################################");
        }
        // Built once, and here rather than on first login, so that a secret which is not valid
        // Base64 or is shorter than 256 bits stops the startup instead of failing every login.
        try {
            signingKey = Keys.hmacShaKeyFor(Decoders.BASE64.decode(jwtSecret));
        } catch (RuntimeException e) {
            throw new IllegalStateException("app.jwt.secret must be Base64 and decode to at least 32 bytes "
                    + "(generate one with: openssl rand -base64 64): " + e.getMessage(), e);
        }
        parser = Jwts.parser().verifyWith(signingKey).zip().clear().and().build();
    }

    @Value("${app.jwt.expirationMin}")
    private int jwtExpirationMin;

    @Autowired
    private UserDetailsService userDetailsService;

    @Autowired
    private MetricsService metricsService;

    public String generateJwtToken(@NotNull final UserDetails user) {
        String token = Jwts.builder()
                .subject(user.getUsername())
                .issuedAt(new Date())
                .expiration(new Date((new Date()).getTime() + jwtExpirationMin * 1000L * 60))
                .signWith(key())
                .compact();

        if (token.length() > 3500) {
            logger.error("JWT token size ({}) exceeds safe threshold for browser cookies (3500 bytes)",
                    token.length());
        }
        return token;
    }

    private SecretKey key() {
        return signingKey;
    }

    @Nullable
    public String extractFromJwtToken(String token) {
        return parser.parseSignedClaims(token).getPayload().getSubject();
    }

    public boolean validateJwtToken(@NotNull String authToken) {
        boolean result = false;
        try {
            parser.parseSignedClaims(authToken);
            result = true;
        } catch (MalformedJwtException e) {
            logger.error("Invalid JWT token: {}", e.getMessage());
        } catch (ExpiredJwtException e) {
            logger.error("JWT token is expired: {}", e.getMessage());
        } catch (UnsupportedJwtException e) {
            logger.error("JWT token is unsupported: {}", e.getMessage());
        } catch (IllegalArgumentException e) {
            logger.error("JWT claims string is empty: {}", e.getMessage());
        }

        logger.trace("Is JWT token valid:" + result);
        return result;
    }

    @NotNull
    public String doLogin(@NotNull HttpServletResponse response, @NotNull String email) {
        final UserDetails userDetails = userDetailsService.loadUserByUsername(email);
        if (userDetails instanceof com.wisemapping.security.UserDetails) {
            logger.debug("Performing login (userId={})",
                    ((com.wisemapping.security.UserDetails) userDetails).getUser().getId());
        }

        // Track login telemetry
        if (userDetails instanceof Account) {
            Account account = (Account) userDetails;
            metricsService.trackUserLogin(account, "jwt");
        }

        // Add JWT in the HTTP header ...
        final String token = generateJwtToken(userDetails);
        response.addHeader(HttpHeaders.AUTHORIZATION, BEARER_TOKEN_PREFIX + token);

        return token;
    }
}