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

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An S3-compatible bucket, with only the calls that every one of them has: put, get, copy, delete and list. The
 * provider (DigitalOcean Spaces, AWS S3, R2, MinIO) is a matter of settings ({@link S3MapBucket}); a store of
 * another kind would be another implementation, and nothing else would change.
 */
public interface MapBucket {

    /** An object as it was read, with its metadata. */
    record StoredObject(@NotNull byte[] content, @NotNull Map<String, String> metadata) {
    }

    /** A key in a listing, with when it was written. */
    record Listed(@NotNull String key, @NotNull Instant lastModified) {
    }

    /** A page of a listing, and where the next one starts if there is one. */
    record Page(@NotNull List<Listed> keys, @NotNull Optional<String> next) {
    }

    /** Writes a new object; the provider refuses it if it arrives damaged. */
    void put(@NotNull String key, @NotNull byte[] content, @NotNull Map<String, String> metadata);

    /** The object, if there is one with that key. */
    @NotNull
    Optional<StoredObject> get(@NotNull String key);

    /** Copies an object within the bucket, with other metadata. */
    void copy(@NotNull String fromKey, @NotNull String toKey, @NotNull Map<String, String> metadata);

    /** Deletes the objects; those that are not there are ignored. */
    void delete(@NotNull Collection<String> keys);

    /** The keys under a prefix, in order, from after a key. */
    @NotNull
    Page list(@NotNull String prefix, @NotNull Optional<String> after, int limit);

    /** Whether the bucket answers, with the rights the API needs. */
    void check();
}
