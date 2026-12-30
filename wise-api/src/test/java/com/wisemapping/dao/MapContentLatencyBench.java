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
import com.wisemapping.storage.MapContentStore;
import jakarta.persistence.EntityManager;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How long opening and saving a map take through the repository, each in a transaction of its own as a request has
 * it, in the mode the environment gives (database, or a bucket). Not part of the build: it runs only with
 * {@code WM_BENCH=1}, named with {@code -Dtest=MapContentLatencyBench}, and appends its numbers to
 * {@code target/map-content-bench.txt}. {@code WM_BENCH_MODE} labels them.
 */
@SpringBootTest(classes = {AppConfig.class})
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "WM_BENCH", matches = "1")
class MapContentLatencyBench {
    private static final int MAPS = 300;
    private static final int WARM_UP = 60;
    private static final int TOPICS = 220;

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private MapContentStore store;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactions;

    @Test
    void openAndSave() throws Exception {
        final TransactionTemplate request = new TransactionTemplate(transactions);
        final Random random = new Random(42);
        final List<Integer> ids = request.execute(status -> {
            final Account owner = DaoTestSupport.persistAccount(entityManager, "bench");
            final List<Integer> result = new ArrayList<>();
            for (int i = 0; i < MAPS + WARM_UP; i++) {
                result.add(DaoTestSupport.persistMindmap(entityManager, owner, "bench " + i, false).getId());
            }
            return result;
        });
        assertTrue(ids != null && !ids.isEmpty());
        // The first save of each map gives it its real content, where new contents go.
        for (int id : ids) {
            save(request, id, mapXml(random, 0));
        }
        final int zipped = request.execute(status -> mindmapManager.getMindmapById(ids.getFirst()).getZippedXml().length);

        final long[] saves = new long[ids.size()];
        final long[] uncached = new long[ids.size()];
        final long[] cached = new long[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            final int id = ids.get(i);
            final String xml = mapXml(random, i + 1);
            saves[i] = time(() -> save(request, id, xml));
        }
        for (int i = 0; i < ids.size(); i++) {
            final int id = ids.get(i);
            store.clearCache();
            uncached[i] = time(() -> open(request, id));
            cached[i] = time(() -> open(request, id));
        }
        final String mode = System.getenv().getOrDefault("WM_BENCH_MODE", store.writesToBucket() ? "bucket" : "database");
        final StringBuilder report = new StringBuilder();
        report.append(String.format("%s: %d maps of %d bytes zipped (%d topics)%n", mode, MAPS, zipped, TOPICS));
        report.append(line(mode, "save", saves));
        report.append(line(mode, "open (not cached)", uncached));
        report.append(line(mode, "open (cached)", cached));
        System.out.print(report);
        Files.writeString(Path.of("target", "map-content-bench.txt"), report, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private void save(@NotNull TransactionTemplate request, int id, @NotNull String xml) {
        request.executeWithoutResult(status -> {
            final Mindmap map = mindmapManager.getMindmapById(id);
            try {
                map.setXmlStr(xml);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            map.setLastModificationTime(Calendar.getInstance());
            mindmapManager.updateMindmap(map, false);
        });
    }

    private void open(@NotNull TransactionTemplate request, int id) {
        final String xml = request.execute(status -> {
            try {
                return mindmapManager.getMindmapById(id).getXmlStr();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(xml != null && xml.startsWith("<map"));
    }

    /** A map as people write them: topics of a few words, in two levels. */
    @NotNull
    private static String mapXml(@NotNull Random random, int edit) {
        final String[] words = {"plan", "budget", "team", "launch", "review", "design", "users", "goals", "risk",
                "timeline", "research", "market", "sales", "support", "hiring", "roadmap", "metrics", "ideas"};
        final StringBuilder xml = new StringBuilder("<map name=\"bench\" version=\"tango\" theme=\"prism\">");
        xml.append("<topic central=\"true\" text=\"Edit ").append(edit).append("\" id=\"1\">");
        int id = 2;
        for (int main = 0; main < TOPICS / 11; main++) {
            xml.append("<topic position=\"").append(200 + main).append(",").append(-100 + main * 20)
                    .append("\" order=\"").append(main).append("\" text=\"")
                    .append(words[random.nextInt(words.length)]).append(' ').append(random.nextInt(1000))
                    .append("\" id=\"").append(id++).append("\">");
            for (int child = 0; child < 10; child++) {
                xml.append("<topic order=\"").append(child).append("\" text=\"")
                        .append(words[random.nextInt(words.length)]).append(' ')
                        .append(words[random.nextInt(words.length)]).append(' ').append(random.nextInt(100000))
                        .append("\" id=\"").append(id++).append("\"/>");
            }
            xml.append("</topic>");
        }
        return xml.append("</topic></map>").toString();
    }

    private static long time(@NotNull Runnable step) {
        final long start = System.nanoTime();
        step.run();
        return System.nanoTime() - start;
    }

    @NotNull
    private static String line(@NotNull String mode, @NotNull String op, long @NotNull [] all) {
        // Without the warm-up.
        final long[] sorted = Arrays.copyOfRange(all, WARM_UP, all.length);
        Arrays.sort(sorted);
        return String.format("  %-18s p50 %6.2f ms  p95 %6.2f ms  p99 %6.2f ms  max %6.2f ms%n", op,
                ms(sorted, 0.50), ms(sorted, 0.95), ms(sorted, 0.99), sorted[sorted.length - 1] / 1e6);
    }

    private static double ms(long @NotNull [] sorted, double quantile) {
        return sorted[Math.min(sorted.length - 1, (int) Math.ceil(quantile * sorted.length) - 1)] / 1e6;
    }
}
