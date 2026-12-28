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

import com.wisemapping.dao.InactiveMindmapManager;
import com.wisemapping.dao.MindmapManager;
import com.wisemapping.dao.UserManager;
import com.wisemapping.model.Account;
import com.wisemapping.model.Mindmap;
import com.wisemapping.model.SpamStrategyType;
import com.wisemapping.service.spam.SpamDetectionResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** What each scheduled job counts for the maps it goes through. */
@ExtendWith(MockitoExtension.class)
class ScheduledJobsMetricsTest {

    @Mock
    private MindmapManager mindmapManager;

    @Mock
    private UserManager userManager;

    @Mock
    private InactiveMindmapManager inactiveMindmapManager;

    @Mock
    private SpamDetectionService spamDetectionService;

    @Mock
    private TransactionTemplate transactionTemplate;

    private SimpleMeterRegistry meterRegistry;
    private MetricsService metricsService;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        metricsService = new MetricsService();
        ReflectionTestUtils.setField(metricsService, "meterRegistry", meterRegistry);
        ReflectionTestUtils.setField(metricsService, "telemetryEnabled", true);

        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation ->
                invocation.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
    }

    @Test
    void nothingIsCountedWithoutTelemetry() {
        ReflectionTestUtils.setField(metricsService, "telemetryEnabled", false);

        metricsService.trackJobMapProcessed("spam_detection", "clean");

        assertEquals(Map.of(), countsOf("spam_detection"));
    }

    @Test
    void spamDetection() throws Exception {
        final Mindmap clean = map(1);
        final Mindmap spam = map(2);
        final Mindmap broken = map(3);
        final Mindmap notSaved = map(4);
        when(mindmapManager.findMindmapIdsNeedingSpamDetection(any(), anyInt(), eq(Integer.MAX_VALUE), anyInt()))
                .thenReturn(List.of(5, 4, 3, 2, 1)); // 5 was deleted since
        when(spamDetectionService.detectSpam(clean, "batch_scan")).thenReturn(SpamDetectionResult.notSpam());
        when(spamDetectionService.detectSpam(spam, "batch_scan"))
                .thenReturn(SpamDetectionResult.spam("Spam", "Details", SpamStrategyType.CONTACT_INFO));
        when(spamDetectionService.detectSpam(broken, "batch_scan")).thenThrow(new IllegalStateException("broken"));
        when(spamDetectionService.detectSpam(notSaved, "batch_scan")).thenReturn(SpamDetectionResult.notSpam());
        lenient().doThrow(new IllegalStateException("not saved")).when(mindmapManager)
                .updateMindmapSpamInfo(argThat(info -> info != null && info.getMindmapId() == 4));

        final SpamDetectionBatchService service = new SpamDetectionBatchService();
        inject(service);
        ReflectionTestUtils.setField(service, "spamDetectionService", spamDetectionService);
        ReflectionTestUtils.setField(service, "transactionTemplate", transactionTemplate);
        ReflectionTestUtils.setField(service, "batchSize", 10);
        service.processPublicMapsSpamDetection();

        assertEquals(Map.of("clean", 1, "spam", 1, "failed", 2), countsOf("spam_detection"));
    }

    @Test
    void historyCleanup() {
        lastModified(1, 18);
        lastModified(2, 9);
        lastModified(3, 1);
        when(mindmapManager.getMindmapIdsWithHistory(anyInt(), anyInt())).thenReturn(List.of(1, 2, 3, 4)); // 4 has no date

        historyPurgeService().purgeHistory();

        assertEquals(Map.of("history_removed", 1, "history_limited", 1, "skipped", 2), countsOf("history_cleanup"));
    }

    @Test
    void historyCleanupThatStopsHalfway() {
        lastModified(1, 18);
        when(mindmapManager.getMindmapIdsWithHistory(anyInt(), anyInt())).thenReturn(List.of(1, 2, 3));
        when(mindmapManager.getMindmapLastModificationTime(2)).thenThrow(new IllegalStateException("broken"));

        final HistoryPurgeService service = historyPurgeService();
        assertThrows(RuntimeException.class, service::purgeHistory);

        assertEquals(Map.of("history_removed", 1, "failed", 1), countsOf("history_cleanup"));
    }

    @Test
    void inactiveMindmapMigration() throws Exception {
        map(1);
        final Mindmap broken = map(2);
        lenient().doThrow(new IllegalStateException("broken")).when(mindmapManager).removeMindmap(broken);

        migrationService(false).processInactiveMindmapMigration();

        assertEquals(Map.of("migrated", 1, "failed", 1), countsOf("inactive_mindmap_migration"));
    }

    @Test
    void inactiveMindmapMigrationInDryRun() throws Exception {
        map(1);
        map(2);

        migrationService(true).processInactiveMindmapMigration();

        assertEquals(Map.of("dry_run", 2), countsOf("inactive_mindmap_migration"));
    }

    private HistoryPurgeService historyPurgeService() {
        final HistoryPurgeService service = new HistoryPurgeService();
        inject(service);
        ReflectionTestUtils.setField(service, "phase1LowerBoundaryYears", 2);
        ReflectionTestUtils.setField(service, "phase1UpperBoundaryYears", 1);
        ReflectionTestUtils.setField(service, "phase2LowerBoundaryYears", 1);
        ReflectionTestUtils.setField(service, "phase2UpperBoundaryYears", 0.5);
        ReflectionTestUtils.setField(service, "phase2MaxEntries", 4);
        ReflectionTestUtils.setField(service, "batchSize", 10);
        return service;
    }

    /** With one suspended user, whose maps are 1, 2 and 3, the last one deleted since. */
    private InactiveMindmapMigrationService migrationService(boolean dryRun) {
        final Account user = new Account();
        user.setId(1);
        final Calendar suspended = Calendar.getInstance();
        suspended.add(Calendar.MONTH, -2);
        user.setSuspendedDate(suspended);
        when(userManager.findUsersSuspendedForInactivity(0, 10)).thenReturn(List.of(user));
        when(mindmapManager.findMindmapIdsByCreator(1, Integer.MIN_VALUE, 10)).thenReturn(List.of(1, 2, 3));

        final InactiveMindmapMigrationService service = new InactiveMindmapMigrationService();
        inject(service);
        ReflectionTestUtils.setField(service, "userManager", userManager);
        ReflectionTestUtils.setField(service, "inactiveMindmapManager", inactiveMindmapManager);
        ReflectionTestUtils.setField(service, "transactionTemplate", transactionTemplate);
        ReflectionTestUtils.setField(service, "batchSize", 10);
        ReflectionTestUtils.setField(service, "mindmapBatchSize", 10);
        ReflectionTestUtils.setField(service, "minimumSuspensionDays", 30);
        ReflectionTestUtils.setField(service, "dryRun", dryRun);
        return service;
    }

    private void inject(Object service) {
        ReflectionTestUtils.setField(service, "mindmapManager", mindmapManager);
        ReflectionTestUtils.setField(service, "metricsService", metricsService);
        ReflectionTestUtils.setField(service, "enabled", true);
    }

    private Mindmap map(int id) throws Exception {
        final Mindmap mindmap = new Mindmap();
        mindmap.setId(id);
        mindmap.setTitle("Map " + id);
        mindmap.setXmlStr("<map><topic text=\"Topic\"/></map>");
        lenient().when(mindmapManager.getMindmapById(id)).thenReturn(mindmap);
        return mindmap;
    }

    private void lastModified(int id, int monthsAgo) {
        final Calendar date = Calendar.getInstance();
        date.add(Calendar.MONTH, -monthsAgo);
        when(mindmapManager.getMindmapLastModificationTime(id)).thenReturn(date);
    }

    private Map<String, Integer> countsOf(String job) {
        return meterRegistry.find("wisemapping.api.jobs.maps.processed").tag("job", job).counters().stream()
                .collect(Collectors.toMap(counter -> counter.getId().getTag("result"), counter -> (int) counter.count()));
    }
}
