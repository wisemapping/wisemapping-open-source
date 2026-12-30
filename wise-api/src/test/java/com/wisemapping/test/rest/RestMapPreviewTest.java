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

import java.util.List;
import java.util.Objects;

import static com.wisemapping.test.rest.RestHelper.createHeaders;
import static com.wisemapping.test.rest.RestHelper.createTestUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The preview of a map: for whoever may read the map, with only what is drawn. */
@SpringBootTest(classes = {AppConfig.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RestMapPreviewTest {
    private static final String PASSWORD = "previewPassword123";
    private static final String TOPICS = "<topic id=\"2\" text=\"Main\" position=\"200,0\" order=\"0\"/>";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    private TestRestTemplate anonymous;
    private TestRestTemplate owner;
    private TestRestTemplate stranger;

    @BeforeEach
    void setUp() {
        anonymous = new TestRestTemplate("http://localhost:" + port + "/");
        owner = anonymous.withBasicAuth(createTestUser(anonymous, PASSWORD).getEmail(), PASSWORD);
        stranger = anonymous.withBasicAuth(createTestUser(anonymous, PASSWORD).getEmail(), PASSWORD);
    }

    @Test
    void theOwnerGetsOnlyWhatIsDrawn() {
        final String map = addMap("<note><![CDATA[a private note]]></note>" + TOPICS);

        final ResponseEntity<String> response = get(owner, map, "preview");
        assertEquals(HttpStatus.OK, response.getStatusCode(), response.toString());
        assertTrue(response.getBody().contains("text=\"Main\""), response.getBody());
        assertFalse(response.getBody().contains("private note"), response.getBody());
        assertTrue(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION).startsWith("attachment"));
        assertTrue(get(owner, map, "xml").getBody().contains("private note"), "The map is still whole");
    }

    @Test
    void aPrivateMapHasNoPreviewForOthers() {
        final String map = addMap(TOPICS);
        for (final TestRestTemplate template : new TestRestTemplate[]{anonymous, stranger}) {
            final ResponseEntity<String> response = get(template, map, "preview");
            assertTrue(response.getStatusCode().is4xxClientError(), response.toString());
            assertEquals(get(template, map, "xml").getStatusCode(), response.getStatusCode());
        }
    }

    @Test
    void aPublicMapHasItForEverybody() {
        final String map = addMap(TOPICS);
        // Not through the API: the spam check does not publish a map this small.
        assertEquals(1, jdbc.update("update mindmap set public = true where map_hash = ?", map));
        for (final TestRestTemplate template : new TestRestTemplate[]{anonymous, stranger}) {
            assertEquals(HttpStatus.OK, get(template, map, "preview").getStatusCode());
        }
    }

    @Test
    void aMapThatIsTooBigHasNone() {
        final StringBuilder topics = new StringBuilder();
        for (int id = 2; id < 300; id++) {
            topics.append("<topic id=\"").append(id).append("\" text=\"t\" position=\"200,0\" order=\"").append(id)
                    .append("\"/>");
        }
        assertEquals(HttpStatus.NO_CONTENT, get(owner, addMap(topics.toString()), "preview").getStatusCode());
    }

    @NotNull
    private static ResponseEntity<String> get(@NotNull TestRestTemplate template, @NotNull String map,
            @NotNull String document) {
        final HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_XML));
        return template.exchange("/api/restful/maps/" + map + "/document/" + document, HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
    }

    @NotNull
    private String addMap(@NotNull String content) {
        final String xml = "<map name=\"m\" version=\"tango\"><topic central=\"true\" id=\"1\" text=\"Central\">" + content
                + "</topic></map>";
        final ResponseEntity<String> response = owner.exchange("/api/restful/maps?title={title}", HttpMethod.POST,
                new HttpEntity<>(xml, createHeaders(MediaType.APPLICATION_XML)), String.class,
                "Preview " + System.nanoTime());
        assertEquals(HttpStatus.CREATED, response.getStatusCode(), response.toString());
        return Objects.requireNonNull(response.getHeaders().getFirst("ResourceId"));
    }
}
