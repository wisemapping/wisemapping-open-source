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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wisemapping.config.AppConfig;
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

import java.util.Objects;

import static com.wisemapping.test.rest.RestHelper.createHeaders;
import static com.wisemapping.test.rest.RestHelper.createTestUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * That a map is public shows it as it is now to everybody: not the email of its creator, nor its history, which
 * has what it was before being published. Those stay for the people the map is shared with.
 */
@SpringBootTest(classes = {AppConfig.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RestPublicMapPrivacyTest {
    private static final String PASSWORD = "testPassword123";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private TestRestTemplate anonymous;
    private RestUser owner;
    private TestRestTemplate asOwner;
    private TestRestTemplate stranger;
    private TestRestTemplate viewer;
    private String map;

    @BeforeEach
    void setUp() {
        anonymous = new TestRestTemplate("http://localhost:" + port + "/");
        owner = createTestUser(anonymous, PASSWORD);
        asOwner = anonymous.withBasicAuth(owner.getEmail(), PASSWORD);
        stranger = anonymous.withBasicAuth(createTestUser(anonymous, PASSWORD).getEmail(), PASSWORD);
        final RestUser viewerUser = createTestUser(anonymous, PASSWORD);
        viewer = anonymous.withBasicAuth(viewerUser.getEmail(), PASSWORD);

        map = addMap();
        share(viewerUser.getEmail());
        // Not through the API: the spam check does not publish a map with a single topic.
        assertEquals(1, jdbc.update("update mindmap set public = true where map_hash = ?", map));
    }

    @Test
    void theEmailOfTheCreatorIsOnlyForThoseTheMapIsSharedWith() throws Exception {
        for (final TestRestTemplate template : new TestRestTemplate[]{anonymous, stranger}) {
            final JsonNode metadata = get(template, "/api/restful/maps/" + map + "/metadata", HttpStatus.OK);
            assertTrue(metadata.path("createdBy").isNull() || metadata.path("createdBy").isMissingNode(),
                    metadata.toString());
            assertFalse(metadata.path("creatorFullName").asText().isBlank(), "The name is still shown");
        }
        final JsonNode asStranger = get(stranger, "/api/restful/maps/" + map, HttpStatus.OK);
        assertFalse(asStranger.toString().contains(owner.getEmail()), asStranger.toString());

        assertEquals(owner.getEmail(),
                get(viewer, "/api/restful/maps/" + map + "/metadata", HttpStatus.OK).path("createdBy").asText());
        assertEquals(owner.getEmail(), get(viewer, "/api/restful/maps/" + map, HttpStatus.OK).path("creator").asText());
    }

    @Test
    void theHistoryIsOnlyForThoseTheMapIsSharedWith() throws Exception {
        assertEquals(HttpStatus.FORBIDDEN, status(stranger, "/api/restful/maps/" + map + "/history/"));
        assertEquals(HttpStatus.FORBIDDEN, status(stranger, "/api/restful/maps/" + map + "/1/document/xml"));
        assertEquals(HttpStatus.UNAUTHORIZED, status(anonymous, "/api/restful/maps/" + map + "/history/"));

        assertEquals(HttpStatus.OK, status(viewer, "/api/restful/maps/" + map + "/history/"));
        assertEquals(HttpStatus.OK, status(asOwner, "/api/restful/maps/" + map + "/history/"));
    }

    @NotNull
    private JsonNode get(@NotNull TestRestTemplate template, @NotNull String url, @NotNull HttpStatus expected)
            throws Exception {
        final ResponseEntity<String> response = template.exchange(url, HttpMethod.GET,
                new HttpEntity<>(createHeaders(MediaType.APPLICATION_JSON)), String.class);
        assertEquals(expected, response.getStatusCode(), response.toString());
        return objectMapper.readTree(response.getBody());
    }

    @NotNull
    private HttpStatus status(@NotNull TestRestTemplate template, @NotNull String url) {
        // Any type: the history of a version answers XML.
        final HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(MediaType.ALL));
        final ResponseEntity<String> response = template.exchange(url, HttpMethod.GET, new HttpEntity<>(headers),
                String.class);
        return HttpStatus.valueOf(response.getStatusCode().value());
    }

    @NotNull
    private String addMap() {
        final HttpHeaders headers = createHeaders(MediaType.APPLICATION_XML);
        final ResponseEntity<String> response = asOwner.exchange("/api/restful/maps?title={title}", HttpMethod.POST,
                new HttpEntity<>(headers), String.class, "Public " + System.nanoTime());
        assertEquals(HttpStatus.CREATED, response.getStatusCode(), response.toString());
        return Objects.requireNonNull(response.getHeaders().getFirst("ResourceId"));
    }

    private void share(@NotNull String email) {
        final RestCollaboration collaboration = new RestCollaboration();
        collaboration.setEmail(email);
        collaboration.setRole("viewer");
        final RestCollaborationList collaborations = new RestCollaborationList();
        collaborations.setMessage("");
        collaborations.addCollaboration(collaboration);
        final ResponseEntity<String> response = asOwner.exchange("/api/restful/maps/" + map + "/collabs/",
                HttpMethod.PUT, new HttpEntity<>(collaborations, createHeaders(MediaType.APPLICATION_JSON)),
                String.class);
        assertTrue(response.getStatusCode().is2xxSuccessful(), response.toString());
    }
}
