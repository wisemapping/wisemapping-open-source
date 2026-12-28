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


package com.wisemapping.dao;

import com.wisemapping.config.AppConfig;
import com.wisemapping.model.Account;
import com.wisemapping.model.Mindmap;
import com.wisemapping.service.HistoryPurgeService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.wisemapping.dao.DaoTestSupport.daysAgo;
import static com.wisemapping.dao.DaoTestSupport.persistAccount;
import static com.wisemapping.dao.DaoTestSupport.persistHistory;
import static com.wisemapping.dao.DaoTestSupport.persistMindmap;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the cleanup of the history removes, with the periods of application.yml. */
@SpringBootTest(classes = {AppConfig.class})
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "app.batch.history-cleanup.enabled=true",
        "app.batch.history-cleanup.phase1-lower-boundary-years=2",
        "app.batch.history-cleanup.phase1-upper-boundary-years=1",
        "app.batch.history-cleanup.phase2-lower-boundary-years=1",
        "app.batch.history-cleanup.phase2-upper-boundary-years=0.5",
        "app.batch.history-cleanup.phase2-max-entries=4",
        "app.batch.history-cleanup.batch-size=1"
})
@Transactional
class HistoryPurgeIntegrationTest {
    private static final int VERSIONS = 6;

    @Autowired
    private HistoryPurgeService historyPurgeService;

    @Autowired
    private MindmapManager mindmapManager;

    @PersistenceContext
    private EntityManager entityManager;

    private Account creator;

    @BeforeEach
    void createAccount() {
        creator = persistAccount(entityManager, "history-purge");
    }

    @Test
    void aMapChangedInTheLastSixMonthsKeepsEverything() {
        final int mapId = mapChanged(150);
        historyPurgeService.purgeHistory();
        assertEquals(VERSIONS, versionsOf(mapId));
    }

    @Test
    void aMapOfSixMonthsToAYearKeepsTheLastFour() {
        final int mapId = mapChanged(270);
        final List<Integer> last = mindmapManager.getHistoryFrom(mapId).stream().limit(4)
                .map(history -> history.getId()).toList();
        historyPurgeService.purgeHistory();
        entityManager.clear();
        assertEquals(last, mindmapManager.getHistoryFrom(mapId).stream().map(history -> history.getId()).toList());
    }

    @Test
    void mapsOfOneToTwoYearsKeepNothingAndNoneIsSkipped() {
        final List<Integer> mapIds = List.of(mapChanged(400), mapChanged(500), mapChanged(600), mapChanged(700));
        assertEquals(4 * VERSIONS, historyPurgeService.purgeHistory());
        mapIds.forEach(mapId -> assertEquals(0, versionsOf(mapId)));
    }

    @Test
    void anOlderMapKeepsWhatItHas() {
        final int mapId = mapChanged(800);
        historyPurgeService.purgeHistory();
        assertEquals(VERSIONS, versionsOf(mapId));
    }

    private int mapChanged(int days) {
        final Mindmap result = persistMindmap(entityManager, creator, "Changed " + days + " days ago", false);
        result.setLastModificationTime(daysAgo(days));
        for (int i = 0; i < VERSIONS; i++) {
            persistHistory(entityManager, result, creator, i);
        }
        entityManager.flush();
        return result.getId();
    }

    private long versionsOf(int mapId) {
        entityManager.clear();
        return mindmapManager.getHistoryFrom(mapId).size();
    }
}
