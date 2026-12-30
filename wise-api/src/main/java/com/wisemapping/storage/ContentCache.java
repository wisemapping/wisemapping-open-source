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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The contents read from the bucket, the last used first, up to a size in bytes. A key always has the same content,
 * so nothing here is ever out of date.
 */
final class ContentCache {
    private final long maxBytes;
    private final LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>(256, 0.75f, true);
    private long bytes;

    ContentCache(long maxBytes) {
        this.maxBytes = maxBytes;
    }

    @Nullable
    synchronized byte[] get(@NotNull String key) {
        return entries.get(key);
    }

    synchronized void put(@NotNull String key, @NotNull byte[] content) {
        if (content.length > maxBytes) {
            return;
        }
        final byte[] previous = entries.put(key, content);
        bytes += content.length - (previous == null ? 0 : previous.length);
        final Iterator<Map.Entry<String, byte[]>> oldest = entries.entrySet().iterator();
        while (bytes > maxBytes && oldest.hasNext()) {
            bytes -= oldest.next().getValue().length;
            oldest.remove();
        }
    }

    synchronized void clear() {
        entries.clear();
        bytes = 0;
    }

    synchronized void remove(@NotNull String key) {
        final byte[] removed = entries.remove(key);
        if (removed != null) {
            bytes -= removed.length;
        }
    }
}
