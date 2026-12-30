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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What an object of the bucket says of itself, in its metadata: enough to know where it comes from without the
 * database. Plain text to anyone with the key of the bucket, so only ids, times and hashes: never an email, a name
 * or a title.
 *
 * @param mapId          the id of the map
 * @param mapHash        its hash, also in the key
 * @param creatorId      the account that created the map
 * @param editorId       the account whose save this is
 * @param savedAt        when it was saved; for a version of the history, when that version was
 * @param source         which path wrote it: {@code create}, {@code save}, {@code history}, {@code access}, {@code
 *                       migration}
 * @param contentVersion its {@link com.wisemapping.model.ContentVersion}, as the row has it
 */
public record ContentOrigin(int mapId, @NotNull String mapHash, @NotNull ContentKind kind, @Nullable Integer creatorId,
                            @Nullable Integer editorId, @NotNull Instant savedAt, @NotNull String source,
                            @NotNull String contentVersion) {

    /** The format of the content: 1 is the zip of the column. A later one, such as an encrypted one, gets 2. */
    public static final String FORMAT = "1";

    public static final String MAP_ID = "wm-map-id";
    public static final String MAP_HASH = "wm-map-hash";
    public static final String KIND = "wm-kind";
    public static final String CREATOR_ID = "wm-creator-id";
    public static final String EDITOR_ID = "wm-editor-id";
    public static final String SAVED_AT = "wm-saved-at";
    public static final String SOURCE = "wm-source";
    public static final String CONTENT_VERSION = "wm-content-version";
    public static final String FORMAT_KEY = "wm-format";
    public static final String API_VERSION = "wm-api-version";

    /** The same, as a version of the history. */
    @NotNull
    public ContentOrigin asHistory(@NotNull String source) {
        return new ContentOrigin(mapId, mapHash, ContentKind.HISTORY, creatorId, editorId, savedAt, source, contentVersion);
    }

    /** The metadata of the object, in a fixed order. */
    @NotNull
    public Map<String, String> metadata() {
        final Map<String, String> result = new LinkedHashMap<>();
        result.put(MAP_ID, Integer.toString(mapId));
        result.put(MAP_HASH, mapHash);
        result.put(KIND, kind.folder());
        if (creatorId != null) {
            result.put(CREATOR_ID, Integer.toString(creatorId));
        }
        if (editorId != null) {
            result.put(EDITOR_ID, Integer.toString(editorId));
        }
        result.put(SAVED_AT, savedAt.truncatedTo(ChronoUnit.SECONDS).toString());
        result.put(SOURCE, source);
        result.put(CONTENT_VERSION, contentVersion);
        result.put(FORMAT_KEY, FORMAT);
        result.put(API_VERSION, apiVersion());
        return result;
    }

    @NotNull
    private static String apiVersion() {
        final String version = ContentOrigin.class.getPackage().getImplementationVersion();
        return version == null ? "unknown" : version;
    }
}
