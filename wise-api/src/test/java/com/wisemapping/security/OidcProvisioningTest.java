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

import com.wisemapping.config.AppConfig;
import com.wisemapping.model.Account;
import com.wisemapping.model.AuthenticationType;
import com.wisemapping.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Login through the generic OpenID Connect provider (registration id "oidc").
 *
 * <p>Self-registration is disabled on purpose: an instance that delegates identity to
 * its own IdP closes the public sign-up form, and the first OIDC login must still
 * provision the account.
 */
@SpringBootTest(
        classes = {AppConfig.class},
        properties = {
                "app.registration.enabled=false",
                "spring.security.oauth2.client.registration.oidc.client-id=wisemapping",
                "spring.security.oauth2.client.registration.oidc.client-secret=secret",
                "spring.security.oauth2.client.registration.oidc.authorization-grant-type=authorization_code",
                "spring.security.oauth2.client.registration.oidc.scope=openid,profile,email",
                "spring.security.oauth2.client.registration.oidc.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}",
                "spring.security.oauth2.client.provider.oidc.authorization-uri=https://sso.example.com/authorize",
                "spring.security.oauth2.client.provider.oidc.token-uri=https://sso.example.com/token",
                "spring.security.oauth2.client.provider.oidc.jwk-set-uri=https://sso.example.com/jwks",
                "spring.security.oauth2.client.provider.oidc.user-info-uri=https://sso.example.com/userinfo",
                "spring.security.oauth2.client.provider.oidc.user-name-attribute=sub"
        })
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Generic OIDC provisioning")
class OidcProvisioningTest {

    @Autowired
    private OAuth2AuthenticationSuccessHandler successHandler;

    @Autowired
    private UserService userService;

    @Autowired
    private UserDetailsService userDetailsService;

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private MockMvc mockMvc;

    @BeforeEach
    void setUpMockMvc() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(this.webApplicationContext).build();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("First OIDC login provisions an account even when self-registration is disabled")
    void firstLoginProvisionsAccountWithRegistrationDisabled() throws Exception {
        final String email = "oidc-new-" + System.nanoTime() + "@example.org";

        final MockHttpServletResponse response = login(email, "sub-" + System.nanoTime());

        assertTrue(response.getRedirectedUrl().contains("/c/oauth-callback"),
                "unexpected redirect: " + response.getRedirectedUrl());
        assertTrue(response.getRedirectedUrl().contains("provider=oidc"),
                "the frontend needs the provider to confirm an account link: " + response.getRedirectedUrl());
        final Account account = userService.getUserBy(email);
        assertNotNull(account, "the OIDC login must provision the account");
        assertEquals(AuthenticationType.OIDC, account.getAuthenticationType());
        assertEquals("Jane", account.getFirstname());
        assertEquals("Doe", account.getLastname());
        assertEquals("", account.getPassword(), "an OIDC account must not get a usable local password");
    }

