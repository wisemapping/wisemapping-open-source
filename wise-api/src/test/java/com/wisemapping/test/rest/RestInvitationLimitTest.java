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
import com.wisemapping.rest.model.RestCollaboration;
import com.wisemapping.rest.model.RestCollaborationList;
import com.wisemapping.rest.model.RestUser;
import com.wisemapping.service.MailerService;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Objects;

import static com.wisemapping.test.rest.RestHelper.createHeaders;
import static com.wisemapping.test.rest.RestHelper.createTestUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Each account sends a limited number of invitation emails: one per new collaborator and per change of role. */
@SpringBootTest(classes = {AppConfig.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "resilience4j.ratelimiter.instances.collaborationInviteLimiter.limitForPeriod=3",
                "resilience4j.ratelimiter.instances.collaborationInviteLimiter.limitRefreshPeriod=1h"
        })
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RestInvitationLimitTest {
    private static final String PASSWORD = "testPassword123";

    @LocalServerPort
    private int port;

    @MockitoBean
    private MailerService mailerService;

    private TestRestTemplate owner;
    private String map;

    @BeforeEach
    void setUp() {
        final TestRestTemplate rest = new TestRestTemplate("http://localhost:" + port + "/");
        final RestUser user = createTestUser(rest, PASSWORD);
        owner = rest.withBasicAuth(user.getEmail(), PASSWORD);
        map = addMap(owner);
    }

    @Test
    void aRequestOverTheLimitIsRefusedWhole() {
        assertEquals(HttpStatus.NO_CONTENT, share(HttpMethod.PUT, "editor", "ana@example.com", "bruno@example.com"));
        // A change of role sends an email too.
        assertEquals(HttpStatus.NO_CONTENT, share(HttpMethod.PUT, "viewer", "ana@example.com"));
        // Nothing changes: no email.
        assertEquals(HttpStatus.NO_CONTENT, share(HttpMethod.PUT, "viewer", "ana@example.com"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, share(HttpMethod.POST, "editor", "carla@example.com"));
        assertFalse(collaborators().contains("carla@example.com"), "A refused request changes nothing");
        verify(mailerService, times(3)).sendEmail(any(), anyString(), anyString(), any(),
                eq("newCollaboration.vm"));
    }

    @Test
    void eachAccountHasItsOwnLimit() {
        assertEquals(HttpStatus.NO_CONTENT,
                share(HttpMethod.PUT, "editor", "a@example.com", "b@example.com", "c@example.com"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, share(HttpMethod.PUT, "editor", "d@example.com"));

        setUp();
        assertEquals(HttpStatus.NO_CONTENT, share(HttpMethod.PUT, "editor", "d@example.com"));
    }

    @NotNull
    private HttpStatus share(@NotNull HttpMethod method, @NotNull String role, @NotNull String... emails) {
        final RestCollaborationList collaborations = new RestCollaborationList();
        collaborations.setMessage("");
        for (final String email : emails) {
            final RestCollaboration collaboration = new RestCollaboration();
            collaboration.setEmail(email);
            collaboration.setRole(role);
            collaborations.addCollaboration(collaboration);
        }
        final ResponseEntity<String> response = owner.exchange("/api/restful/maps/" + map + "/collabs/", method,
                new HttpEntity<>(collaborations, createHeaders(MediaType.APPLICATION_JSON)), String.class);
        return HttpStatus.valueOf(response.getStatusCode().value());
    }

    @NotNull
    private String collaborators() {
        final ResponseEntity<String> response = owner.exchange("/api/restful/maps/" + map + "/collabs",
                HttpMethod.GET, new HttpEntity<>(createHeaders(MediaType.APPLICATION_JSON)), String.class);
        assertEquals(HttpStatus.OK, response.getStatusCode(), response.toString());
        return Objects.requireNonNull(response.getBody());
    }

    @NotNull
    private static String addMap(@NotNull TestRestTemplate template) {
        final HttpHeaders headers = createHeaders(MediaType.APPLICATION_XML);
        final ResponseEntity<String> response = template.exchange("/api/restful/maps?title={title}", HttpMethod.POST,
                new HttpEntity<>(headers), String.class, "Shared " + System.nanoTime());
        assertEquals(HttpStatus.CREATED, response.getStatusCode(), response.toString());
        return Objects.requireNonNull(response.getHeaders().getFirst("ResourceId"));
    }
}
