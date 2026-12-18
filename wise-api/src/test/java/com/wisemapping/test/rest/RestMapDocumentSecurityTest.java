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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static com.wisemapping.test.rest.RestHelper.BASE_REST_URL;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Map documents carry user XML. A browser must never run it on the app's origin, and every
 * endpoint that stores it must apply the same HTML checks.
 */
@SpringBootTest(
        classes = {AppConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Map document security")
class RestMapDocumentSecurityTest {

    private static final String PASSWORD = "documentPassword123";
    private static final String SCRIPT_MAP = "<map name='m' version='tango'><topic central='true' text='a'/>"
            + "<h:script xmlns:h='http://www.w3.org/1999/xhtml'>alert(document.cookie)</h:script></map>";

    @LocalServerPort
    private int port;

    private TestRestTemplate owner;

    @BeforeEach
    void setUp() {
        final TestRestTemplate anonymous = new TestRestTemplate("http://localhost:" + port + "/");
        final RestUser user = RestHelper.createTestUser(anonymous, PASSWORD);
        this.owner = anonymous.withBasicAuth(user.getEmail(), PASSWORD);
    }

    @Test
    @DisplayName("Map XML is served as an inert download")
    void documentIsNotRenderable() {
        final int mapId = createMap();

        final ResponseEntity<String> response = owner.exchange(BASE_REST_URL + "/maps/" + mapId + "/document/xml",
                HttpMethod.GET, new HttpEntity<>(headers(MediaType.APPLICATION_XML)), String.class);

        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isTrue();
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_XML))
                .as("the editor asks for application/xml").isTrue();
        assertThat(response.getHeaders().getFirst("Content-Security-Policy")).contains("sandbox").contains("default-src 'none'");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("attachment");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    @DisplayName("PUT /maps/{id} rejects XML the document endpoint would reject")
    void updatePropertiesValidatesXml() {
        final int mapId = createMap();
        final String body = "{\"xml\":\"" + SCRIPT_MAP + "\"}";

        final ResponseEntity<String> response = owner.exchange(BASE_REST_URL + "/maps/" + mapId,
                HttpMethod.PUT, new HttpEntity<>(body, headers(MediaType.APPLICATION_JSON)), String.class);

        assertThat(response.getStatusCode().is4xxClientError()).as(response.getBody()).isTrue();
        final ResponseEntity<String> stored = owner.exchange(BASE_REST_URL + "/maps/" + mapId + "/document/xml",
                HttpMethod.GET, new HttpEntity<>(headers(MediaType.APPLICATION_XML)), String.class);
        assertThat(stored.getBody()).doesNotContain("script");
    }

    private int createMap() {
        final ResponseEntity<String> response = owner.exchange(
                BASE_REST_URL + "/maps?title=DocumentSecurity" + System.nanoTime(), HttpMethod.POST,
                new HttpEntity<>(null, headers(MediaType.APPLICATION_XML)), String.class);
        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isTrue();
        final String path = response.getHeaders().getLocation().getPath();
        return Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
    }

    @NotNull
    private static HttpHeaders headers(@NotNull MediaType contentType) {
        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(contentType);
        headers.setAccept(List.of(MediaType.APPLICATION_XML, MediaType.APPLICATION_JSON));
        return headers;
    }
}