    @Test
    @DisplayName("Self-registration stays closed while OIDC provisioning works")
    void selfRegistrationIsRejected() throws Exception {
        mockMvc.perform(post("/api/restful/users")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"form-" + System.nanoTime() + "@example.org\",\"firstname\":\"A\","
                                + "\"lastname\":\"B\",\"password\":\"Secret123!\",\"acceptedTerms\":true}"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("An existing local account is linked to OIDC after sync confirmation")
    void existingDatabaseAccountIsLinked() throws Exception {
        final String email = "oidc-existing-" + System.nanoTime() + "@example.org";
        final Account local = new Account();
        local.setEmail(email);
        local.setFirstname("Jane");
        local.setLastname("Doe");
        local.setPassword("LocalPassword123");
        local.setAuthenticationType(AuthenticationType.DATABASE);
        authenticate(token(email, "sub-existing"));
        userService.createUser(local, false, false);

        final MockHttpServletResponse response = login(email, "sub-existing");

        final Account pending = userService.getUserBy(email);
        assertEquals(AuthenticationType.DATABASE, pending.getAuthenticationType(),
                "linking requires an explicit confirmation");
        assertNotNull(pending.getSyncCode());
        assertTrue(response.getRedirectedUrl().contains("syncCode="));

        // The frontend confirms the link with the JWT issued by the success handler.
        final UserDetails principal = userDetailsService.loadUserByUsername(email);
        final var jwtAuthentication = new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        jwtAuthentication.setDetails(new Object());
        final var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(jwtAuthentication);
        SecurityContextHolder.setContext(context);

        final Account linked = userService.confirmAccountSync(email, pending.getSyncCode(), "oidc");

        assertEquals(AuthenticationType.OIDC, linked.getAuthenticationType());
        assertNull(linked.getSyncCode());
    }

    @Test
    @DisplayName("A local account never activated becomes the provider's account at sign-in, without its password")
    void neverActivatedLocalAccountBecomesProviderAccount() throws Exception {
        // Someone may have registered an email they do not own, with a password of their choosing.
        final String email = "oidc-inactive-" + System.nanoTime() + "@example.org";
        createInactiveLocalAccount(email);

        final MockHttpServletResponse response = login(email, "sub-inactive");

        final Account account = userService.getUserBy(email);
        assertTrue(account.isActive(), "the provider verified the email, as the activation link would have");
        assertEquals(AuthenticationType.OIDC, account.getAuthenticationType());
        // Password sign-in refuses an account of a provider before it reads the password; and the
        // password is gone anyway (an empty one is stored hashed, as on a confirmed link).
        assertFalse(passwordEncoder.matches("LocalPassword123", account.getPassword()),
                "the password chosen at registration must not work");
        assertTrue(account.getOauthSync());
        assertNull(account.getSyncCode(), "nothing is left to confirm");
        assertTrue(response.getRedirectedUrl().contains("oauthSync=true"),
                "the frontend signs in directly: " + response.getRedirectedUrl());
        assertFalse(response.getRedirectedUrl().contains("syncCode="));
        assertTrue(userDetailsService.loadUserByUsername(email).isEnabled(),
                "the session issued for it must be accepted");
    }

    @Test
    @DisplayName("With the verified-email requirement off, an unverified email does not activate a local account")
    void unverifiedEmailDoesNotActivateLocalAccount() throws Exception {
        final String email = "oidc-inactive-unverified-" + System.nanoTime() + "@example.org";
        createInactiveLocalAccount(email);
        ReflectionTestUtils.setField(successHandler, "requireVerifiedEmail", false);
        try {
            login(Map.of("sub", "sub-unverified", "email", email, "email_verified", false,
                    "iss", "https://sso.example.com"));
        } finally {
            ReflectionTestUtils.setField(successHandler, "requireVerifiedEmail", true);
        }

        final Account account = userService.getUserBy(email);
        assertFalse(account.isActive());
        assertEquals(AuthenticationType.DATABASE, account.getAuthenticationType());
        assertFalse(account.getPassword().isEmpty(), "the account keeps its password");
    }

    @Test
    @DisplayName("An email that differs only in case links to the existing account instead of creating a second one")
    void mixedCaseEmailMatchesExistingAccount() throws Exception {
        final String email = "oidc-case-" + System.nanoTime() + "@example.org";
        createLocalAccount(email);
        final String providerEmail = email.toUpperCase(Locale.ROOT);

        final MockHttpServletResponse response = login(providerEmail, "sub-case");

        assertNull(userService.getUserBy(providerEmail), "no second account must be created for the same mailbox");
        final Account pending = userService.getUserBy(email);
        assertNotNull(pending.getSyncCode(), "the existing account must be offered for linking");
        assertTrue(response.getRedirectedUrl().contains("email=" + URLEncoder.encode(email, StandardCharsets.UTF_8)),
                "the session must belong to the existing account: " + response.getRedirectedUrl());
    }

    @Test
    @DisplayName("An email matching several accounts ignoring case is refused")
    void ambiguousEmailIsRejected() throws Exception {
        final String suffix = System.nanoTime() + "@example.org";
        createLocalAccount("oidc-dup-" + suffix);
        createLocalAccount("OIDC-DUP-" + suffix);

        final MockHttpServletResponse response = login("Oidc-Dup-" + suffix, "sub-dup");

        assertTrue(response.getRedirectedUrl().contains("error=oauth_failed"),
                "unexpected redirect: " + response.getRedirectedUrl());
        assertNull(userService.getUserBy("Oidc-Dup-" + suffix), "no account must be created");
    }

    @Test
    @DisplayName("A provider that releases no email claim is refused with a clear error")
    void missingEmailClaimIsRejected() throws Exception {
        final OAuth2AuthenticationToken authentication = token(Map.of("sub", "sub-no-email",
                "iss", "https://sso.example.com"));
        authenticate(authentication);

        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login/oauth2/code/oidc");
        final MockHttpServletResponse response = new MockHttpServletResponse();
        successHandler.onAuthenticationSuccess(request, response, authentication);

        assertTrue(response.getRedirectedUrl().contains("/c/login?error=oauth_failed"),
                "unexpected redirect: " + response.getRedirectedUrl());
    }

    @Test
    @DisplayName("An unverified email cannot sign in to an existing local account (account takeover)")
    void unverifiedEmailCannotTakeOverLocalAccount() throws Exception {
        final String email = "oidc-victim-" + System.nanoTime() + "@example.org";
        createLocalAccount(email);

        final MockHttpServletResponse response = login(Map.of("sub", "sub-attacker", "email", email,
                "email_verified", false, "iss", "https://sso.example.com"));

        assertTrue(response.getRedirectedUrl().contains("/c/login?error=oauth_failed"),
                "unexpected redirect: " + response.getRedirectedUrl());
        assertFalse(response.getRedirectedUrl().contains("jwtToken="), "no session may be issued");
        final Account victim = userService.getUserBy(email);
        assertNull(victim.getSyncCode(), "the victim's account must not be offered for linking");
        assertEquals(AuthenticationType.DATABASE, victim.getAuthenticationType());
    }

    @Test
    @DisplayName("A provider that omits email_verified is treated as unverified")
    void missingEmailVerifiedClaimIsRejected() throws Exception {
        final String email = "oidc-noclaim-" + System.nanoTime() + "@example.org";

        final MockHttpServletResponse response = login(Map.of("sub", "sub-noclaim", "email", email,
                "iss", "https://sso.example.com"));

        assertTrue(response.getRedirectedUrl().contains("/c/login?error=oauth_failed"),
                "unexpected redirect: " + response.getRedirectedUrl());
        assertNull(userService.getUserBy(email), "no account must be provisioned");
    }

    @Test
    @DisplayName("email_verified sent as the string \"true\" is accepted")
    void stringEmailVerifiedClaimIsAccepted() throws Exception {
        final String email = "oidc-string-" + System.nanoTime() + "@example.org";

        final MockHttpServletResponse response = login(Map.of("sub", "sub-string", "email", email, "given_name", "Jane", "family_name", "Doe",
                "email_verified", "true", "iss", "https://sso.example.com"));

        assertTrue(response.getRedirectedUrl().contains("/c/oauth-callback"),
                "unexpected redirect: " + response.getRedirectedUrl());
        assertNotNull(userService.getUserBy(email));
    }

    @Test
    @DisplayName("Operators can opt out of the verified-email requirement")
    void verifiedEmailRequirementCanBeDisabled() throws Exception {
        final String email = "oidc-optout-" + System.nanoTime() + "@example.org";
        ReflectionTestUtils.setField(successHandler, "requireVerifiedEmail", false);
        try {
            final MockHttpServletResponse response = login(Map.of("sub", "sub-optout", "email", email, "given_name", "Jane", "family_name", "Doe",
                    "iss", "https://sso.example.com"));

            assertTrue(response.getRedirectedUrl().contains("/c/oauth-callback"),
                    "unexpected redirect: " + response.getRedirectedUrl());
        } finally {
            ReflectionTestUtils.setField(successHandler, "requireVerifiedEmail", true);
        }
    }

    private void createLocalAccount(String email) throws Exception {
        final Account local = new Account();
        local.setEmail(email);
        local.setFirstname("Jane");
        local.setLastname("Doe");
        local.setPassword("LocalPassword123");
        local.setAuthenticationType(AuthenticationType.DATABASE);
        authenticate(token(email, "sub-local"));
        userService.createUser(local, false, false);
    }

    private void createInactiveLocalAccount(String email) throws Exception {
        createLocalAccount(email);
        final Account account = userService.getUserBy(email);
        account.setActivationDate(null);
        userService.updateUser(account);
    }

    private MockHttpServletResponse login(String email, String subject) throws Exception {
        final OAuth2AuthenticationToken authentication = token(email, subject);
        // Spring Security stores the authentication in the SecurityContext before it
        // invokes the success handler (AbstractAuthenticationProcessingFilter).
        authenticate(authentication);

        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login/oauth2/code/oidc");
        final MockHttpServletResponse response = new MockHttpServletResponse();
        successHandler.onAuthenticationSuccess(request, response, authentication);
        return response;
    }

    private static void authenticate(OAuth2AuthenticationToken authentication) {
        final var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
    }

    private static OAuth2AuthenticationToken token(String email, String subject) {
        return token(Map.of("sub", subject, "email", email, "email_verified", true,
                "given_name", "Jane", "family_name", "Doe", "iss", "https://sso.example.com"));
    }

    private MockHttpServletResponse login(Map<String, Object> claims) throws Exception {
        final OAuth2AuthenticationToken authentication = token(claims);
        authenticate(authentication);

        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login/oauth2/code/oidc");
        final MockHttpServletResponse response = new MockHttpServletResponse();
        successHandler.onAuthenticationSuccess(request, response, authentication);
        return response;
    }

    private static OAuth2AuthenticationToken token(Map<String, Object> claims) {
        final OidcIdToken idToken = new OidcIdToken("id-token", Instant.now(), Instant.now().plusSeconds(300), claims);
        final var authorities = List.of(new SimpleGrantedAuthority("OIDC_USER"));
        final DefaultOidcUser user = new DefaultOidcUser(authorities, idToken, "sub");
        return new OAuth2AuthenticationToken(user, authorities, "oidc");
    }
}
