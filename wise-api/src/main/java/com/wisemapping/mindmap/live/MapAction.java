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

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A change that somebody did to a map: {@code RemoteAction} of RemoteAction.ts, whose comments say what each
 * field is. It has the topics as they are after it, and only what changed of each, so that it can be played on
 * a map that somebody else changed meanwhile.
 *
 * @param type the command that did it
 * @param part a map document with what is new
 * @param stickyNotes null when none changes, and the browsers leave it out then too
 */
public record MapAction(@NotNull ActionType type, @NotNull String part, @NotNull List<MapStyle> style,
                        @NotNull List<Changed> changed, @NotNull List<Features> features, @NotNull List<Long> added,
                        @NotNull List<Long> removed, @NotNull List<Children> children,
                        @NotNull List<Floating> floating, @NotNull List<Collapsed> collapsed,
                        @NotNull Relationships relationships,
                        @Nullable @JsonInclude(JsonInclude.Include.NON_NULL) StickyNotes stickyNotes) {

    /** The properties of a topic to take from the part. */
    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder({"id", "keys"})
    public record Changed(long id, @NotNull List<ContentKey> keys) {
    }

    /** The features a topic loses, and the place of each one of the part among those it has. */
    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder({"id", "removed", "places"})
    public record Features(long id, @NotNull List<Sign> removed, @NotNull List<Integer> places) {
    }

    /** What tells a feature: it is saved without an id. */
    public record Sign(@NotNull String type, @NotNull Map<String, String> attributes) {
    }

    /** The children of a topic, and which ones it had before. */
    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder({"parent", "after", "before"})
    public record Children(long parent, @NotNull List<Place> after, @NotNull List<Long> before) {
    }

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder({"id", "order"})
    public record Place(long id, long order) {
    }

    /** A topic that hangs from no other, and where it is. */
    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder({"id", "x", "y"})
    public record Floating(long id, long x, long y) {
    }

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder({"id", "collapsed"})
    public record Collapsed(long id, boolean collapsed) {
    }

    /** By their keys, see {@link LiveRelationship#key()}. The part has first the changed ones, then the added. */
    public record Relationships(@NotNull List<String> removed, @NotNull List<String> changed, int added) {
        @JsonIgnore
        boolean isEmpty() {
            return removed.isEmpty() && changed.isEmpty() && added == 0;
        }
    }

    /** The sticky notes that go, what to take from the part of those that change, and which of the part are new. */
    public record StickyNotes(@NotNull List<Long> removed, @NotNull List<ChangedNote> changed,
                              @NotNull List<Long> added) {
    }

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    @JsonPropertyOrder({"id", "keys"})
    public record ChangedNote(long id, @NotNull List<StickyNoteKey> keys) {
    }

    /** Whether it only changes what its type does: what a browser sends is not to be trusted. */
    @JsonIgnore
    public boolean isConsistent() {
        final Set<ActionType.Change> changes = new HashSet<>();
        addIf(changes, ActionType.Change.FEATURES, !features.isEmpty());
        addIf(changes, ActionType.Change.ADDED, !added.isEmpty());
        addIf(changes, ActionType.Change.REMOVED, !removed.isEmpty());
        addIf(changes, ActionType.Change.PLACES, !children.isEmpty() || !floating.isEmpty());
        addIf(changes, ActionType.Change.COLLAPSED, !collapsed.isEmpty());
        addIf(changes, ActionType.Change.RELATIONSHIPS, !relationships.isEmpty());
        if (stickyNotes != null) {
            addIf(changes, ActionType.Change.NOTES_ADDED, !stickyNotes.added().isEmpty());
            addIf(changes, ActionType.Change.NOTES_REMOVED, !stickyNotes.removed().isEmpty());
            stickyNotes.changed().stream().flatMap(change -> change.keys().stream()).forEach(key ->
                    changes.add(switch (key) {
                        case TEXT -> ActionType.Change.NOTE_TEXT;
                        case COLOR -> ActionType.Change.NOTE_COLOR;
                        case POSITION -> ActionType.Change.NOTE_PLACE;
                    }));
        }
        return type.allows(changes)
                && type.allowsStyles(style)
                && changed.stream().allMatch(change -> type.allowsKeys(change.keys()));
    }

    private static void addIf(@NotNull Set<ActionType.Change> changes, @NotNull ActionType.Change change,
                              boolean isPresent) {
        if (isPresent) {
            changes.add(change);
        }
    }

    /** The topics whose text, look or features it changes. */
    @NotNull
    public Set<Long> editedTopics() {
        final Set<Long> result = new HashSet<>();
        changed.forEach(change -> result.add(change.id()));
        features.forEach(change -> result.add(change.id()));
        return result;
    }

    /** The topics it takes somewhere else: those that hang from another one, or from none, after it. */
    @NotNull
    public Set<Long> movedTopics() {
        final Set<Long> result = new HashSet<>();
        floating.forEach(change -> result.add(change.id()));
        children.forEach(change -> change.after().stream()
                .map(Place::id)
                .filter(id -> !change.before().contains(id))
                .forEach(result::add));
        added.forEach(result::remove);
        return result;
    }
}
