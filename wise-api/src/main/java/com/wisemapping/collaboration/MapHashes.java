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

import com.wisemapping.service.MindmapService;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The hashes of the maps that are open. The browsers name a map by its hash and the rooms by its id, and
 * each cursor that moves needs one from the other: they are remembered, so as not to query them each time.
 */
@Component
public class MapHashes {
    private static final int REMEMBERED = 10_000;

    // Lazy: see StompSecurityInterceptor.
    @Autowired
    @Lazy
    @Qualifier("mindmapService")
    private MindmapService mindmapService;

    private final Map<String, Integer> ids = lastUsed();
    private final Map<Integer, String> hashes = lastUsed();

    /** The id of a map, queried: a map that is restored has the hash it had, and another id. */
    @NotNull
    Optional<Integer> findId(@NotNull String hash) {
        final Optional<Integer> id = mindmapService.findMapId(hash);
        id.ifPresent(found -> {
            ids.put(hash, found);
            hashes.put(found, hash);
        });
        return id;
    }

    /** The id of a map that somebody subscribed to before. */
    @NotNull
    Optional<Integer> idOf(@NotNull String hash) {
        final Integer id = ids.get(hash);
        return id != null ? Optional.of(id) : findId(hash);
    }

    /** Remembered after the map is deleted, to tell it to whoever has it open. */
    @NotNull
    Optional<String> hashOf(int mapId) {
        final String hash = hashes.get(mapId);
        if (hash != null) {
            return Optional.of(hash);
        }
        final Optional<String> found = mindmapService.findMapHash(mapId);
        found.ifPresent(value -> hashes.put(mapId, value));
        return found;
    }

    @NotNull
    private static <K, V> Map<K, V> lastUsed() {
        return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(@NotNull Map.Entry<K, V> eldest) {
                return size() > REMEMBERED;
            }
        });
    }
}
