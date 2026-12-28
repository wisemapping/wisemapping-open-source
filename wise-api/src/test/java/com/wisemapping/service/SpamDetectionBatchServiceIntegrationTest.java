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

package com.wisemapping.service;

import com.wisemapping.config.AppConfig;
import com.wisemapping.dao.MindmapManager;
import com.wisemapping.model.Account;
import com.wisemapping.model.AuthenticationType;
import com.wisemapping.model.Collaboration;
import com.wisemapping.model.CollaborationRole;
import com.wisemapping.model.Mindmap;
import com.wisemapping.model.MindmapSpamInfo;
import com.wisemapping.model.SpamStrategyType;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the spam batch against the database the way the scheduler does: outside any transaction, so each map's
 * lazy XML must still load and each result must be stored. Not {@code @Transactional} on purpose, since a test
 * transaction would keep a session open and hide lazy-loading failures; the rows are committed and removed.
 */
@SpringBootTest(classes = {AppConfig.class}, properties = {"app.batch.spam-detection.enabled=true",
        "logging.level.com.wisemapping.service=DEBUG"})
@ActiveProfiles("test")
class SpamDetectionBatchServiceIntegrationTest {

    @Autowired
    private SpamDetectionBatchService batchService;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private MindmapManager mindmapManager;

    private final List<Integer> mapIds = new ArrayList<>();
    private Integer accountId;

    @Test
    void scansPublicAndAutomaticallyMarkedMapsOutsideATransaction() {
        final int[] ids = transactionTemplate.execute(status -> {
            final Account owner = account();
            final Mindmap study = map(owner, true, "Photosynthesis", "<topic central=\"true\" text=\"Photosynthesis\" id=\"1\">"
                    + "<topic position=\"200,-100\" text=\"Light reactions\" id=\"2\"/>"
                    + "<topic position=\"200,0\" text=\"Calvin cycle\" id=\"3\"/>"
                    + "<topic position=\"200,100\" text=\"Chlorophyll absorbs light\" id=\"4\"/>"
                    + "<topic position=\"-200,-100\" text=\"Glucose and oxygen\" id=\"5\"/>"
                    + "<topic position=\"-200,0\" text=\"Exam review questions\" id=\"6\"/>"
                    + "<topic position=\"-200,100\" text=\"Stomata and water\" id=\"7\"/></topic>");
            final Mindmap oneTopic = map(owner, true, "bestcasinobonus", "<topic central=\"true\" text=\"bestcasinobonus\" id=\"1\"/>");
            final Mindmap markedByRule = map(owner, false, "Cell biology", "<topic central=\"true\" text=\"Cell biology\" id=\"1\">"
                    + "<topic position=\"200,-100\" text=\"Nucleus and DNA\" id=\"2\"/>"
                    + "<topic position=\"200,0\" text=\"Mitochondria and energy\" id=\"3\"/>"
                    + "<topic position=\"200,100\" text=\"Cell membrane transport\" id=\"4\"/>"
                    + "<topic position=\"-200,-100\" text=\"Ribosomes make proteins\" id=\"5\"/>"
                    + "<topic position=\"-200,0\" text=\"Class notes for the test\" id=\"6\"/></topic>");
            final MindmapSpamInfo oldMark = new MindmapSpamInfo(markedByRule);
            oldMark.setSpamDetected(true);
            oldMark.setSpamTypeCode(SpamStrategyType.KEYWORD_PATTERN);
            oldMark.setSpamDetectionVersion(1);
            markedByRule.setSpamInfo(oldMark);
            entityManager.merge(markedByRule);
            entityManager.flush();
            return new int[]{study.getId(), oneTopic.getId(), markedByRule.getId()};
        });

        batchService.processPublicMapsSpamDetection();

        final int version = batchService.getCurrentSpamDetectionVersion();
        transactionTemplate.executeWithoutResult(status -> {
            final MindmapSpamInfo study = entityManager.find(MindmapSpamInfo.class, ids[0]);
            assertNotNull(study, "the public study map must have been scanned (its XML loaded)");
            assertEquals(version, study.getSpamDetectionVersion());
            assertFalse(study.isSpamDetected(), "a study map with real content is not spam");

            final MindmapSpamInfo oneTopic = entityManager.find(MindmapSpamInfo.class, ids[1]);
            assertNotNull(oneTopic, "the public one-topic map must have been scanned");
            assertEquals(version, oneTopic.getSpamDetectionVersion());
            assertTrue(oneTopic.isSpamDetected(), "a public map with a single topic is classified as spam");
            assertEquals(SpamStrategyType.NLP_CLASSIFIER, oneTopic.getSpamTypeCode());

            final MindmapSpamInfo cleared = entityManager.find(MindmapSpamInfo.class, ids[2]);
            assertEquals(version, cleared.getSpamDetectionVersion(), "a private map marked by an old rule must be rescanned");
            assertFalse(cleared.isSpamDetected(), "the new model clears the old rule's mark");
            assertFalse(entityManager.find(Mindmap.class, ids[2]).isPublic(), "a cleared map stays private");
        });

        // Stored results take the maps out of the queue, so the next run does not scan them again.
        final Calendar cutoff = Calendar.getInstance();
        cutoff.add(Calendar.DAY_OF_MONTH, -1);
        final List<Integer> pending = mindmapManager.findMindmapIdsNeedingSpamDetection(cutoff, version, Integer.MAX_VALUE, 500);
        for (int id : ids) {
            assertFalse(pending.contains(id), "map " + id + " was scanned and must not be selected again");
        }
    }

    @AfterEach
    void removeRows() {
        transactionTemplate.executeWithoutResult(status -> {
            for (Integer id : mapIds) {
                final Mindmap map = entityManager.find(Mindmap.class, id);
                if (map != null) {
                    entityManager.remove(map);
                }
            }
            if (accountId != null) {
                final Account account = entityManager.find(Account.class, accountId);
                if (account != null) {
                    entityManager.remove(account);
                }
            }
        });
    }

    @NotNull
    private Account account() {
        final Account account = new Account();
        account.setEmail("spam-batch-" + UUID.randomUUID() + "@example.com");
        account.setFirstname("Batch");
        account.setLastname("Test");
        account.setPassword("batchTestPassword123");
        account.setAuthenticationType(AuthenticationType.DATABASE);
        account.setCreationDate(Calendar.getInstance());
        account.setActivationDate(Calendar.getInstance());
        entityManager.persist(account);
        accountId = account.getId();
        return account;
    }

    @NotNull
    private Mindmap map(@NotNull Account owner, boolean isPublic, @NotNull String title, @NotNull String topics) {
        final Mindmap map = new Mindmap();
        map.setTitle(title);
        map.setCreator(owner);
        map.setLastEditor(owner);
        map.setPublic(isPublic);
        map.setCreationTime(Calendar.getInstance());
        map.setLastModificationTime(Calendar.getInstance());
        try {
            map.setXmlStr("<map name=\"1\" version=\"tango\">" + topics + "</map>");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        entityManager.persist(map);
        entityManager.persist(new Collaboration(CollaborationRole.OWNER, owner, map));
        entityManager.flush();
        mapIds.add(map.getId());
        return map;
    }
}
