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
import com.wisemapping.rest.model.RestUser;
import com.wisemapping.service.MindmapService;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;

import static com.wisemapping.test.rest.RestHelper.createHeaders;
import static com.wisemapping.test.rest.RestHelper.createTestUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Maps are known by their hash: the id they have in the database is neither shown nor accepted. */
@SpringBootTest(classes = {AppConfig.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RestMapHashTest {
    private static final String PASSWORD = "testPassword123";
    private static final String MAPS = "/api/restful/maps/";

    @LocalServerPort
    private int port;

    @Autowired
    @Qualifier("mindmapService")
    private MindmapService mindmapService;

    @Autowired
    private DataSource dataSource;

    private TestRestTemplate anonymous;
    private TestRestTemplate owner;
    private String hash;
    private int id;

    @BeforeEach
    void createMap() {
        anonymous = new TestRestTemplate("http://localhost:" + port + "/");
        final RestUser user = createTestUser(anonymous, PASSWORD);
        owner = anonymous.withBasicAuth(user.getEmail(), PASSWORD);
        final ResponseEntity<String> created = owner.exchange("/api/restful/maps?title=Hash" + System.nanoTime(),
                HttpMethod.POST, new HttpEntity<>(null, createHeaders(MediaType.APPLICATION_XML)), String.class);
        hash = created.getHeaders().getFirst("ResourceId");
        assertEquals(MAPS + hash, created.getHeaders().getFirst("Location"));
        id = mindmapService.findMapId(hash).orElseThrow();
    }

    @Test
    @DisplayName("A new map is found by its hash only, and its id answers as one that does not exist")
    void newMapIsNotFoundById() {
        assertTrue(hash.matches("[0-9a-f]{32}"), hash);
        assertEquals(HttpStatus.OK, get(owner, hash + "/metadata").getStatusCode());

        for (final TestRestTemplate caller : new TestRestTemplate[]{owner, anonymous}) {
            assertSameAsMissing(caller, "", "/metadata");
            assertSameAsMissing(caller, "", "/document/xml");
            assertSameAsMissing(caller, "legacy/", "");
        }
    }

    @Test
    @DisplayName("The id in the links of a map from before gives its hash, to whoever can read it")
    void legacyMapIsFoundById() {
        new JdbcTemplate(dataSource).update("UPDATE mindmap SET legacy_id = TRUE WHERE id = ?", id);

        final ResponseEntity<String> found = get(owner, "legacy/" + id);
        assertEquals(HttpStatus.OK, found.getStatusCode());
        assertEquals("{\"id\":\"" + hash + "\"}", found.getBody());

        final ResponseEntity<String> refused = get(anonymous, "legacy/" + id);
        assertEquals(HttpStatus.FORBIDDEN, refused.getStatusCode());
        assertEquals(get(anonymous, "legacy/" + Integer.MAX_VALUE).getBody(), refused.getBody());
        assertFalse(String.valueOf(refused.getBody()).contains(hash), refused.getBody());

        new JdbcTemplate(dataSource).update("UPDATE mindmap SET public = TRUE WHERE id = ?", id);
        assertEquals(found.getBody(), get(anonymous, "legacy/" + id).getBody());

        // Nothing else takes it.
        assertEquals(HttpStatus.FORBIDDEN, get(owner, id + "/metadata").getStatusCode());
    }

    @Test
    @DisplayName("The list of maps shows no id of the database")
    void listShowsTheHash() {
        final String list = owner.exchange(MAPS, HttpMethod.GET,
                new HttpEntity<>(createHeaders(MediaType.APPLICATION_JSON)), String.class).getBody();
        assertTrue(list.contains("\"id\":\"" + hash + "\""), list);
        assertFalse(list.contains("\"id\":" + id), list);
    }

    private void assertSameAsMissing(@NotNull TestRestTemplate caller, @NotNull String before, @NotNull String after) {
        final int missing = Integer.MAX_VALUE;
        final ResponseEntity<String> existing = get(caller, before + id + after);
        final ResponseEntity<String> none = get(caller, before + missing + after);
        assertEquals(HttpStatus.FORBIDDEN, existing.getStatusCode(), before + "{id}" + after);
        assertEquals(none.getStatusCode(), existing.getStatusCode());
        assertEquals(String.valueOf(none.getBody()).replace(String.valueOf(missing), "?"),
                String.valueOf(existing.getBody()).replace(String.valueOf(id), "?"));
    }

    @NotNull
    private static ResponseEntity<String> get(@NotNull TestRestTemplate caller, @NotNull String path) {
        return caller.getForEntity(MAPS + path, String.class);
    }
}
