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

package com.wisemapping.service;

import org.jetbrains.annotations.NotNull;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Identifies the content of a map: the same content is the same version. The modification time does not
 * do for it: it has a precision of seconds, and also changes when the content does not.
 */
public final class MapVersion {
    /**
     * Tells a browser the version of the map it loads, or of the one it has just saved. The browser sends it
     * back with its next save, as the version that it edited.
     */
    public static final String HEADER = "X-Map-Version";

    private static final int LENGTH = 16;

    private MapVersion() {
    }

    @NotNull
    public static String of(@NotNull byte[] xml) {
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256").digest(xml);
            return HexFormat.of().formatHex(Arrays.copyOf(digest, LENGTH));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java platform has SHA-256", e);
        }
    }
}
