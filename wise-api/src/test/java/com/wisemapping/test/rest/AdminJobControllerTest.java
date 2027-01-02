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
import com.wisemapping.dao.BatchJobRunManager;
import com.wisemapping.model.BatchJobRun;
import com.wisemapping.model.BatchJobRun.Status;
import com.wisemapping.model.BatchJobRun.Trigger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.util.Calendar;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The scheduled jobs in the admin API. The test profile disables them all but the ones enabled here. */
@SpringBootTest(classes = {AppConfig.class}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.batch.spam-detection.enabled=true"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AdminJobControllerTest {
    private static final String JOBS = "/api/restful/admin/jobs";

    @LocalServerPort
    private int port;

    @Autowired
    private BatchJobRunManager runs;

    private TestRestTemplate admin;
    private TestRestTemplate user;

    @BeforeEach
    void setUp() {
        final TestRestTemplate template = new TestRestTemplate("http://localhost:" + port + "/");
        admin = template.withBasicAuth("admin@wisemapping.org", "testAdmin123");
        user = template.withBasicAuth("test@wisemapping.org", "password");
    }

    @Test
    void onlyForAdministrators() {
        assertTrue(user.getForEntity(JOBS, String.class).getStatusCode().is4xxClientError());
        assertTrue(user.getForEntity(JOBS + "/runs", String.class).getStatusCode().is4xxClientError());
        assertTrue(user.postForEntity(JOBS + "/spam-detection/runs", null, String.class).getStatusCode()
                .is4xxClientError());
    }

    @Test
    void listsTheJobsWithTheirSchedule() throws Exception {
        final JsonNode jobs = json(admin.getForEntity(JOBS, String.class), HttpStatus.OK);

        assertEquals(9, jobs.size());
        assertEquals("spam-detection", jobs.get(0).get("id").asText());
        assertTrue(jobs.get(0).get("enabled").asBoolean());
        assertTrue(jobs.get(0).hasNonNull("nextRun"));
        assertFalse(jobs.get(1).get("enabled").asBoolean());
        assertFalse(jobs.get(1).has("nextRun"), "A disabled job has no next run");
    }

    @Test
    void startsAJobAndRecordsIt() throws Exception {
        final JsonNode started = json(admin.postForEntity(JOBS + "/spam-detection/runs", null, String.class),
                HttpStatus.ACCEPTED);
        // It can have started, or even finished, by the time it is answered.
        assertNotEquals("FAILED", started.get("status").asText(), started::toString);

        final JsonNode run = waitUntilFinished();

        assertEquals(started.get("id").asInt(), run.get("id").asInt());
        assertEquals("SUCCEEDED", run.get("status").asText(), run::toString);
        assertEquals("MANUAL", run.get("trigger").asText());
        assertTrue(run.hasNonNull("startedAt"));
        assertTrue(run.hasNonNull("durationMs"));
        assertTrue(run.hasNonNull("itemsProcessed"));
        assertTrue(run.hasNonNull("itemsChanged"));
        final JsonNode others = json(admin.getForEntity(JOBS + "/runs?jobId=history-cleanup", String.class),
                HttpStatus.OK);
        assertEquals(0, others.get("totalElements").asInt());
    }

    @Test
    void refusesADisabledJobAndAnUnknownOne() throws Exception {
        json(admin.postForEntity(JOBS + "/history-cleanup/runs", null, String.class), HttpStatus.CONFLICT);
        json(admin.postForEntity(JOBS + "/no-such-job/runs", null, String.class), HttpStatus.BAD_REQUEST);
    }

    @Test
    void closesTheRunsThatAStopOfTheServerCut() {
        final BatchJobRun cut = new BatchJobRun("inactive-user-suspension", Trigger.SCHEDULE);
        cut.start();
        final Integer id = runs.save(cut).getId();
        final Calendar later = Calendar.getInstance();
        later.add(Calendar.MINUTE, 1);

        assertTrue(runs.interruptUnfinished(later) >= 1);

        final BatchJobRun closed = runs.findLast("inactive-user-suspension").orElseThrow();
        assertEquals(id, closed.getId());
        assertEquals(Status.INTERRUPTED, closed.getStatus());
    }

    @Test
    void closesTheLostRunsExceptThoseOfThisServer() {
        final Integer own = runs.save(new BatchJobRun("spam-user-suspension", Trigger.MANUAL)).getId();
        final BatchJobRun started = new BatchJobRun("inactive-mindmap-migration", Trigger.SCHEDULE);
        started.start();
        final Integer lost = runs.save(started).getId();
        final Calendar later = Calendar.getInstance();
        later.add(Calendar.MINUTE, 1);

        assertTrue(runs.interruptUnfinished(later, Set.of(own)) >= 1);

        final BatchJobRun kept = runs.findLast("spam-user-suspension").orElseThrow();
        assertEquals(own, kept.getId());
        assertEquals(Status.QUEUED, kept.getStatus());
        final BatchJobRun closed = runs.findLast("inactive-mindmap-migration").orElseThrow();
        assertEquals(lost, closed.getId());
        assertEquals(Status.INTERRUPTED, closed.getStatus());

        runs.interruptUnfinished(later, Set.of());
        assertEquals(Status.INTERRUPTED, runs.findLast("spam-user-suspension").orElseThrow().getStatus());
    }

    private JsonNode waitUntilFinished() throws Exception {
        for (int i = 0; i < 100; i++) {
            final JsonNode run = json(admin.getForEntity(JOBS + "/runs?jobId=spam-detection", String.class),
                    HttpStatus.OK).get("data").get(0);
            if (run.has("durationMs")) {
                return run;
            }
            Thread.sleep(100);
        }
        return fail("The job did not finish");
    }

    private static JsonNode json(ResponseEntity<String> response, HttpStatus expected) throws Exception {
        assertEquals(expected, response.getStatusCode(), response::getBody);
        return new ObjectMapper().readTree(response.getBody());
    }
}
