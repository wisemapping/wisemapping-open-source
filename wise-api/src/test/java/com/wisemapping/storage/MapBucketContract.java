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


package com.wisemapping.storage;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What every {@link MapBucket} does, whatever the provider: run on the bucket of the tests ({@link
 * FileSystemMapBucket}) and on a real S3 server ({@link S3MapBucketTest}), so that the first stands for the second.
 */
abstract class MapBucketContract {
    private static final String HASH = "0123456789abcdef0123456789abcdef";
    private final StorageKeys keys = new StorageKeys("contract-" + System.nanoTime());

    protected abstract MapBucket bucket();

    @Test
    void anObjectIsReadWithItsMetadata() {
        final String key = keys.create(HASH, ContentKind.CURRENT);
        bucket().put(key, bytes("map"), Map.of(ContentOrigin.MAP_HASH, HASH, ContentOrigin.MAP_ID, "7"));

        final MapBucket.StoredObject object = bucket().get(key).orElseThrow();
        assertArrayEquals(bytes("map"), object.content());
        assertEquals(HASH, object.metadata().get(ContentOrigin.MAP_HASH));
        assertEquals("7", object.metadata().get(ContentOrigin.MAP_ID));
    }

    @Test
    void aKeyWithoutObjectGivesNothing() {
        assertEquals(Optional.empty(), bucket().get(keys.create(HASH, ContentKind.CURRENT)));
    }

    @Test
    void aCopyHasTheContentAndItsOwnMetadata() {
        final String from = keys.create(HASH, ContentKind.CURRENT);
        final String to = keys.create(HASH, ContentKind.HISTORY);
        bucket().put(from, bytes("version"), Map.of(ContentOrigin.KIND, "current"));

        bucket().copy(from, to, Map.of(ContentOrigin.KIND, "history"));

        final MapBucket.StoredObject copy = bucket().get(to).orElseThrow();
        assertArrayEquals(bytes("version"), copy.content());
        assertEquals("history", copy.metadata().get(ContentOrigin.KIND));
        assertEquals("current", bucket().get(from).orElseThrow().metadata().get(ContentOrigin.KIND),
                "The original keeps its own");
    }

    @Test
    void deletingTakesTheObjectsAwayAndIgnoresTheMissingOnes() {
        final String kept = keys.create(HASH, ContentKind.CURRENT);
        final String deleted = keys.create(HASH, ContentKind.HISTORY);
        bucket().put(kept, bytes("a"), Map.of());
        bucket().put(deleted, bytes("b"), Map.of());

        bucket().delete(List.of(deleted, keys.create(HASH, ContentKind.HISTORY)));

        assertTrue(bucket().get(kept).isPresent());
        assertTrue(bucket().get(deleted).isEmpty());
    }

    @Test
    void aListingGoesThroughTheKeysInOrderPageByPage() {
        final List<String> written = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            final String key = keys.create(HASH, ContentKind.HISTORY);
            bucket().put(key, bytes("v" + i), Map.of());
            written.add(key);
        }
        final List<String> listed = new ArrayList<>();
        Optional<String> after = Optional.empty();
        do {
            final MapBucket.Page page = bucket().list(keys.root(), after, 2);
            page.keys().forEach(item -> listed.add(item.key()));
            assertTrue(page.keys().size() <= 2);
            after = page.next();
        } while (after.isPresent());

        assertEquals(written.stream().sorted().toList(), listed);
    }

    @Test
    void theBucketAnswers() {
        assertDoesNotThrow(() -> bucket().check());
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
