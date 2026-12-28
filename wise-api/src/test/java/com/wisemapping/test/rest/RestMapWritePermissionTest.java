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
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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

import static com.wisemapping.test.rest.RestHelper.BASE_REST_URL;
import static org.assertj.core.api.Assertions.assertThat;

/** A refused change must not reach the database: the answer alone does not tell. */
@SpringBootTest(
        classes = {AppConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Who may change the title, the description and the labels of a map")
class RestMapWritePermissionTest {
    private static final String PASSWORD = "permissionPassword123";
    // Enough of a map to be published: the spam check refuses one with a single topic.
    private static final String XML = "<map version=\"tango\"><topic central=\"true\" text=\"Biology\">"
            + "<topic position=\"200,-100\" text=\"Photosynthesis\">"
            + "<topic position=\"400,-150\" text=\"Light reactions\"/>"
            + "<topic position=\"400,-50\" text=\"Calvin cycle\"/></topic>"
            + "<topic position=\"-200,0\" text=\"Cell respiration\"/></topic></map>";

    @LocalServerPort
    private int port;

    private TestRestTemplate owner;
    private TestRestTemplate other;
    private RestUser otherUser;
    private String map;
    private String title;

    @BeforeEach
    void createMap() {
        final TestRestTemplate anonymous = new TestRestTemplate("http://localhost:" + port + "/");
        owner = anonymous.withBasicAuth(RestHelper.createTestUser(anonymous, PASSWORD).getEmail(), PASSWORD);
        otherUser = RestHelper.createTestUser(anonymous, PASSWORD);
        other = anonymous.withBasicAuth(otherUser.getEmail(), PASSWORD);

        title = "Permissions" + System.nanoTime();
        final ResponseEntity<String> created = send(owner, HttpMethod.POST, BASE_REST_URL + "/maps?title=" + title,
                MediaType.APPLICATION_XML, XML);
        map = BASE_REST_URL + "/maps/" + pathIdOf(created);
        assertThat(send(owner, HttpMethod.PUT, map + "/description", MediaType.TEXT_PLAIN, "Original")
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    @DisplayName("A viewer changes nothing")
    void aViewerChangesNothing() {
        share("viewer");
        assertTitleAndDescriptionAreRefused();
        assertThat(addLabel(createLabel()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(labelsSeenByOther()).isEqualTo("[]");
    }

    @Test
    @DisplayName("Whoever only sees a public map changes nothing")
    void aStrangerChangesNothingOfAPublicMap() {
        final ResponseEntity<String> published = send(owner, HttpMethod.PUT, map + "/publish",
                MediaType.APPLICATION_JSON, "{\"isPublic\":true}");
        assertThat(published.getStatusCode()).as(published.getBody()).isEqualTo(HttpStatus.NO_CONTENT);

        assertTitleAndDescriptionAreRefused();
        assertThat(addLabel(createLabel()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // Labels are only listed with the maps shared with the user.
        share("viewer");
        assertThat(labelsSeenByOther()).isEqualTo("[]");
    }

    @Test
    @DisplayName("An editor changes them, until made a viewer")
    void anEditorChangesThem() {
        share("editor");
        final String renamed = title + "Renamed";
        assertThat(send(other, HttpMethod.PUT, map + "/title", MediaType.TEXT_PLAIN, renamed).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(send(other, HttpMethod.PUT, map + "/description", MediaType.TEXT_PLAIN, "Edited").getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(mapSeenByOwner()).contains(renamed).contains("Edited");
        final int kept = createLabel();
        final int removed = createLabel();
        assertThat(addLabel(kept).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(addLabel(removed).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(removeLabel(removed).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        share("viewer");
        assertThat(removeLabel(kept).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(labelsSeenByOther()).contains("\"id\":" + kept).doesNotContain("\"id\":" + removed);
    }

    private void assertTitleAndDescriptionAreRefused() {
        assertThat(send(other, HttpMethod.PUT, map + "/title", MediaType.TEXT_PLAIN, "Forged" + System.nanoTime())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(send(other, HttpMethod.PUT, map + "/description", MediaType.TEXT_PLAIN, "Forged")
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(mapSeenByOwner()).contains(title).contains("Original").doesNotContain("Forged");
    }

    private String mapSeenByOwner() {
        return send(owner, HttpMethod.GET, map, MediaType.APPLICATION_JSON, null).getBody();
    }

    /** The labels that the other user has on the map, as JSON. Each account also has a map of its own from the start. */
    private String labelsSeenByOther() {
        final String maps = send(other, HttpMethod.GET, BASE_REST_URL + "/maps/", MediaType.APPLICATION_JSON, null)
                .getBody();
        final String before = "\"id\":\"" + map.substring(map.lastIndexOf('/') + 1) + "\",\"labels\":";
        assertThat(maps).contains(before + "[");
        final int start = maps.indexOf(before) + before.length();
        return maps.substring(start, maps.indexOf(']', start) + 1);
    }

    private void share(@NotNull String role) {
        final ResponseEntity<String> shared = send(owner, HttpMethod.PUT, map + "/collabs/",
                MediaType.APPLICATION_JSON, "{\"message\":\"\",\"collaborations\":[{\"email\":\"" + otherUser.getEmail()
                        + "\",\"role\":\"" + role + "\"}]}");
        assertThat(shared.getStatusCode()).as(shared.getBody()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    private int createLabel() {
        return Integer.parseInt(pathIdOf(send(other, HttpMethod.POST, BASE_REST_URL + "/labels", MediaType.APPLICATION_JSON,
                "{\"title\":\"label" + System.nanoTime() + "\",\"color\":\"#000000\"}")));
    }

    @NotNull
    private ResponseEntity<String> addLabel(int label) {
        return send(other, HttpMethod.POST, map + "/labels", MediaType.APPLICATION_JSON, String.valueOf(label));
    }

    @NotNull
    private ResponseEntity<String> removeLabel(int label) {
        return send(other, HttpMethod.DELETE, map + "/labels/" + label, MediaType.APPLICATION_JSON, null);
    }

    private static String pathIdOf(@NotNull ResponseEntity<String> created) {
        assertThat(created.getStatusCode()).as(created.getBody()).isEqualTo(HttpStatus.CREATED);
        final String path = created.getHeaders().getLocation().getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    @NotNull
    private static ResponseEntity<String> send(@NotNull TestRestTemplate as, @NotNull HttpMethod method,
                                               @NotNull String url, @NotNull MediaType type, String body) {
        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(type);
        return as.exchange(url, method, new HttpEntity<>(body, headers), String.class);
    }
}
