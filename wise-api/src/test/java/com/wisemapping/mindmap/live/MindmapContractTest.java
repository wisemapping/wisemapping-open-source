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

package com.wisemapping.mindmap.live;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Java copy of the map does what the frontend's does. The cases are written by the frontend: maps, what
 * several people did to each, and the document after it. They come from
 * {@code packages/mindplot/test/contract} there ({@code yarn workspace @wisemapping/mindplot contract:update}),
 * and are copied here without changes: see "The map model has a copy in Java" in its CLAUDE.md.
 */
class MindmapContractTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Contract(@NotNull String source, @NotNull String start, @NotNull List<Step> steps) {
    }

    private record Step(@NotNull List<MapAction> actions, @NotNull String result) {
    }

    @TestFactory
    Stream<DynamicTest> doesTheSameAsTheFrontend() throws IOException {
        final Resource[] cases = new PathMatchingResourcePatternResolver()
                .getResources("classpath:mindmap-contract/*.json");
        assertTrue(cases.length > 0);
        return Arrays.stream(cases).map(file -> DynamicTest.dynamicTest(file.getFilename(),
                () -> check(JSON.readValue(file.getInputStream(), Contract.class))));
    }

    private static void check(@NotNull Contract contract) throws Exception {
        LiveMindmap mindmap = LiveMindmap.parse("sample", contract.source()).normalized();
        assertEquals(contract.start(), mindmap.toXml());
        for (final Step step : contract.steps()) {
            for (final MapAction action : step.actions()) {
                assertTrue(action.isConsistent(), () -> "Its type does not do that: " + action);
                mindmap = mindmap.play(action);
            }
            assertEquals(step.result(), mindmap.toXml());
            // Loaded again, it is the same.
            assertEquals(step.result(), LiveMindmap.parse("sample", step.result()).normalized().toXml());
        }
    }
}
