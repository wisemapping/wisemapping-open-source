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
import com.wisemapping.dao.MindmapManager;
import com.wisemapping.mindmap.MapDocuments;
import com.wisemapping.model.Mindmap;
import com.wisemapping.rest.model.RestCollaboration;
import com.wisemapping.rest.model.RestCollaborationList;
import com.wisemapping.rest.model.RestUser;
import com.wisemapping.security.JwtTokenUtil;
import com.wisemapping.security.UserDetailsService;
import com.wisemapping.service.MailerService;
import com.wisemapping.service.MapVersion;
import com.wisemapping.service.MindmapService;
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
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

/** The rooms as a browser sees them: STOMP over a real WebSocket, next to the REST API. */
@SpringBootTest(classes = {AppConfig.class}, properties = {"app.collaboration.alone-seconds=1",
        "app.collaboration.save-delay-seconds=1", "app.collaboration.max-save-delay-seconds=3",
        // Readers do not wait for writers, as in the databases of production.
        "spring.datasource.url=jdbc:hsqldb:mem:rooms-${random.uuid};sql.names=false;sql.regular_names=false;hsqldb.tx=mvcc"},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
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
    @MockitoSpyBean(name = "mindmapService")
    private MindmapService mindmapService;
    @MockitoSpyBean
    private LiveMapStore liveMapStore;
    @MockitoBean
    private MailerService mailerService;
    @Autowired
    private LiveMaps liveMaps;
    @Autowired
    private MapRoomServiceImpl mapRoomService;
    @Autowired
    private MindmapManager mindmapManager;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private ApplicationContext context;
    @Autowired
    private StompConnections connections;

    private TestRestTemplate rest;
    private WebSocketStompClient client;
    private final List<Browser> browsers = new ArrayList<>();

    private RestUser ana;
    private RestUser bruno;
    private String mapId;
    /** Its id in the database, which only the API knows. */
    private int mapNumber;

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
        mapId = location.substring(location.lastIndexOf('/') + 1);
        mapNumber = mindmapService.findMapId(mapId).orElseThrow();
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
    void everybodyEditsASharedMapAndTheApiSavesIt() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = openSharing(ana);
        assertTrue(anaTab.joined.contains("\"live\":null"), anaTab.joined);
        assertEquals(HttpStatus.NO_CONTENT, save(ana), "Alone, the browser saves it");

        final Browser brunoTab = openSharing(bruno);
        final long epoch = epochOf(anaTab.await(m -> m.contains("\"type\":\"live\"")));
        assertEquals(epoch, epochOf(brunoTab.joined));
        assertTrue(brunoTab.joined.contains("\"shared\":true"), brunoTab.joined);
        assertEquals(HttpStatus.CONFLICT, save(ana), "Now only the API does");

        anaTab.send("action", action("a-1", 1, epoch, LiveMapTest.text(1, "From Ana")));
        final String action = brunoTab.await(m -> m.contains("From Ana"));
        assertTrue(action.contains("\"copy\":\"a-1\"") && action.contains("\"number\":1")
                && action.contains("\"seq\":1") && action.contains("\"changeTextToTopic\""), action);
        anaTab.await(m -> m.contains("From Ana"));
        brunoTab.send("action", action("b-1", 1, epoch, LiveMapTest.text(1, "From Bruno")));
        anaTab.await(m -> m.contains("From Bruno"));

        // Whoever comes gets it before it is saved too.
        final ResponseEntity<String> document = as(ana).getForEntity("/api/restful/maps/" + mapId + "/document/xml",
                String.class);
        assertTrue(document.getBody().contains("From Bruno"), document.getBody());
        assertEquals(epoch + ":2", document.getHeaders().getFirst(MapRoomService.SharedDocument.HEADER));

        final String saved = anaTab.await(m -> m.contains("\"type\":\"saved\"") && m.contains("\"seq\":2"));
        assertTrue(savedXml().contains("From Bruno"), saved);
        assertTrue(saved.contains(mindmapService.findSavedVersion(mapNumber).orElseThrow().version()), saved);
        assertTrue(mindmapService.findSavedVersion(mapNumber).orElseThrow()
                .isSavedBy(userService.getUserBy(bruno.getEmail()).getId()));

        brunoTab.send("leave", "{}");
        final String ended = anaTab.await(m -> m.contains("\"type\":\"live-ended\""));
        assertTrue(ended.contains("\"seq\":2"), ended);
        assertEquals(HttpStatus.NO_CONTENT, save(ana), "Alone again");
    }

    @Test
    void aViewerOfASharedMapChangesNothing() throws Exception {
        share(bruno, "viewer");
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final long epoch = epochOf(brunoTab.joined);
        brunoTab.send("action", action("b-1", 1, epoch, LiveMapTest.text(1, "forged")));
        brunoTab.await(m -> m.contains("\"rejected\":true") && m.contains("\"reason\":\"permission\""));
        brunoTab.send("lock", "{\"request\":1,\"kind\":\"TEXT\",\"topics\":[1]}");
        brunoTab.send("activity", "{\"topics\":[1],\"editing\":1,\"text\":\"forged\"}");
        brunoTab.send("save", "{}");
        assertTrue(brunoTab.closed.await(5, TimeUnit.SECONDS), "Nobody asks to save");

        anaTab.send("action", action("a-1", 1, epoch, LiveMapTest.text(1, "Fine")));
        anaTab.await(m -> m.contains("Fine"));
        assertTrue(anaTab.seen.stream().noneMatch(m -> m.contains("forged") || m.contains("\"kind\":\"TEXT\"")),
                anaTab.seen.toString());
    }

    @Test
    void whoLosesThePermissionStopsEditingASharedMap() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final long epoch = epochOf(brunoTab.joined);
        brunoTab.send("lock", "{\"request\":4,\"kind\":\"TEXT\",\"topics\":[1]}");
        anaTab.await(m -> m.contains("\"type\":\"locks\"") && m.contains("\"kind\":\"TEXT\""));
        anaTab.send("action", action("a-1", 1, epoch, LiveMapTest.text(1, "Not now")));
        anaTab.await(m -> m.contains("\"rejected\":true") && m.contains("\"reason\":\"locked\""));

        share(bruno, "viewer");
        anaTab.await(m -> m.contains("\"type\":\"locks\"") && m.contains("\"locks\":[]"));
        brunoTab.await(m -> m.contains("\"canEdit\":false"));
        brunoTab.send("action", action("b-1", 1, epoch, LiveMapTest.text(1, "Late")));
        brunoTab.await(m -> m.contains("\"rejected\":true") && m.contains("b-1"));
        anaTab.send("action", action("a-1", 2, epoch, LiveMapTest.text(1, "Now")));
        anaTab.await(m -> m.contains("Now") && m.contains("\"seq\":1"));
    }

    @Test
    void theHistoryIsKeptWithoutAnybodyAskingAndAnOldVersionReachesEverybody() throws Exception {
        share(bruno, "editor");
        assertEquals(0, history().size());
        assertEquals(HttpStatus.NO_CONTENT, save(ana, "Second", "", new HttpHeaders()).getStatusCode());
        assertEquals(1, history().size(), "What the save replaced");
        assertEquals(HttpStatus.NO_CONTENT, save(ana, "Third", "", new HttpHeaders()).getStatusCode());
        assertEquals(1, history().size(), "Not every save");

        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final long epoch = epochOf(brunoTab.joined);
        anaTab.send("action", action("a-1", 1, epoch, LiveMapTest.text(1, "Just before")));
        anaTab.await(m -> m.contains("Just before"));
        assertEquals(HttpStatus.NO_CONTENT, as(bruno).exchange("/api/restful/maps/" + mapId + "/history/"
                + history().getFirst(), HttpMethod.POST, new HttpEntity<>(new HttpHeaders()), String.class).getStatusCode());
        final long next = epochOf(anaTab.await(m -> m.contains("\"type\":\"live\"") && epochOf(m) > epoch));
        assertTrue(savedXml().contains("Biology"), savedXml());
        final List<Integer> after = history();
        assertTrue(after.size() >= 3, "What it replaced is kept too: " + after);

        anaTab.send("action", action("a-1", 2, epoch, LiveMapTest.text(1, "Of before")));
        anaTab.send("action", action("a-1", 3, next, LiveMapTest.text(1, "Of now")));
        final String action = brunoTab.await(m -> m.contains("Of now"));
        assertTrue(action.contains("\"seq\":1"), action);
        assertTrue(brunoTab.seen.stream().noneMatch(m -> m.contains("Of before")));
    }

    @Test
    void whoComesBackAfterACutGetsWhatTheyMissed() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final long epoch = epochOf(brunoTab.joined);
        brunoTab.send("action", action("b-1", 1, epoch, LiveMapTest.text(1, "One")));
        anaTab.await(m -> m.contains("One"));
        brunoTab.close();
        anaTab.send("action", action("a-1", 1, epoch, LiveMapTest.text(1, "Two")));
        anaTab.await(m -> m.contains("Two"));

        final Browser again = openSharing(bruno, "b-1", epoch + ":1");
        assertTrue(again.joined.contains("\"accepted\":1") && again.joined.contains("Two")
                && !again.joined.contains("One"), again.joined);
    }

    @Test
    void aMapOfTheFirstVersionIsEditedByOnePersonAtATime() throws Exception {
        share(bruno, "editor");
        final HttpHeaders headers = new HttpHeaders();
        assertEquals(HttpStatus.NO_CONTENT, as(ana).exchange("/api/restful/maps/" + mapId + "/document",
                HttpMethod.PUT, new HttpEntity<>(Map.of("xml", XML.replace(" version=\"tango\"", ""),
                        "properties", "{}"), headers), String.class).getStatusCode());
        openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        assertTrue(brunoTab.joined.contains("\"live\":null") && brunoTab.joined.contains("\"shared\":false")
                && brunoTab.joined.contains("\"editor\":\"Ana Test\""), brunoTab.joined);
        assertEquals(HttpStatus.CONFLICT, save(bruno));
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
    }

    private static String action(String copy, long number, long epoch, String action) {
        return "{\"copy\":\"" + copy + "\",\"number\":" + number + ",\"epoch\":" + epoch + ",\"action\":" + action + "}";
    }

    private static long epochOf(String message) {
        final Matcher matcher = Pattern.compile("\"epoch\":(\\d+)").matcher(message);
        assertTrue(matcher.find(), message);
        return Long.parseLong(matcher.group(1));
    }

    private String savedXml() throws Exception {
        return liveMapStore.load(mapNumber).orElseThrow().xml();
    }

    /** The ids, from the newest one. */
    private List<Integer> history() {
        final Matcher matcher = Pattern.compile("\"id\":(\\d+)").matcher(as(ana)
                .getForEntity("/api/restful/maps/" + mapId + "/history/", String.class).getBody());
        final List<Integer> result = new ArrayList<>();
        while (matcher.find()) {
            result.add(Integer.parseInt(matcher.group(1)));
        }
        return result;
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

        // Nor from another tab of the same account: it does not have what this one saved.
        assertEquals(HttpStatus.CONFLICT, save(bruno, "Bruno's other tab", first).getStatusCode());
        assertEquals(second, versionOf(ana));
        // The same content again is a save whose answer was lost. A client that sends no version is not checked.
        assertEquals(HttpStatus.NO_CONTENT, save(bruno, "Bruno's", first).getStatusCode());
        assertEquals(HttpStatus.NO_CONTENT, save(bruno));
        brunoAgain.send("leave", "{}");
        anaTab.await(m -> m.contains("\"seat\":\"FREE\""));
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
    }

    @Test
    void goingBackToAnOldVersionIsAChangeOfWhoDoesIt() throws Exception {
        share(bruno, "editor");
        final String first = versionOf(ana);
        assertEquals(HttpStatus.OK, change(ana, Change.XML));
        assertEquals(HttpStatus.NO_CONTENT, save(ana, "Again", versionOf(ana)).getStatusCode());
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
    void aListenerThatNeverJoinedLosesTheConnectionWithTheAccess() throws Exception {
        share(bruno, "editor");
        final Browser listener = connect(bruno, "/topic/maps/" + mapId);
        listener.subscribe("/topic/maps/" + mapId + "/actions");
        open(ana);
        // It gets what the room sends without being in it.
        listener.await(m -> m.contains("\"presence\""));

        as(ana).delete("/api/restful/maps/" + mapId + "/collabs?email=" + bruno.getEmail());
        assertTrue(listener.closed.await(5, TimeUnit.SECONDS));
        assertTrue(listener.refused, "It is not to come back");
    }

    @Test
    void aTabThatLeftTheRoomLosesTheConnectionWithTheAccess() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = open(ana);
        final Browser brunoTab = open(bruno);
        // Leaving keeps the subscriptions to the map's topics.
        brunoTab.send("leave", "{}");
        anaTab.await(m -> m.contains("\"presence\"") && !m.contains("Bruno Test"));

        as(ana).delete("/api/restful/maps/" + mapId + "/collabs?email=" + bruno.getEmail());
        assertTrue(brunoTab.closed.await(5, TimeUnit.SECONDS));
    }

    @Test
    void aSuspendedAccountLosesTheConnectionsThatOnlyListen() throws Exception {
        share(bruno, "editor");
        final Browser listener = connect(bruno, "/topic/maps/" + mapId);
        open(ana);
        listener.await(m -> m.contains("\"presence\""));

        final var account = userService.getUserBy(bruno.getEmail());
        account.setSuspended(true);
        userService.updateUser(account);
        assertTrue(listener.closed.await(5, TimeUnit.SECONDS));
    }

    @Test
    void listenersOfAMapWithNobodyInTheRoomAreCheckedAgainFromTimeToTime() throws Exception {
        share(bruno, "editor");
        final Browser listener = connect(bruno, "/topic/maps/" + mapId);
        awaitListening(userService.getUserBy(bruno.getEmail()).getId());
        // By something that tells nobody.
        jdbc.update("delete from collaboration where mindmap_id = ? and role_id <> 0", mapNumber);
        mapRoomService.updateAllPermissions();
        assertTrue(listener.closed.await(5, TimeUnit.SECONDS));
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
    void aChangeThatDoesNotFitIsRefusedAndTheRestIsSaved() throws Exception {
        final StringBuilder xml = new StringBuilder("<map version=\"tango\"><topic central=\"true\" id=\"1\" text=\"c\">");
        for (int i = 2; i <= MapDocuments.MAX_TOPICS; i++) {
            xml.append("<topic order=\"").append(i - 2).append("\" id=\"").append(i).append("\" text=\"t\"/>");
        }
        liveMapStore.save(mapNumber, xml.append("</topic></map>").toString(), null, versionOf(ana));
        share(bruno, "editor");
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final long epoch = epochOf(brunoTab.joined);
        anaTab.send("action", action("a-1", 1, epoch, LiveMapTest.add(5000, 1)));
        anaTab.await(m -> m.contains("\"rejected\":true") && m.contains("\"reason\":\"size\""));
        anaTab.send("action", action("a-1", 2, epoch, LiveMapTest.text(1, "%3Cscript%3E")
                .replace("text=", "url=\\\"javascript:x()\\\" text=")));
        anaTab.await(m -> m.contains("\"rejected\":true") && m.contains("\"reason\":\"content\""));
        brunoTab.send("action", action("b-1", 1, epoch, LiveMapTest.text(1, "Of after")));
        anaTab.await(m -> m.contains("\"type\":\"saved\"") && m.contains("\"seq\":1"));
        assertTrue(savedXml().contains("Of after"));

        // Its answer was lost: it gets it again, and it is not played twice.
        brunoTab.await(m -> m.contains("Of after"));
        brunoTab.send("action", action("b-1", 1, epoch, LiveMapTest.text(1, "Of after")));
        assertTrue(brunoTab.await(m -> m.contains("Of after")).contains("\"seq\":1"));
    }

    @Test
    void whatEverybodyDidIsKeptWhenAnOldVersionTakesItsPlace() throws Exception {
        share(bruno, "editor");
        save(ana, "Second", "", new HttpHeaders());
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        anaTab.send("action", action("a-1", 1, epochOf(brunoTab.joined), LiveMapTest.text(1, "Last work")));
        brunoTab.await(m -> m.contains("Last work"));
        assertEquals(HttpStatus.NO_CONTENT, as(bruno).exchange("/api/restful/maps/" + mapId + "/history/"
                + history().getFirst(), HttpMethod.POST, new HttpEntity<>(new HttpHeaders()), String.class).getStatusCode());
        assertTrue(savedXml().contains("Biology"));
        assertTrue(isInHistory("Last work"));
    }

    private boolean isInHistory(String text) {
        return history().stream().anyMatch(id -> as(ana).getForEntity("/api/restful/maps/" + mapId + "/" + id
                + "/document/xml", String.class).getBody().contains(text));
    }

    @Test
    void aTabOfBeforeTheSharingDoesNotUndoWhatTheRestDid() throws Exception {
        share(bruno, "editor");
        final String before = versionOf(ana);
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final long epoch = epochOf(brunoTab.joined);
        brunoTab.send("action", action("b-1", 1, epoch, LiveMapTest.add(50, 1)));
        anaTab.await(m -> m.contains("addTopics"));
        // The last change is hers, so what the API saves has her account.
        anaTab.send("action", action("a-1", 1, epoch, LiveMapTest.text(1, "Of Ana")));
        anaTab.await(m -> m.contains("\"type\":\"saved\"") && m.contains("\"seq\":2"));
        brunoTab.send("leave", "{}");
        anaTab.await(m -> m.contains("live-ended"));

        assertEquals(HttpStatus.CONFLICT, save(ana, "Old tab", before).getStatusCode());
        assertTrue(savedXml().contains("id=\"50\""));
    }

    @Test
    void aMapWhoseLastEditorIsGoneIsStillSaved() throws Exception {
        share(bruno, "editor");
        jdbc.update("update mindmap set last_editor_id = 999999 where id = ?", mapNumber);
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
        jdbc.update("update mindmap set last_editor_id = 999999 where id = ?", mapNumber);
        jdbc.update("delete from mindmap_history where mindmap_id = ?", mapNumber);
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        anaTab.send("action", action("a-1", 1, epochOf(brunoTab.joined), LiveMapTest.text(1, "Live")));
        brunoTab.await(m -> m.contains("\"type\":\"saved\"") && m.contains("\"seq\":1"));
        assertTrue(savedXml().contains("Live"));
        assertEquals(1, history().size());
    }

    @Test
    void aSaveDoesNotPutBackWhoCanSeeTheMap() {
        final TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        jdbc.update("update mindmap set public = true where id = ?", mapNumber);
        transaction.executeWithoutResult(status -> {
            final Mindmap mindmap = mindmapManager.getMindmapById(mapNumber);
            // Meanwhile, its owner makes it private.
            final HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            assertEquals(HttpStatus.NO_CONTENT, CompletableFuture.supplyAsync(() -> as(ana).exchange(
                    "/api/restful/maps/" + mapId + "/publish", HttpMethod.PUT,
                    new HttpEntity<>("{\"isPublic\":false}", headers), String.class).getStatusCode()).join());
            // The save changes the content and not the row of the map, for which it would wait.
            mindmap.setUnzipXml(XML.getBytes(StandardCharsets.UTF_8));
            mindmapManager.updateMindmap(mindmap, false);
        });
        assertEquals(false, jdbc.queryForObject("select public from mindmap where id = ?", Boolean.class, mapNumber));
    }

    @Test
    void whatChangedAMapBehindItsRoomIsKeptInTheHistory() throws Exception {
        share(bruno, "editor");
        final String version = versionOf(ana);
        assertEquals(HttpStatus.NO_CONTENT, save(ana, "From outside", version).getStatusCode());
        liveMapStore.save(mapNumber, XML, null, version);
        assertTrue(isInHistory("From outside"));
    }

    @Test
    void aSuspendedAccountLeavesAtOnce() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final var account = userService.getUserBy(bruno.getEmail());
        account.setSuspended(true);
        userService.updateUser(account);
        assertTrue(brunoTab.closed.await(5, TimeUnit.SECONDS));
        assertTrue(brunoTab.refused, "It is not to come back");
        anaTab.await(m -> m.contains("\"presence\"") && !m.contains("Bruno Test"));
    }

    @Test
    void whoIsOnAMapIsCheckedAgainFromTimeToTime() throws Exception {
        share(bruno, "editor");
        open(ana);
        final Browser brunoTab = open(bruno);
        // By something that tells nobody.
        jdbc.update("delete from collaboration where mindmap_id = ? and role_id <> 0", mapNumber);
        mapRoomService.updateAllPermissions();
        assertTrue(brunoTab.closed.await(5, TimeUnit.SECONDS));
    }

    @Test
    void aCheckOfThePermissionsThatFailsIsTriedAgain() throws Exception {
        share(bruno, "editor");
        final Browser brunoTab = open(bruno);
        doThrow(new QueryTimeoutException("No answer")).doCallRealMethod()
                .when(mindmapService).findMembership(anyInt(), eq(mapNumber));
        share(bruno, "viewer");
        brunoTab.await(m -> m.contains("\"canEdit\":false"));
    }

    @Test
    void aNewRoleKeepsThePersonOnTheMapWithTheirStar() throws Exception {
        share(bruno, "viewer");
        final HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_PLAIN);
        final String starred = "/api/restful/maps/" + mapId + "/starred";
        as(bruno).exchange(starred, HttpMethod.PUT, new HttpEntity<>("true", headers), String.class);
        openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final AtomicReference<String> seenByOthers = new AtomicReference<>();
        doAnswer(call -> {
            // As another connection sees it while the mail is on its way.
            seenByOthers.set(CompletableFuture.supplyAsync(() -> String.valueOf(mindmapService
                    .findMembership(userService.getUserBy(bruno.getEmail()).getId(), mapNumber))).join());
            Thread.sleep(800);
            return null;
        }).when(mailerService).sendEmail(any(), eq(bruno.getEmail()), any(), any(), any());
        share(bruno, "editor");
        assertEquals("Optional[MapMembership[canEdit=true]]", seenByOthers.get());
        brunoTab.await(m -> m.contains("\"canEdit\":true") && !m.contains("\"canEdit\":false"));
        assertFalse(brunoTab.closed.await(500, TimeUnit.MILLISECONDS));
        assertEquals("true", as(bruno).getForEntity(starred, String.class).getBody());
    }

    @Test
    void aBrowserThatCouldNotBeAttendedConnectsAgain() throws Exception {
        share(bruno, "editor");
        doThrow(new QueryTimeoutException("No answer")).when(mindmapService).findMembership(anyInt(), eq(mapNumber));
        final Browser checked = connect(bruno, "/topic/maps/" + mapId);
        assertTrue(checked.closed.await(5, TimeUnit.SECONDS));
        assertFalse(checked.refused, "An ERROR frame is final for a browser");

        doCallRealMethod().when(mindmapService).findMembership(anyInt(), eq(mapNumber));
        doThrow(new QueryTimeoutException("No answer")).when(mindmapService).findSavedVersion(mapNumber);
        final Browser joining = connect(bruno, "/app/maps/" + mapId + "/room");
        assertTrue(joining.closed.await(5, TimeUnit.SECONDS));
        assertFalse(joining.refused);

        doCallRealMethod().when(mindmapService).findSavedVersion(mapNumber);
        assertTrue(open(bruno).joined.contains("Bruno Test"));
    }

    @Test
    void aBrowserThatAsksTooMuchIsRefused() throws Exception {
        final Browser browser = connect(ana, "/topic/maps/" + mapId);
        for (int i = 0; i < 70 && !browser.refused; i++) {
            try {
                browser.subscribe("/topic/maps/" + mapId);
            } catch (IllegalStateException | MessageDeliveryException e) {
                break;
            }
        }
        assertTrue(browser.closed.await(5, TimeUnit.SECONDS));
        assertTrue(browser.refused);
    }

    @Test
    void everybodyLeavesASharedMapThatIsDeleted() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        // As the jobs that archive the maps of an account do.
        jdbc.update("delete from mindmap where id = ?", mapNumber);
        anaTab.send("action", action("a-1", 1, epochOf(brunoTab.joined), LiveMapTest.text(1, "Lost")));
        assertTrue(anaTab.closed.await(5, TimeUnit.SECONDS));
        assertTrue(brunoTab.closed.await(5, TimeUnit.SECONDS));
        assertTrue(anaTab.refused && brunoTab.refused);
        assertFalse(liveMaps.sharedMaps().contains(mapId));
    }

    @Test
    void aSaveThatFailsIsTriedAgainLessAndLess() throws Exception {
        share(bruno, "editor");
        final Browser anaTab = openSharing(ana);
        final Browser brunoTab = openSharing(bruno);
        final AtomicInteger tries = new AtomicInteger();
        doAnswer(call -> {
            tries.incrementAndGet();
            throw new QueryTimeoutException("No answer");
        }).when(liveMapStore).save(eq(mapNumber), any(), any(), any());
        anaTab.send("action", action("a-1", 1, epochOf(brunoTab.joined), LiveMapTest.text(1, "At last")));
        brunoTab.await(m -> m.contains("At last"));
        Thread.sleep(3500);
        assertTrue(tries.get() >= 2 && tries.get() <= 3, "Tries: " + tries.get());
        doCallRealMethod().when(liveMapStore).save(eq(mapNumber), any(), any(), any());
        brunoTab.await(m -> m.contains("\"type\":\"saved\"") && m.contains("\"seq\":1"));
        assertTrue(savedXml().contains("At last"));
    }

    @Test
    void nobodyWaitsForeverForAMapThatIsBusy() throws Exception {
        final CountDownLatch busy = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final CompletableFuture<Void> other = CompletableFuture.runAsync(() -> {
            try {
                liveMaps.change(mapNumber, isShared -> {
                    busy.countDown();
                    try {
                        done.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(busy.await(5, TimeUnit.SECONDS));
        final long start = System.nanoTime();
        assertTrue(save(ana).is5xxServerError());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 15);
        done.countDown();
        other.join();
        assertEquals(HttpStatus.NO_CONTENT, save(ana));
    }

    @Test
    void onlyWhoSharesAMapSeesTheEmailsOfTheRest() {
        share(bruno, "viewer");
        jdbc.update("update mindmap set public = true where id = ?", mapNumber);
        final String collabs = "/api/restful/maps/" + mapId + "/collabs";
        final RestUser carla = user("Carla");
        assertEquals(HttpStatus.OK, as(carla).getForEntity("/api/restful/maps/" + mapId + "/document/xml",
                String.class).getStatusCode());
        final ResponseEntity<String> refused = as(carla).getForEntity(collabs, String.class);
        assertEquals(HttpStatus.FORBIDDEN, refused.getStatusCode());
        assertFalse(refused.getBody().contains(bruno.getEmail()));
        assertTrue(as(bruno).getForEntity(collabs, String.class).getBody().contains(ana.getEmail()));
        assertTrue(as(ana).getForEntity(collabs, String.class).getBody().contains(bruno.getEmail()));
    }

    @Test
    void theMessagesHaveTheirOwnThreads() {
        assertSame(context.getBean("clientInboundThreads"),
                context.getBean("clientInboundChannel", ExecutorSubscribableChannel.class).getExecutor());
        assertSame(context.getBean("clientOutboundThreads"),
                context.getBean("clientOutboundChannel", ExecutorSubscribableChannel.class).getExecutor());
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

    /** As the pages that can edit along with others. */
    private Browser openSharing(RestUser user, String... copyAndPosition) throws Exception {
        final Browser browser = connect(user, "/topic/maps/" + mapId);
        browser.subscribe("/topic/maps/" + mapId + "/actions");
        browser.subscribe("/topic/maps/" + mapId + "/activity");
        final StompHeaders headers = new StompHeaders();
        headers.setDestination("/app/maps/" + mapId + "/room");
        headers.set("shares", "true");
        if (copyAndPosition.length > 0) {
            headers.set("copy", copyAndPosition[0]);
            headers.set("position", copyAndPosition[1]);
        }
        browser.subscribe(headers);
        browser.joined = browser.await(m -> m.contains("\"idSlot\""));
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

    /** Until the subscription of the account to the map has been accepted. */
    private void awaitListening(int accountId) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!connections.accountsListening(mapNumber).contains(accountId)) {
            assertTrue(System.nanoTime() < deadline, "The subscription was not accepted");
            Thread.sleep(20);
        }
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
        /** With an ERROR frame. */
        private volatile boolean refused;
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
            final StompHeaders headers = new StompHeaders();
            headers.setDestination(destination);
            subscribe(headers);
        }

        void subscribe(StompHeaders subscription) {
            session.subscribe(subscription, new StompFrameHandler() {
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
        public void handleFrame(@NotNull StompHeaders headers, @Nullable Object payload) {
            refused = true;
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
