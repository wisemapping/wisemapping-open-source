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

package com.wisemapping.test.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wisemapping.config.AppConfig;
import com.wisemapping.dao.UserManager;
import com.wisemapping.model.Account;
import com.wisemapping.model.AuthenticationType;
import com.wisemapping.rest.model.RestJwtUser;
import com.wisemapping.rest.model.RestUser;
import com.wisemapping.security.JwtTokenUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Calendar;

import static com.wisemapping.test.rest.RestHelper.BASE_REST_URL;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression coverage for the case-variant email takeover. Login used to issue the token for the
 * lowercased typed email instead of the account whose password was checked, so whoever owned
 * "VICTIM@example.org" received a token for "victim@example.org".
 */
@SpringBootTest(
        classes = {AppConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Case-variant email takeover")
class RestEmailCaseTakeoverTest {

    private static final String ADMIN_USER = "admin@wisemapping.org";
    private static final String ADMIN_PASSWORD = "testAdmin123";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenUtil jwtTokenUtil;

    @Autowired
    private UserManager userManager;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TestRestTemplate restTemplate;

    @BeforeEach
    void setUp() {
        this.restTemplate = new TestRestTemplate("http://localhost:" + port + "/");
    }

    @Test
    @DisplayName("Login issues the token for the authenticated account, not the lowercased typed email")
    void tokenNamesTheAuthenticatedAccount() throws Exception {
        // Case-variant pairs can already exist: they were accepted before registration started
        // rejecting them, and the email unique constraint is case-sensitive on PostgreSQL/HSQLDB.
        final String victimEmail = "case-victim-" + System.nanoTime() + "@example.org";
        final String attackerEmail = victimEmail.toUpperCase();
        persistActiveAccount(victimEmail, "victim-password-1");
        persistActiveAccount(attackerEmail, "attacker-password-1");

        final ResponseEntity<String> response = authenticate(attackerEmail, "attacker-password-1");

        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isTrue();
        assertThat(jwtTokenUtil.extractFromJwtToken(response.getBody()))
                .isEqualTo(attackerEmail)
                .isNotEqualTo(victimEmail);
    }

    @Test
    @DisplayName("A mixed-case account receives a token naming its stored email")
    void mixedCaseAccountGetsUsableToken() throws Exception {
        final String email = "Mixed-Case-" + System.nanoTime() + "@Example.org";
        persistActiveAccount(email, "mixed-password-1");

        final ResponseEntity<String> response = authenticate(email, "mixed-password-1");

        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isTrue();
        assertThat(jwtTokenUtil.extractFromJwtToken(response.getBody())).isEqualTo(email);
    }

    @Test
    @DisplayName("Registration rejects an email that differs from an existing account only in case")
    void registrationRejectsCaseVariant() {
        final String email = "case-register-" + System.nanoTime() + "@example.org";
        assertThat(register(email).getStatusCode().is2xxSuccessful()).isTrue();

        final ResponseEntity<String> variant = register(email.toUpperCase());

        assertThat(variant.getStatusCode().is4xxClientError()).as(variant.getBody()).isTrue();
    }

    @Test
    @DisplayName("Registration rejects a case variant of the admin email")
    void registrationRejectsAdminCaseVariant() {
        final ResponseEntity<String> variant = register("ADMIN@wisemapping.org");

        assertThat(variant.getStatusCode().is4xxClientError()).as(variant.getBody()).isTrue();
    }

    @Test
    @DisplayName("Admin user creation rejects an email that differs from an existing account only in case")
    void adminCreateRejectsCaseVariant() {
        final String email = "case-admin-" + System.nanoTime() + "@example.org";
        RestHelper.createUserViaApi(restTemplate, email, "Case", "Admin", "admin-created-1");

        final RestUser variant = new RestUser();
        variant.setEmail(email.toUpperCase());
        variant.setFirstname("Case");
        variant.setLastname("Variant");
        variant.setPassword("admin-created-2");
        final ResponseEntity<String> response = restTemplate.withBasicAuth(ADMIN_USER, ADMIN_PASSWORD)
                .postForEntity(BASE_REST_URL + "/admin/users", new HttpEntity<>(variant, jsonHeaders()), String.class);

        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isFalse();
    }

    private void persistActiveAccount(@NotNull String email, @NotNull String password) {
        final Account account = new Account();
        account.setEmail(email);
        account.setFirstname("Case");
        account.setLastname("Test");
        account.setPassword(password);
        account.setAuthenticationType(AuthenticationType.DATABASE);
        account.setCreationDate(Calendar.getInstance());
        account.setActivationDate(Calendar.getInstance());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> userManager.createUser(account));
    }

    @NotNull
    private ResponseEntity<String> authenticate(@NotNull String email, @NotNull String password) throws Exception {
        final String body = objectMapper.writeValueAsString(new RestJwtUser(email, password));
        return restTemplate.exchange(BASE_REST_URL + "/authenticate", HttpMethod.POST,
                new HttpEntity<>(body, jsonHeaders()), String.class);
    }

    @NotNull
    private ResponseEntity<String> register(@NotNull String email) {
        final String json = """
                {"email":"%s","password":"register-password-1","firstname":"Case","lastname":"Register","acceptedTerms":true}
                """.formatted(email);
        return restTemplate.exchange(BASE_REST_URL + "/users", HttpMethod.POST,
                new HttpEntity<>(json, jsonHeaders()), String.class);
    }

    @NotNull
    private static HttpHeaders jsonHeaders() {
        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }
}
