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

import java.util.List;

/**
 * A note stuck anywhere on the map, that hangs from no topic: StickyNoteModel.ts.
 *
 * @param color null for the usual one
 */
record LiveStickyNote(long id, long x, long y, @Nullable String text, @Nullable String color) {

    /** {@code take} of StickyNoteModel.ts: this one with what {@code keys} name from another version of it. */
    @NotNull
    LiveStickyNote take(@NotNull LiveStickyNote other, @NotNull List<StickyNoteKey> keys) {
        final boolean isMoved = keys.contains(StickyNoteKey.POSITION);
        return new LiveStickyNote(id, isMoved ? other.x : x, isMoved ? other.y : y,
                keys.contains(StickyNoteKey.TEXT) ? other.text : text,
                keys.contains(StickyNoteKey.COLOR) ? other.color : color);
    }
}
