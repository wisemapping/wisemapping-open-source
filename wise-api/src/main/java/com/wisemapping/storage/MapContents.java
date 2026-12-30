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

/**
 * How the entities read a content kept in the bucket. They are not beans, and a merge copies only what is persisted,
 * so they reach the store of the running API here rather than through a reference of their own.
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
     * @param column what the row still has in the column, given when the object can not be read
     */
    @NotNull
    public static byte[] read(@NotNull String storageKey, @NotNull String contentVersion, @NotNull byte[] column) {
        final MapContentStore current = store;
        if (current == null) {
            throw new IllegalStateException("The content of a map is in a bucket, and the API has none set up "
                    + "(app.storage.s3)");
        }
        return current.read(storageKey, contentVersion, column);
    }
}
