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

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * What a map is known by outside the API: 128 random bits, in lowercase hexadecimal. It is not worked out
 * from the id of the map, so neither the id nor the hash of another map can be guessed from it.
 */
public final class MapHash {
    public static final String REGEX = "[0-9a-f]{32}";
    private static final Pattern PATTERN = Pattern.compile(REGEX);
    private static final int BYTES = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private MapHash() {
    }

    @NotNull
    public static String create() {
        final byte[] bytes = new byte[BYTES];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static boolean isValid(@Nullable String value) {
        return value != null && PATTERN.matcher(value).matches();
    }
}
