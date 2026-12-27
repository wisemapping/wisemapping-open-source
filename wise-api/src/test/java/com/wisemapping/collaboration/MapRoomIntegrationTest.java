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

package com.wisemapping.collaboration;

import com.wisemapping.config.AppConfig;
import com.wisemapping.rest.model.RestCollaboration;
import com.wisemapping.rest.model.RestCollaborationList;
import com.wisemapping.rest.model.RestUser;
import com.wisemapping.security.JwtTokenUtil;
import com.wisemapping.security.UserDetailsService;
import com.wisemapping.service.MapVersion;
import com.wisemapping.service.UserService;
import com.wisemapping.test.rest.RestHelper;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** The rooms as a browser sees them: STOMP over a real WebSocket, next to the REST API. */
@SpringBootTest(classes = {AppConfig.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MapRoomIntegrationTest {
    private static final String PASSWORD = "testPassword123";
    private static final String XML = "<map version=\"tango\"><topic central=\"true\" text=\"Saved\"></topic></map>";

    @LocalServerPort
    private int port;
    @Autowired
    private JwtTokenUtil jwtTokenUtil;
    @Autowired
    private UserDetailsService userDetailsService;
    @Autowired
    private UserService userService;
    @Autowired
    private ApplicationContext context;

    private TestRestTemplate rest;
    private WebSocketStompClient client;
    private final List<Browser> browsers = new ArrayList<>();

    private RestUser ana;
    private RestUser bruno;
    private int mapId;

    @BeforeEach
    void createMap() {
        rest = new TestRestTemplate("http://localhost:" + port + "/");
        client = new WebSocketStompClient(new StandardWebSocketClient());
        ana = user("Ana");
        bruno = user("Bruno");

        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_XML);
        // Enough of a map to be published: the spam check refuses one with a single topic.
        final String xml = "<map version=\"tango\"><topic central=\"true\" text=\"Biology\">"
                + "<topic position=\"200,-100\" text=\"Photosynthesis\">"
                + "<topic position=\"400,-150\" text=\"Light reactions\"/>"
                + "<topic position=\"400,-50\" text=\"Calvin cycle\"/></topic>"
                + "<topic position=\"-200,0\" text=\"Cell respiration\"/></topic></map>";
        final ResponseEntity<String> created = as(ana).exchange("/api/restful/maps?title=Shared", HttpMethod.POST,
                new HttpEntity<>(xml, headers), String.class);
        final String location = created.getHeaders().getFirst(HttpHeaders.LOCATION);
        mapId = Integer.parseInt(location.substring(location.lastIndexOf('/') + 1));
    }

    @AfterEach
    void closeBrowsers() {
        browsers.forEach(Browser::close);
        client.stop();
    }

    @Test
    void theFirstEditsTheOthersViewAndEverybodySeesTheCursors() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = open(ana);
        final Browser brunoTab = open(bruno);

        assertTrue(anaTab.joined.contains("\"seat\":\"HELD\""), anaTab.joined);
        assertTrue(brunoTab.joined.contains("\"editor\":\"Ana Test\""), brunoTab.joined);
        assertFalse(brunoTab.joined.contains("example.org"), "No email is shown: " + brunoTab.joined);
        anaTab.await(m -> m.contains("Bruno Test"));

        brunoTab.send("cursor", "{\"x\":12.5,\"y\":-3}");
        final String cursor = anaTab.await(m -> m.contains("\"cursorId\""));
        assertTrue(cursor.contains("12.5"), cursor);

        assertEquals(HttpStatus.CONFLICT, save(bruno));
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
        brunoTab.await(m -> m.contains("\"type\":\"saved\""));

        anaTab.send("leave", "{}");
        brunoTab.await(m -> m.contains("\"seat\":\"FREE\""));
        brunoTab.send("claim", "{}");
        brunoTab.await(m -> m.contains("\"editor\":\"Bruno Test\""));
        assertEquals(HttpStatus.CONFLICT, save(ana));
        assertEquals(HttpStatus.NO_CONTENT, save(bruno));
    }

    @Test
    void theRoomSeesWhatTheEditorDoesBeforeItIsSaved() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = open(ana);
        final Browser brunoTab = open(bruno);
        assertTrue(brunoTab.joined.contains("\"liveActions\":true"), brunoTab.joined);
        for (final Browser tab : List.of(anaTab, brunoTab)) {
            tab.subscribe("/topic/maps/" + mapId + "/actions");
            tab.subscribe("/topic/maps/" + mapId + "/activity");
        }

        anaTab.send("activity", "{\"topics\":[3],\"editing\":3,\"text\":\"Draf\"}");
        final String activity = brunoTab.await(m -> m.contains("\"editing\":3"));
        assertTrue(activity.contains("\"text\":\"Draf\"") && activity.contains("\"personId\""), activity);

        anaTab.send("action", "{\"copy\":\"c-1\",\"number\":7,\"base\":\"v1\",\"savedNumber\":6,\"action\":{\"name\":\"text\",\"ids\":[3]}}");
        final String action = brunoTab.await(m -> m.contains("\"copy\":\"c-1\""));
        assertTrue(action.contains("\"number\":7") && action.contains("\"savedNumber\":6") && action.contains("\"base\":\"v1\"") && action.contains("\"ids\":[3]"), action);

        // Nobody else is listened to, nor an action that is not one.
        brunoTab.send("action", "{\"copy\":\"forged\",\"number\":8,\"action\":{}}");
        brunoTab.send("activity", "{\"topics\":[1],\"editing\":1,\"text\":\"forged\"}");
        anaTab.send("action", "{\"copy\":\"forged <b>\",\"number\":8,\"action\":{}}");

        final HttpHeaders headers = new HttpHeaders();
        headers.set(ActionMark.HEADER, "c-1:7");
        assertEquals(HttpStatus.NO_CONTENT, save(ana, "Saved", "", headers).getStatusCode());
        final String saved = brunoTab.await(m -> m.contains("\"action\":\"c-1:7\""));
        assertTrue(saved.contains("\"type\":\"saved\"") && saved.contains("\"version\":\"" + versionOf(ana) + "\""), saved);
        headers.set(ActionMark.HEADER, "forged");
        assertEquals(HttpStatus.NO_CONTENT, save(ana, "Again", "", headers).getStatusCode());
        brunoTab.await(m -> m.contains("\"type\":\"saved\"") && m.contains("\"action\":null"));
        assertTrue(brunoTab.seen.stream().noneMatch(m -> m.contains("forged")), brunoTab.seen.toString());
    }

    @Test
    void aViewerCanNotEditEvenAloneOnTheMap() throws Exception {
        share(bruno, "viewer");
        final Browser brunoTab = open(bruno);
        assertTrue(brunoTab.joined.contains("\"canEdit\":false"), brunoTab.joined);
        assertTrue(brunoTab.joined.contains("\"seat\":\"FREE\""), brunoTab.joined);

        brunoTab.send("claim", "{\"canEdit\":true}");
        for (final Change change : Change.values()) {
            assertEquals(HttpStatus.FORBIDDEN, change(bruno, change), change.name());
        }

        // Neither the claim nor the refused saves took the seat.
        assertTrue(open(ana).joined.contains("\"editor\":\"Ana Test\""));
    }

    @Test
    void onlyOneAccountCanSaveWithoutAConnection() {
        share(bruno, "editor");
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
        for (final Change change : Change.values()) {
            assertEquals(HttpStatus.CONFLICT, change(bruno, change), change.name());
        }
    }

    @Test
    void aSaveOfAnOldVersionDoesNotUndoWhatSomebodyElseSaved() throws Exception {
        share(bruno, "editor");
        final String first = versionOf(ana);
        final Browser brunoTab = open(bruno);
        assertTrue(brunoTab.joined.contains("\"version\":\"" + first + "\""), brunoTab.joined);
        final Browser anaTab = open(ana);

        // Bruno edits it, and leaves the map free.
        final ResponseEntity<String> saved = save(bruno, "Bruno's", first);
        assertEquals(HttpStatus.NO_CONTENT, saved.getStatusCode());
        final String second = saved.getHeaders().getFirst(MapVersion.HEADER);
        assertNotEquals(first, second);
        assertEquals(second, versionOf(ana));
        brunoTab.send("leave", "{}");
        anaTab.await(m -> m.contains("\"seat\":\"FREE\""));

        assertEquals(HttpStatus.CONFLICT, save(ana, "Ana's old one", first).getStatusCode());
        // As the first editors, still open in some browsers, send it.
        assertEquals(HttpStatus.CONFLICT,
                save(ana, "Ana's old one", "&base=" + first, new HttpHeaders()).getStatusCode());
        assertEquals(second, versionOf(ana));
        // The refused save does not keep the map from the rest.
        final Browser brunoAgain = open(bruno);
        assertTrue(brunoAgain.joined.contains("\"editor\":\"Bruno Test\""), brunoAgain.joined);
        assertTrue(brunoAgain.joined.contains("\"savedByMe\":true"), brunoAgain.joined);

        // Between the tabs of an account the last save wins, and a client that sends no version is not checked.
        assertEquals(HttpStatus.NO_CONTENT, save(bruno, "Bruno's other tab", first).getStatusCode());
        brunoAgain.send("leave", "{}");
        anaTab.await(m -> m.contains("\"seat\":\"FREE\""));
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
    }

    @Test
    void goingBackToAnOldVersionIsAChangeOfWhoDoesIt() throws Exception {
        share(bruno, "editor");
        assertEquals(HttpStatus.OK, change(ana, Change.XML));
        final String first = versionOf(ana);
        assertEquals(HttpStatus.NO_CONTENT, save(ana, "Again", first).getStatusCode());
        final String second = versionOf(ana);
        assertNotEquals(first, second);
        open(ana).send("leave", "{}");

        final Browser brunoTab = open(bruno);
        final Browser anaTab = open(ana);
        final Matcher history = Pattern.compile("\"id\":(\\d+)").matcher(as(bruno)
                .getForEntity("/api/restful/maps/" + mapId + "/history/", String.class).getBody());
        int oldest = Integer.MAX_VALUE;
        while (history.find()) {
            oldest = Math.min(oldest, Integer.parseInt(history.group(1)));
        }
        assertEquals(HttpStatus.NO_CONTENT, as(bruno).exchange("/api/restful/maps/" + mapId + "/history/" + oldest,
                HttpMethod.POST, new HttpEntity<>(new HttpHeaders()), String.class).getStatusCode());
        assertEquals(first, versionOf(ana));
        brunoTab.send("leave", "{}");
        anaTab.await(m -> m.contains("\"seat\":\"FREE\""));
        assertEquals(HttpStatus.CONFLICT, save(ana, "Ana's", second).getStatusCode());
    }

    @Test
    void anEditorWithoutConnectionMadeViewerFreesTheMap() throws Exception {
        share(bruno, "editor");
        assertEquals(HttpStatus.NO_CONTENT, save(bruno));
        final Browser anaTab = open(ana);
        assertTrue(anaTab.joined.contains("\"editor\":\"Bruno Test\""), anaTab.joined);
        share(bruno, "viewer");
        anaTab.await(m -> m.contains("\"seat\":\"FREE\""));
    }

    @Test
    void anEditorMadeViewerLosesTheSeat() throws Exception {
        share(bruno, "editor");
        final Browser brunoTab = open(bruno);
        assertTrue(brunoTab.joined.contains("\"seat\":\"HELD\""));

        share(bruno, "viewer");
        brunoTab.await(m -> m.contains("\"canEdit\":false") && m.contains("\"seat\":\"FREE\""));
        brunoTab.send("claim", "{}");
        assertEquals(HttpStatus.FORBIDDEN, save(bruno));
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
    }

    @Test
    void whoLosesTheAccessIsDisconnected() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = open(ana);
        final Browser brunoTab = open(bruno);
        anaTab.await(m -> m.contains("Bruno Test"));

        as(ana).delete("/api/restful/maps/" + mapId + "/collabs?email=" + bruno.getEmail());
        assertTrue(brunoTab.closed.await(5, TimeUnit.SECONDS));
        anaTab.await(m -> m.contains("\"presence\"") && !m.contains("Bruno Test"));
        assertTrue(connect(bruno, "/app/maps/" + mapId + "/room").closed.await(5, TimeUnit.SECONDS));
    }

    @Test
    void aStrangerCanNotEnterEvenAPublicMap() throws Exception {
        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        final ResponseEntity<String> published = as(ana).exchange("/api/restful/maps/" + mapId + "/publish",
                HttpMethod.PUT, new HttpEntity<>("{\"isPublic\":true}", headers), String.class);
        assertEquals(HttpStatus.NO_CONTENT, published.getStatusCode(), published.getBody());
        assertTrue(connect(bruno, "/app/maps/" + mapId + "/room").closed.await(5, TimeUnit.SECONDS));
        assertTrue(connect(bruno, "/topic/maps/" + mapId).closed.await(5, TimeUnit.SECONDS));
        assertTrue(connect(bruno, "/topic/maps/" + mapId + "/actions").closed.await(5, TimeUnit.SECONDS));
        assertEquals(HttpStatus.FORBIDDEN, save(bruno));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/maps/*", "/topic/**", "/topic/maps/*/actions", "/topic/maps/*/cursors", "/queue/a", "/user/topic/maps"})
    void otherSubscriptionsAreRefused(String destination) throws Exception {
        assertTrue(connect(ana, destination).closed.await(5, TimeUnit.SECONDS));
    }

    @Test
    void theServersMessagesCanNotBeForged() throws Exception {
        share(bruno, "viewer");
        final Browser anaTab = open(ana);
        final Browser brunoTab = open(bruno);
        brunoTab.session.send("/topic/maps/" + mapId, "{\"type\":\"forged\"}".getBytes(StandardCharsets.UTF_8));
        assertTrue(brunoTab.closed.await(5, TimeUnit.SECONDS));
        anaTab.await(m -> m.contains("\"presence\"") && !m.contains("Bruno Test"));
        assertTrue(anaTab.seen.stream().noneMatch(m -> m.contains("forged")));
    }

    @Test
    void onlyAValidTokenConnects() throws Exception {
        assertRefused(null);
        assertRefused("Bearer nonsense");

        final String token = token(bruno);
        final var account = userService.getUserBy(bruno.getEmail());
        account.setSuspended(true);
        userService.updateUser(account);
        assertRefused("Bearer " + token);
    }

    @Test
    void theScheduledJobsKeepTheirOwnThreads() {
        assertTrue(context.containsBean("taskScheduler"));
        assertNotSame(context.getBean("taskScheduler", TaskScheduler.class),
                context.getBean("messageBrokerTaskScheduler", TaskScheduler.class));
    }

    private enum Change {DOCUMENT, XML, PROPERTIES, REVERT}

    private HttpStatusCode save(RestUser user) {
        return change(user, Change.DOCUMENT);
    }

    private ResponseEntity<String> save(RestUser user, String text, String base) {
        final HttpHeaders headers = new HttpHeaders();
        headers.set(MapVersion.HEADER, base);
        return save(user, text, "", headers);
    }

    private ResponseEntity<String> save(RestUser user, String text, String query, HttpHeaders headers) {
        return as(user).exchange("/api/restful/maps/" + mapId + "/document?minor=true" + query, HttpMethod.PUT,
                new HttpEntity<>(Map.of("xml", XML.replace("Saved", text.replace("'", "")), "properties", "{}"), headers),
                String.class);
    }

    /** The version a browser that loads the map gets. */
    private String versionOf(RestUser user) {
        final String map = "/api/restful/maps/" + mapId;
        final String version = as(user).getForEntity(map + "/document/xml", String.class).getHeaders()
                .getFirst(MapVersion.HEADER);
        final String metadata = as(user).getForEntity(map + "/metadata?xml=true", String.class).getBody();
        assertTrue(metadata.contains("\"version\":\"" + version + "\""), metadata);
        return version;
    }

    /** Every way the API has to change the content of a map. */
    private HttpStatusCode change(RestUser user, Change change) {
        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(change == Change.XML ? MediaType.TEXT_PLAIN : MediaType.APPLICATION_JSON);
        final String map = "/api/restful/maps/" + mapId;
        final Map<String, String> content = Map.of("xml", XML, "properties", "{}");
        return switch (change) {
            case DOCUMENT -> as(user).exchange(map + "/document?minor=true", HttpMethod.PUT,
                    new HttpEntity<>(content, headers), String.class).getStatusCode();
            case XML -> as(user).exchange(map + "/document/xml", HttpMethod.PUT,
                    new HttpEntity<>(XML, headers), String.class).getStatusCode();
            case PROPERTIES -> as(user).exchange(map, HttpMethod.PUT,
                    new HttpEntity<>(content, headers), String.class).getStatusCode();
            case REVERT -> as(user).exchange(map + "/history/latest", HttpMethod.POST,
                    new HttpEntity<>(headers), String.class).getStatusCode();
        };
    }

    private void share(RestUser user, String role) {
        final RestCollaboration collaboration = new RestCollaboration();
        collaboration.setEmail(user.getEmail());
        collaboration.setRole(role);
        final RestCollaborationList list = new RestCollaborationList();
        list.setMessage("Shared");
        list.setCollaborations(List.of(collaboration));
        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        final ResponseEntity<String> response = as(ana).exchange("/api/restful/maps/" + mapId + "/collabs/",
                HttpMethod.PUT, new HttpEntity<>(list, headers), String.class);
        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode(), response.getBody());
    }

    private RestUser user(String name) {
        return RestHelper.createUserViaApi(rest, name.toLowerCase() + System.nanoTime() + "@example.org", name,
                "Test", PASSWORD);
    }

    private TestRestTemplate as(RestUser user) {
        return rest.withBasicAuth(user.getEmail(), PASSWORD);
    }

    private String token(RestUser user) {
        return jwtTokenUtil.generateJwtToken(userDetailsService.loadUserByUsername(user.getEmail()));
    }

    private Browser open(RestUser user) throws Exception {
        final Browser browser = connect(user, "/topic/maps/" + mapId);
        browser.subscribe("/topic/maps/" + mapId + "/cursors");
        browser.subscribe("/app/maps/" + mapId + "/room");
        browser.joined = browser.await(m -> m.contains("\"personId\"") && m.contains("\"presence\""));
        return browser;
    }

    private Browser connect(RestUser user, String destination) throws Exception {
        final Browser browser = new Browser();
        browsers.add(browser);
        browser.connect("Bearer " + token(user));
        assertTrue(browser.connected.await(5, TimeUnit.SECONDS), "Not connected");
        browser.subscribe(destination);
        return browser;
    }

    private void assertRefused(@Nullable String authorization) throws Exception {
        final Browser browser = new Browser();
        browsers.add(browser);
        browser.connect(authorization);
        assertTrue(browser.closed.await(5, TimeUnit.SECONDS));
        assertEquals(1, browser.connected.getCount());
    }

    private final class Browser extends StompSessionHandlerAdapter {
        private final CountDownLatch connected = new CountDownLatch(1);
        private final CountDownLatch closed = new CountDownLatch(1);
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final List<String> seen = new ArrayList<>();
        private volatile StompSession session;
        private String joined;

        void connect(@Nullable String authorization) {
            final StompHeaders headers = new StompHeaders();
            if (authorization != null) {
                headers.set(HttpHeaders.AUTHORIZATION, authorization);
            }
            client.connectAsync(URI.create("ws://localhost:" + port + "/api/ws"), new WebSocketHttpHeaders(),
                    headers, this);
        }

        void subscribe(String destination) {
            session.subscribe(destination, new StompFrameHandler() {
                @Override
                @NotNull
                public Type getPayloadType(@NotNull StompHeaders headers) {
                    return byte[].class;
                }

                @Override
                public void handleFrame(@NotNull StompHeaders headers, Object payload) {
                    messages.add(new String((byte[]) payload, StandardCharsets.UTF_8));
                }
            });
        }

        void send(String action, String body) {
            final StompHeaders headers = new StompHeaders();
            headers.setDestination("/app/maps/" + mapId + "/" + action);
            headers.setContentType(MediaType.APPLICATION_JSON);
            session.send(headers, body.getBytes(StandardCharsets.UTF_8));
        }

        String await(Predicate<String> condition) throws InterruptedException {
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                final String message = messages.poll(100, TimeUnit.MILLISECONDS);
                if (message != null) {
                    seen.add(message);
                    if (condition.test(message)) {
                        return message;
                    }
                }
            }
            return fail("Message not received. Received: " + seen);
        }

        void close() {
            if (session != null && session.isConnected()) {
                session.disconnect();
            }
        }

        @Override
        public void afterConnected(@NotNull StompSession session, @NotNull StompHeaders headers) {
            this.session = session;
            connected.countDown();
        }

        @Override
        public void handleTransportError(@NotNull StompSession session, @NotNull Throwable exception) {
            closed.countDown();
        }

        @Override
        public void handleException(@NotNull StompSession session, @Nullable StompCommand command,
                                    @NotNull StompHeaders headers, @NotNull byte[] payload,
                                    @NotNull Throwable exception) {
            messages.add("exception: " + exception);
        }
    }
}
