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

import com.wisemapping.model.MapHash;
import org.jetbrains.annotations.NotNull;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The keys of the objects: {@code <prefix>maps/<mapHash>/(current|history)/<yyyyMMdd'T'HHmmss'Z'>-<8 hex>.zip}. A
 * key is only made here, from the hash of the map and what the server draws, and one read from the database is
 * checked against this shape before it is used, so no key ever comes from a request.
 */
public final class StorageKeys {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final Pattern PREFIX = Pattern.compile("([A-Za-z0-9._-]+/)*");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String prefix;
    private final Pattern shape;
    private final Clock clock;

    public StorageKeys(@NotNull String prefix) {
        this(prefix, Clock.systemUTC());
    }

    StorageKeys(@NotNull String prefix, @NotNull Clock clock) {
        final String normalized = prefix.isEmpty() || prefix.endsWith("/") ? prefix : prefix + "/";
        if (!PREFIX.matcher(normalized).matches()) {
            throw new IllegalArgumentException("The prefix of the keys can only have letters, digits, '.', '_', '-' "
                    + "and '/' between folders: " + prefix);
        }
        this.prefix = normalized;
        this.shape = Pattern.compile(Pattern.quote(normalized) + "maps/(" + MapHash.REGEX
                + ")/(current|history)/\\d{8}T\\d{6}Z-[0-9a-f]{8}\\.zip");
        this.clock = clock;
    }

    /** Where every key is. */
    @NotNull
    public String root() {
        return prefix + "maps/";
    }

    /** A new key, never used before. */
    @NotNull
    public String create(@NotNull String mapHash, @NotNull ContentKind kind) {
        if (!MapHash.isValid(mapHash)) {
            throw new IllegalArgumentException("Not the hash of a map");
        }
        final byte[] random = new byte[4];
        RANDOM.nextBytes(random);
        return prefix + "maps/" + mapHash + "/" + kind.folder() + "/" + TIME.format(clock.instant()) + "-"
                + HexFormat.of().formatHex(random) + ".zip";
    }

    /** The hash of the map of a key, if it has the shape of the keys made here. */
    @NotNull
    public Optional<String> mapHashOf(@NotNull String key) {
        final Matcher matcher = shape.matcher(key);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** A key read from the database, checked before it is used. */
    @NotNull
    public String check(@NotNull String key) {
        if (mapHashOf(key).isEmpty()) {
            // Without the key: keys are only logged at debug.
            throw new IllegalArgumentException("Not a key of the content of a map");
        }
        return key;
    }
}
