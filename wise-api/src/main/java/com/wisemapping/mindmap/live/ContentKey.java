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

import com.fasterxml.jackson.annotation.JsonProperty;

/** What a topic holds besides its place in the map and its features: {@code CONTENT_KEYS} of MindmapDiff.ts. */
public enum ContentKey {
    @JsonProperty("text") TEXT,
    @JsonProperty("contentType") CONTENT_TYPE,
    @JsonProperty("imageSize") IMAGE_SIZE,
    @JsonProperty("imageUrl") IMAGE_URL,
    @JsonProperty("imageEmojiChar") IMAGE_EMOJI,
    @JsonProperty("imageGalleryIconName") IMAGE_GALLERY,
    @JsonProperty("metadata") METADATA,
    @JsonProperty("shapeType") SHAPE,
    @JsonProperty("fontFamily") FONT_FAMILY,
    @JsonProperty("fontSize") FONT_SIZE,
    @JsonProperty("fontColor") FONT_COLOR,
    @JsonProperty("fontWeight") FONT_WEIGHT,
    @JsonProperty("fontStyle") FONT_STYLE,
    @JsonProperty("borderColor") BORDER_COLOR,
    @JsonProperty("borderStyle") BORDER_STYLE,
    @JsonProperty("boundaryStyle") BOUNDARY_STYLE,
    @JsonProperty("boundaryColor") BOUNDARY_COLOR,
    @JsonProperty("boundaryText") BOUNDARY_TEXT,
    @JsonProperty("backgroundColor") BACKGROUND_COLOR,
    @JsonProperty("connectionStyle") CONNECTION_STYLE,
    @JsonProperty("connectionColor") CONNECTION_COLOR,
    @JsonProperty("textWidth") TEXT_WIDTH
}
