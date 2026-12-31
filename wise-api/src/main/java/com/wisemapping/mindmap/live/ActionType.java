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
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What an action does: the commands of ActionDispatcher.ts, and what else may change a map. Each one says what
 * it may change, so that a browser can not send something else under its name.
 */
public enum ActionType {
    @JsonProperty("addTopics") ADD_TOPICS(only(Change.ADDED, Change.PLACES, Change.COLLAPSED)),
    @JsonProperty("deleteEntities") DELETE_ENTITIES(only(Change.REMOVED, Change.PLACES, Change.COLLAPSED, Change.RELATIONSHIPS, Change.NOTES_REMOVED)),
    @JsonProperty("dragTopic") DRAG_TOPIC(only(Change.PLACES, Change.COLLAPSED)),
    @JsonProperty("moveTopic") MOVE_TOPIC(only(Change.PLACES, Change.COLLAPSED)),
    @JsonProperty("shrinkBranch") SHRINK_BRANCH(only(Change.COLLAPSED)),
    @JsonProperty("changeTextToTopic") CHANGE_TEXT(content(ContentKey.TEXT, ContentKey.CONTENT_TYPE)),
    @JsonProperty("changeFontFamilyToTopic") CHANGE_FONT_FAMILY(content(ContentKey.FONT_FAMILY)),
    @JsonProperty("changeFontStyleToTopic") CHANGE_FONT_STYLE(content(ContentKey.FONT_STYLE)),
    @JsonProperty("changeFontColorToTopic") CHANGE_FONT_COLOR(content(ContentKey.FONT_COLOR)),
    @JsonProperty("changeFontSizeToTopic") CHANGE_FONT_SIZE(content(ContentKey.FONT_SIZE)),
    @JsonProperty("changeFontWeightToTopic") CHANGE_FONT_WEIGHT(content(ContentKey.FONT_WEIGHT)),
    @JsonProperty("changeImageEmojiCharToTopic") CHANGE_IMAGE_EMOJI(content(ContentKey.IMAGE_EMOJI, ContentKey.IMAGE_GALLERY)),
    @JsonProperty("changeImageGalleryIconNameToTopic") CHANGE_IMAGE_GALLERY(content(ContentKey.IMAGE_GALLERY, ContentKey.IMAGE_EMOJI)),
    @JsonProperty("changeBackgroundColorToTopic") CHANGE_BACKGROUND_COLOR(content(ContentKey.BACKGROUND_COLOR)),
    @JsonProperty("changeBorderColorToTopic") CHANGE_BORDER_COLOR(content(ContentKey.BORDER_COLOR)),
    @JsonProperty("changeBorderStyleToTopic") CHANGE_BORDER_STYLE(content(ContentKey.BORDER_STYLE)),
    @JsonProperty("changeBoundaryToTopic") CHANGE_BOUNDARY(content(ContentKey.BOUNDARY_STYLE, ContentKey.BOUNDARY_COLOR,
            ContentKey.BOUNDARY_TEXT)),
    @JsonProperty("changeTextWidthToTopic") CHANGE_TEXT_WIDTH(content(ContentKey.TEXT_WIDTH)),
    @JsonProperty("changeShapeTypeToTopic") CHANGE_SHAPE(content(ContentKey.SHAPE, ContentKey.IMAGE_URL, ContentKey.IMAGE_SIZE)),
    @JsonProperty("changeConnectionStyleToTopic") CHANGE_CONNECTION_STYLE(content(ContentKey.CONNECTION_STYLE)),
    @JsonProperty("changeConnectionColorToTopic") CHANGE_CONNECTION_COLOR(content(ContentKey.CONNECTION_COLOR)),
    @JsonProperty("addFeatureToTopic") ADD_FEATURE(only(Change.FEATURES)),
    @JsonProperty("changeFeatureToTopic") CHANGE_FEATURE(only(Change.FEATURES)),
    @JsonProperty("removeFeatureFromTopic") REMOVE_FEATURE(only(Change.FEATURES)),
    @JsonProperty("changeTaskToTopic") CHANGE_TASK(only(Change.FEATURES)),
    @JsonProperty("addRelationship") ADD_RELATIONSHIP(only(Change.RELATIONSHIPS)),
    @JsonProperty("moveControlPoint") MOVE_CONTROL_POINT(only(Change.RELATIONSHIPS)),
    @JsonProperty("changeRelationshipColor") CHANGE_RELATIONSHIP_COLOR(only(Change.RELATIONSHIPS)),
    @JsonProperty("changeRelationshipStrokeStyle") CHANGE_RELATIONSHIP_STROKE(only(Change.RELATIONSHIPS)),
    @JsonProperty("changeRelationshipEndArrow") CHANGE_RELATIONSHIP_END(only(Change.RELATIONSHIPS)),
    @JsonProperty("changeRelationshipStartArrow") CHANGE_RELATIONSHIP_START(only(Change.RELATIONSHIPS)),
    @JsonProperty("addStickyNote") ADD_STICKY_NOTE(only(Change.NOTES_ADDED)),
    @JsonProperty("moveStickyNote") MOVE_STICKY_NOTE(only(Change.NOTE_PLACE)),
    @JsonProperty("changeTextToStickyNote") CHANGE_STICKY_NOTE_TEXT(only(Change.NOTE_TEXT)),
    @JsonProperty("changeColorToStickyNote") CHANGE_STICKY_NOTE_COLOR(only(Change.NOTE_COLOR)),
    @JsonProperty("changeTheme") CHANGE_THEME(style(MapStyle.THEME)),
    @JsonProperty("changeCanvasStyle") CHANGE_CANVAS_STYLE(style(MapStyle.CANVAS)),
    @JsonProperty("changeTasksToCentral") CHANGE_TASKS_TO_CENTRAL(style(MapStyle.TASKS_TO_CENTRAL)),
    @JsonProperty("changeLayout") CHANGE_LAYOUT(new Scope(Set.of(Change.PLACES, Change.COLLAPSED), Set.of(), Set.of(MapStyle.LAYOUT))),
    @JsonProperty("undo") UNDO(anything()),
    @JsonProperty("redo") REDO(anything());

