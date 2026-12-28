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
import com.wisemapping.util.ZipUtils;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;
import java.util.stream.IntStream;

import static com.wisemapping.dao.DaoTestSupport.persistAccount;
import static com.wisemapping.dao.DaoTestSupport.persistMindmap;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which versions of a map its history keeps, when the editor saves by itself. */
@SpringBootTest(classes = {AppConfig.class})
@ActiveProfiles("test")
@Transactional
class MapHistoryPolicyIntegrationTest {
    private static final int DAY = 24 * 60;

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private EntityManager entityManager;

    @Test
    void whileAMapIsEditedOneVersionEveryTenMinutesIsKept() {
        assertEquals(List.of("30", "20", "10", "0"), keptAfterSavesAt(IntStream.rangeClosed(0, 35).toArray()));
    }

    @Test
    void howAShortSessionLeftTheMapIsKept() {
        assertEquals(List.of("5", "0"), keptAfterSavesAt(0, 1, 2, 3, 4, 5, DAY));
    }

    @Test
    void howALongSessionLeftTheMapIsKept() {
        assertEquals(List.of("15", "10", "0"), keptAfterSavesAt(0, 5, 10, 11, 12, 13, 14, 15, DAY));
    }

    @Test
    void aPauseShorterThanTheIntervalAddsNothing() {
        assertEquals(List.of("0"), keptAfterSavesAt(0, 1, 9));
    }

    @Test
    void aPauseOfTheIntervalEndsTheSession() {
        assertEquals(List.of("1", "0"), keptAfterSavesAt(0, 1, 11));
    }

    /** The minutes of the versions kept, the last one first, without the one that the map had before. */
    @NotNull
    private List<String> keptAfterSavesAt(@NotNull int... minutes) {
        final Account owner = persistAccount(entityManager, "history-policy");
        final int mapId = persistMindmap(entityManager, owner, "history policy", false).getId();
        entityManager.flush();
        // Later than the creation of the map, so that its first version ends a session.
        final Calendar start = Calendar.getInstance();
        start.add(Calendar.DAY_OF_MONTH, 1);
        for (final int minute : minutes) {
            save(mapId, start, minute);
        }
        final List<String> kept = mindmapManager.getHistoryFrom(mapId).stream()
                .map(history -> textOf(history.getZippedXml())).toList();
        return kept.subList(0, kept.size() - 1);
    }

    private void save(int mapId, @NotNull Calendar start, int minute) {
        final Mindmap mindmap = mindmapManager.reloadMindmap(mapId);
        final Calendar savedAt = (Calendar) start.clone();
        savedAt.add(Calendar.MINUTE, minute);
        mindmap.setUnzipXml(("<map name=\"1\" version=\"tango\"><topic central=\"true\" text=\"" + minute
                + "\" id=\"1\"/></map>").getBytes(StandardCharsets.UTF_8));
        mindmap.setLastModificationTime(savedAt);
        mindmapManager.updateMindmap(mindmap, false);
        entityManager.flush();
    }

    @NotNull
    private static String textOf(@NotNull byte[] zippedXml) {
        try {
            return new String(ZipUtils.zipToBytes(zippedXml), StandardCharsets.UTF_8)
                    .replaceAll("(?s).* text=\"([^\"]*)\".*", "$1");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
