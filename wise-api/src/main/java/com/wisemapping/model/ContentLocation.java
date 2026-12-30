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


package com.wisemapping.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

/**
 * Where the content of a map and of its history is kept: the column {@code mindmap.content_store}. The storage key
 * of each row is what the content is read by; this is its summary, for the move of the maps to the bucket, the
 * administrators and the metrics.
 */
public enum ContentLocation {
    /** All in the database, as before the bucket. A null in the column, written by an older version, means this. */
    DATABASE,
    /** All in the bucket, the history included. The database copies may still be there, until they are released. */
    S3,
    /** Some of each: a map saved to the bucket whose older history has not moved yet. */
    MIXED;

    /** As the column has it. */
    @NotNull
    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    @NotNull
    public static Optional<ContentLocation> byCode(@Nullable String code) {
        if (code == null) {
            return Optional.empty();
        }
        for (ContentLocation location : values()) {
            if (location.code().equals(code)) {
                return Optional.of(location);
            }
        }
        return Optional.empty();
    }

    /** Where the content is, from whether the current one and the history are in the bucket. */
    @NotNull
    public static ContentLocation of(boolean currentInBucket, boolean historyInDatabase, boolean historyInBucket) {
        if (currentInBucket && !historyInDatabase) {
            return S3;
        }
        if (!currentInBucket && !historyInBucket) {
            return DATABASE;
        }
        return MIXED;
    }
}
