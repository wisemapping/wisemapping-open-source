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

import org.jetbrains.annotations.Nullable;

import java.util.regex.Pattern;

/**
 * Tells which was the last action of an editor that a save includes, as {@code copy:number}. Whoever has
 * applied later ones waits for the next save, instead of going back.
 */
public final class ActionMark {
    /** Comes with a save, and is passed on to the room. */
    public static final String HEADER = "X-Map-Action";

    private static final Pattern COPY = Pattern.compile("[A-Za-z0-9-]{1,40}");
    private static final Pattern MARK = Pattern.compile(COPY.pattern() + ":\\d{1,12}");

    private ActionMark() {
    }

    /** The mark, or null when it is missing or is not one: it ends up in the browsers of the rest. */
    @Nullable
    public static String parse(@Nullable String value) {
        return value != null && MARK.matcher(value).matches() ? value : null;
    }

    static boolean isCopy(@Nullable String value) {
        return value != null && COPY.matcher(value).matches();
    }
}
