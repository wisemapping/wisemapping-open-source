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

import java.util.function.Supplier;

/**
 * How an entity reads a content kept in the bucket: with the reader that {@link MapContentBinding} gave it when it
 * was loaded, or else with the store of the running API. Entities are not beans, and a merge copies only what is
 * persisted, so one that was never loaded, such as a map restored from the archive, has no reader of its own.
 */
public final class MapContents {
    private static volatile MapContentStore store;

    private MapContents() {
    }

    static void use(@NotNull MapContentStore value) {
        store = value;
    }

    /**
     * The content of an object, checked against the version that its row says it has.
     *
     * @param bound  the reader of the entity, if it has one
     * @param column what the row still has in the column, only read when the object can not be
     */
    @NotNull
    public static byte[] read(@Nullable ContentReader bound, @NotNull String storageKey,
                              @NotNull String contentVersion, @NotNull Supplier<byte[]> column) {
        final ContentReader reader = bound != null ? bound : store;
        if (reader == null) {
            throw new IllegalStateException("The content of a map is in a bucket, and the API has none set up "
                    + "(app.storage.s3)");
        }
        return reader.read(storageKey, contentVersion, column);
    }
}