    /** What an action may do to the topics, the relationships and the sticky notes, apart from the topics' contents. */
    enum Change {
        FEATURES, ADDED, REMOVED, PLACES, COLLAPSED, RELATIONSHIPS,
        NOTES_ADDED, NOTES_REMOVED, NOTE_TEXT, NOTE_COLOR, NOTE_PLACE
    }

    private record Scope(@NotNull Set<Change> changes, @NotNull Set<ContentKey> keys, @NotNull Set<MapStyle> styles) {
    }

    private final Scope scope;

    ActionType(@NotNull Scope scope) {
        this.scope = scope;
    }

    @NotNull
    private static Scope only(@NotNull Change... changes) {
        return new Scope(Set.of(changes), Set.of(), Set.of());
    }

    @NotNull
    private static Scope content(@NotNull ContentKey... keys) {
        return new Scope(Set.of(), Set.of(keys), Set.of());
    }

    @NotNull
    private static Scope style(@NotNull MapStyle style) {
        return new Scope(Set.of(), Set.of(), Set.of(style));
    }

    /** An undo takes back any other. */
    @NotNull
    private static Scope anything() {
        return new Scope(EnumSet.allOf(Change.class), EnumSet.allOf(ContentKey.class), EnumSet.allOf(MapStyle.class));
    }

    boolean allows(@NotNull Collection<Change> changes) {
        return scope.changes().containsAll(changes);
    }

    boolean allowsKeys(@NotNull List<ContentKey> keys) {
        return scope.keys().containsAll(keys);
    }

    boolean allowsStyles(@NotNull List<MapStyle> styles) {
        return scope.styles().containsAll(styles);
    }
}
