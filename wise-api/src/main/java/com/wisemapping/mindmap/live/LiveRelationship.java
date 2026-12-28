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

package com.wisemapping.mindmap.live;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** A line between two topics: RelationshipModel.ts. */
record LiveRelationship(long from, long to, @Nullable Point sourcePoint, @Nullable Point targetPoint,
                        boolean startArrow, boolean endArrow, @Nullable String color, @NotNull String style) {

    record Point(long x, long y) {
        @NotNull
        String toJson() {
            return "[" + x + "," + y + "]";
        }
    }

    /**
     * What tells it from another one, as it is saved without an id: {@code relationshipKey} of MindmapDiff.ts,
     * character by character, since the browsers send it.
     */
    @NotNull
    String key() {
        return "[" + from + "," + to
                + "," + (sourcePoint == null ? "\"\"" : sourcePoint.toJson())
                + "," + (targetPoint == null ? "\"\"" : targetPoint.toJson())
                + "," + startArrow + "," + endArrow
                + "," + quote(color == null ? "" : color) + "," + quote(style) + "]";
    }

    /** Whether a key is of a relationship between the same two topics. */
    boolean isSamePair(@NotNull String key) {
        return key.startsWith("[" + from + "," + to + ",");
    }

    /** {@code JSON.stringify} of a text. */
    @NotNull
    private static String quote(@NotNull String value) {
        final StringBuilder result = new StringBuilder("\"");
        value.chars().forEach(c -> {
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> result.append((char) c);
            }
        });
        return result.append('"').toString();
    }
}
