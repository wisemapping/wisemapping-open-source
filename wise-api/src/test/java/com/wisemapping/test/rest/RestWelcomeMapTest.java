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
import com.wisemapping.rest.model.RestMindmapInfo;
import com.wisemapping.rest.model.RestMindmapList;
import com.wisemapping.rest.model.RestUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import static com.wisemapping.test.rest.RestHelper.createTestUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The map that a new account finds in its list. */
@SpringBootTest(classes = {AppConfig.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class RestWelcomeMapTest {

    private static final String PASSWORD = "testPassword123";

    @LocalServerPort
    private int port;

    @Test
    @DisplayName("a new account starts with the welcome map, opened with a zoom at which it fits")
    void newAccountStartsWithTheWelcomeMap() {
        final String url = "http://localhost:" + port + "/";
        final RestUser user = createTestUser(new TestRestTemplate(url), PASSWORD);
        final TestRestTemplate template = new TestRestTemplate(url).withBasicAuth(user.getEmail(), PASSWORD);

        final List<RestMindmapInfo> maps = Objects.requireNonNull(
                template.getForEntity("/api/restful/maps/", RestMindmapList.class).getBody()).getMindmapsInfo();
        assertEquals(1, maps.size());

        final String mapUrl = "/api/restful/maps/" + maps.getFirst().getId();
        final String xml = template.getForEntity(mapUrl + "/document/xml", String.class).getBody();
        assertTrue(xml.contains("<eicon id=\"👋\"/>"), xml);
        assertTrue(xml.contains("<task progress=\"50\" priority=\"1\" due=\"" + LocalDate.now().plusDays(7) + "\"/>"), xml);
        assertTrue(xml.contains("imageEmoji=\"🌈\""), xml);
        assertTrue(xml.contains("boundary=\"dashed\""), xml);
        assertTrue(xml.contains("<sticky "), xml);

        final String metadata = template.getForEntity(mapUrl + "/metadata", String.class).getBody();
        assertTrue(metadata.contains("\\\"zoom\\\":1.2"), metadata);
    }
}
