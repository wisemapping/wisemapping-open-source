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

import com.wisemapping.config.AppConfig;
import com.wisemapping.dao.UserManager;
import com.wisemapping.rest.model.RestCollaboration;
import com.wisemapping.rest.model.RestCollaborationList;
import com.wisemapping.rest.model.RestUser;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;

import static com.wisemapping.test.rest.RestHelper.createHeaders;
import static com.wisemapping.test.rest.RestHelper.createTestUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/** A person deletes their own account, with all that an account in use has. */
@SpringBootTest(
        classes = {AppConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class RestAccountDeletionTest {
    private static final String PASSWORD = "testPassword123";

    private TestRestTemplate restTemplate;
    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @MockitoSpyBean
    private UserManager userManager;

    private RestUser user;
    private TestRestTemplate asUser;
    private RestUser other;
    private TestRestTemplate asOther;

    @BeforeEach
    void createUsers() {
        restTemplate = new TestRestTemplate("http://localhost:" + port + "/");
        user = createTestUser(restTemplate, PASSWORD);
        asUser = restTemplate.withBasicAuth(user.getEmail(), PASSWORD);
        other = createTestUser(restTemplate, PASSWORD);
        asOther = restTemplate.withBasicAuth(other.getEmail(), PASSWORD);
    }

    @Test
    void withMaps() {
        IntStream.range(0, 3).forEach(i -> addMap(asUser, "Map " + i));

        assertDeleted(delete(asUser));
    }

    @Test
    void withLabelsOnMaps() {
        final String map = addMap(asUser, "Labeled");
        final String label = addLabel(asUser, "Label");
        addLabel(asUser, "Unused");
        final ResponseEntity<String> added = asUser.exchange("/api/restful/maps/" + map + "/labels", HttpMethod.POST,
                new HttpEntity<>(label, createHeaders(MediaType.APPLICATION_JSON)), String.class);
        assertTrue(added.getStatusCode().is2xxSuccessful(), added.toString());

        assertDeleted(delete(asUser));
    }

    @Test
    void withOwnMapSharedWithSomebody() {
        share(asUser, addMap(asUser, "Mine"), other.getEmail());

        assertDeleted(delete(asUser));
        assertEquals(HttpStatus.OK, account(asOther).getStatusCode());
    }

    @Test
    void withMapOfSomebodyElseEdited() {
        final String map = addMap(asOther, "Theirs");
        share(asOther, map, user.getEmail());
        describe(asUser, map);

        assertDeleted(delete(asUser));
        assertEquals(HttpStatus.OK, asOther.getForEntity("/api/restful/maps/" + map, String.class).getStatusCode());
    }

    @Test
    void withALabelOnAMapOfSomebodyElse() {
        final String map = addMap(asOther, "Theirs, labeled");
        share(asOther, map, user.getEmail());
        final ResponseEntity<String> added = asUser.exchange("/api/restful/maps/" + map + "/labels", HttpMethod.POST,
                new HttpEntity<>(addLabel(asUser, "Label"), createHeaders(MediaType.APPLICATION_JSON)), String.class);
        assertTrue(added.getStatusCode().is2xxSuccessful(), added.toString());

        assertDeleted(delete(asUser));
        assertEquals(HttpStatus.OK, asOther.getForEntity("/api/restful/maps/" + map, String.class).getStatusCode());
    }

    @Test
    void withAllAndSignedInAsTheAppDoes() {
        addMap(asUser, "Mine");
        final String shared = addMap(asUser, "Mine, shared");
        share(asUser, shared, other.getEmail());
        describe(asOther, shared);
        final String theirs = addMap(asOther, "Theirs");
        share(asOther, theirs, user.getEmail());
        describe(asUser, theirs);
        addLabel(asUser, "Label");

        assertDeleted(deleteAsTheAppDoes(signIn()));
    }

    @Test
    void withALabelInsideAnother() {
        final String parent = addLabel(asUser, "Parent");
        final String child = addLabel(asUser, "Child");
        jdbcTemplate.update("UPDATE mindmap_label SET parent_label_id = ? WHERE id = ?",
                Integer.valueOf(parent), Integer.valueOf(child));

        assertDeleted(delete(asUser));
    }

    @Test
    void asViewerOfAMap() {
        final String map = addMap(asOther, "Theirs, to view");
        share(asOther, map, user.getEmail(), "viewer");

        assertDeleted(delete(asUser));
        assertEquals(HttpStatus.OK, asOther.getForEntity("/api/restful/maps/" + map, String.class).getStatusCode());
    }

    @Test
    void byTheAdministrator() {
        addMap(asUser, "Mine");
        addLabel(asUser, "Label");

        assertDeleted(restTemplate.withBasicAuth("admin@wisemapping.org", "testAdmin123").exchange(
                "/api/restful/admin/users/" + accountId(), HttpMethod.DELETE, null, String.class));
    }

    /** All or nothing: the maps are not lost when the account can not be deleted. */
    @Test
    void aFailureLeavesTheMaps() {
        final String map = addMap(asUser, "Mine");
        doThrow(new IllegalStateException("The database refuses it")).when(userManager).removeUser(any());

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, delete(asUser).getStatusCode());
        assertEquals(HttpStatus.OK, asUser.getForEntity("/api/restful/maps/" + map, String.class).getStatusCode());
    }

    /** A double click, or a second try while the first one is slow. */
    @Test
    void twiceAtOnce() {
        for (int round = 0; round < 10; round++) {
            createUsers();
            IntStream.range(0, 3).forEach(i -> addMap(asUser, "Map " + i));
            addLabel(asUser, "Label");

            final CountDownLatch start = new CountDownLatch(1);
            final String token = signIn();
            final List<CompletableFuture<ResponseEntity<String>>> requests = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                requests.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    return deleteAsTheAppDoes(token);
                }));
            }
            start.countDown();

            for (final CompletableFuture<ResponseEntity<String>> request : requests) {
                final ResponseEntity<String> response = request.join();
                // The one that comes second may find that the account of its session is gone.
                assertTrue(response.getStatusCode() == HttpStatus.NO_CONTENT
                        || response.getStatusCode() == HttpStatus.UNAUTHORIZED, response.toString());
            }
            assertEquals(HttpStatus.UNAUTHORIZED, account(asUser).getStatusCode());
        }
    }

    private void assertDeleted(@NotNull ResponseEntity<String> response) {
        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode(), response.toString());
        assertEquals(HttpStatus.UNAUTHORIZED, account(asUser).getStatusCode());
    }

    /** The token of a session, as the app keeps it. A password would record a sign-in with every request. */
    @NotNull
    private String signIn() {
        final ResponseEntity<String> login = restTemplate.postForEntity("/api/restful/authenticate",
                new HttpEntity<>(Map.of("email", user.getEmail(), "password", PASSWORD),
                        createHeaders(MediaType.APPLICATION_JSON)), String.class);
        assertEquals(HttpStatus.OK, login.getStatusCode(), login.toString());
        return Objects.requireNonNull(login.getBody());
    }

    @NotNull
    private ResponseEntity<String> deleteAsTheAppDoes(@NotNull String token) {
        final HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.TEXT_PLAIN);
        return restTemplate.exchange("/api/restful/account", HttpMethod.DELETE, new HttpEntity<>(headers), String.class);
    }

    private int accountId() {
        return Objects.requireNonNull(jdbcTemplate.queryForObject("SELECT id FROM collaborator WHERE email = ?",
                Integer.class, user.getEmail()));
    }

    @NotNull
    private static ResponseEntity<String> delete(@NotNull TestRestTemplate template) {
        return template.exchange("/api/restful/account", HttpMethod.DELETE, null, String.class);
    }

    @NotNull
    private static ResponseEntity<String> account(@NotNull TestRestTemplate template) {
        return template.getForEntity("/api/restful/account", String.class);
    }

    @NotNull
    private static String addMap(@NotNull TestRestTemplate template, @NotNull String title) {
        final HttpHeaders headers = createHeaders(MediaType.APPLICATION_XML);
        final ResponseEntity<String> response = template.exchange("/api/restful/maps?title={title}", HttpMethod.POST,
                new HttpEntity<>(headers), String.class, title);
        assertEquals(HttpStatus.CREATED, response.getStatusCode(), response.toString());
        return Objects.requireNonNull(response.getHeaders().getFirst("ResourceId"));
    }

    @NotNull
    private static String addLabel(@NotNull TestRestTemplate template, @NotNull String title) {
        final ResponseEntity<String> response = template.postForEntity("/api/restful/labels",
                new HttpEntity<>(Map.of("title", title, "color", "#ff0000"), createHeaders(MediaType.APPLICATION_JSON)),
                String.class);
        assertEquals(HttpStatus.CREATED, response.getStatusCode(), response.toString());
        return Objects.requireNonNull(response.getHeaders().getFirst("ResourceId"));
    }

    private static void share(@NotNull TestRestTemplate owner, @NotNull String map, @NotNull String email) {
        share(owner, map, email, "editor");
    }

    private static void share(@NotNull TestRestTemplate owner, @NotNull String map, @NotNull String email,
                              @NotNull String role) {
        final RestCollaboration collaboration = new RestCollaboration();
        collaboration.setEmail(email);
        collaboration.setRole(role);
        final RestCollaborationList collaborations = new RestCollaborationList();
        collaborations.setMessage("");
        collaborations.addCollaboration(collaboration);
        final ResponseEntity<String> response = owner.exchange("/api/restful/maps/" + map + "/collabs/",
                HttpMethod.PUT, new HttpEntity<>(collaborations, createHeaders(MediaType.APPLICATION_JSON)), String.class);
        assertTrue(response.getStatusCode().is2xxSuccessful(), response.toString());
    }

    private static void describe(@NotNull TestRestTemplate template, @NotNull String map) {
        final HttpHeaders headers = createHeaders(MediaType.APPLICATION_JSON);
        headers.setContentType(MediaType.TEXT_PLAIN);
        final ResponseEntity<String> response = template.exchange("/api/restful/maps/" + map + "/description",
                HttpMethod.PUT, new HttpEntity<>("Changed", headers), String.class);
        assertTrue(response.getStatusCode().is2xxSuccessful(), response.toString());
    }
}
