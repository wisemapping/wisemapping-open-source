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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Plays an action on a map, which may not be the one it was done on: {@code playInto} of RemoteAction.ts, <b>with
 * the same steps in the same order</b>. What the action needs and is not there any more is left out. Of two
 * changes of the same thing, the last one stays.
 */
final class ActionPlayer {
    private final LiveMindmap mindmap;
    private final MapAction action;
    private final LiveMindmap part;
    /** The parents whose children changed, and those children that came from somebody else. */
    private final Map<Long, Set<Long>> touched = new LinkedHashMap<>();
    /** The topics that have a place of their own. */
    private final Set<Long> placed = new HashSet<>();

    /** @param mindmap the map to change */
    ActionPlayer(@NotNull LiveMindmap mindmap, @NotNull MapAction action) throws UnsupportedMapException {
        this.mindmap = mindmap;
        this.action = action;
        this.part = LiveMindmap.parse(mindmap.id(), action.part());
    }

    void play() {
        playStyle();
        action.removed().forEach(id -> {
            final LiveTopic topic = findMovable(id);
            if (topic != null) {
                detach(topic);
            }
        });
        action.floating().forEach(floating -> placed.add(floating.id()));
        final List<Long> added = action.added().stream().filter(this::add).toList();
        action.floating().forEach(this::playFloating);
        action.children().forEach(this::playChildren);
        added.stream().filter(id -> !placed.contains(id)).forEach(id -> {
            // What it was to hang from is gone.
            final LiveTopic topic = mindmap.find(id);
            if (topic != null && topic.parent() == null) {
                detach(topic);
            }
        });
        touched.forEach(this::arrange);
        action.changed().forEach(this::playContent);
        action.features().forEach(this::playFeatures);
        action.collapsed().forEach(change -> {
            final LiveTopic topic = mindmap.find(change.id());
            if (topic != null) {
                topic.setCollapsed(change.collapsed());
            }
        });
        playRelationships();
        playStickyNotes();
    }

    private void playStyle() {
        if (action.style().contains(MapStyle.THEME)) {
            mindmap.setTheme(part.theme());
        }
        if (action.style().contains(MapStyle.CANVAS)) {
            mindmap.setCanvasStyle(part.canvasStyle());
        }
        if (action.style().contains(MapStyle.TASKS_TO_CENTRAL)) {
            mindmap.setTasksToCentral(part.tasksToCentral());
        }
        if (action.style().contains(MapStyle.LAYOUT)) {
            mindmap.setLayout(part.layout());
            final LiveTopic central = mindmap.central();
            if (central != null) {
                // Each layout orders the main topics in its own way.
                touch(central);
            }
        }
    }

    @NotNull
    private Set<Long> touch(@NotNull LiveTopic parent) {
        return touched.computeIfAbsent(parent.id(), id -> new HashSet<>());
    }

    @Nullable
    private LiveTopic findMovable(long id) {
        final LiveTopic topic = mindmap.find(id);
        return topic == null || topic.isCentral() ? null : topic;
    }

    private void detach(@NotNull LiveTopic topic) {
        if (topic.parent() != null) {
            touch(topic.parent());
        }
        mindmap.detach(topic);
    }

    /** Puts a new branch at the top of the map. False when it is already there: it was received twice. */
    private boolean add(long id) {
        final LiveTopic branch = part.find(id);
        if (branch == null || branch.isCentral()
                || LiveMindmap.idsOf(branch).stream().anyMatch(newId -> mindmap.find(newId) != null)) {
            return false;
        }
        mindmap.addBranch(branch.copyBranch());
        return true;
    }

    private void playFloating(@NotNull MapAction.Floating floating) {
        final LiveTopic topic = findMovable(floating.id());
        if (topic == null) {
            return;
        }
        if (topic.parent() != null) {
            detach(topic);
            mindmap.addBranch(topic);
        }
        topic.setPosition(new LiveTopic.Position(floating.x(), floating.y()));
        // It is among no others.
        topic.setOrder(null);
    }

    private void playChildren(@NotNull MapAction.Children change) {
        final LiveTopic parent = mindmap.find(change.parent());
        if (parent == null) {
            return;
        }
        final Set<Long> listed = new HashSet<>();
        for (final MapAction.Place place : change.after()) {
            final LiveTopic topic = findMovable(place.id());
            if (topic == null) {
                continue;
            }
            if (topic.parent() != parent) {
                // Somebody else took it away, or hung this one from it.
                if (change.before().contains(place.id())
                        || LiveMindmap.idsOf(topic).contains(change.parent())) {
                    continue;
                }
                detach(topic);
                parent.append(topic);
                mindmap.treeChanged();
                placed.add(place.id());
            }
            topic.setOrder(place.order());
            listed.add(place.id());
        }
        final Set<Long> others = touch(parent);
        parent.children().stream().map(LiveTopic::id).filter(id -> !listed.contains(id)).forEach(others::add);
    }

    private void arrange(long id, @NotNull Set<Long> others) {
        final LiveTopic parent = mindmap.find(id);
        if (parent == null) {
            return;
        }
        mindmap.renumber(parent, LiveMindmap.sortedChildren(parent, others));
        if (parent.children().isEmpty()) {
            // The next topic it gets is to be seen.
            parent.setCollapsed(false);
        }
        LiveMindmap.putInOrder(parent);
    }

    private void playContent(@NotNull MapAction.Changed change) {
        final LiveTopic topic = mindmap.find(change.id());
        final LiveTopic next = part.find(change.id());
        if (topic != null && next != null) {
            change.keys().forEach(key -> topic.put(key, next.get(key)));
        }
    }

    private void playFeatures(@NotNull MapAction.Features change) {
        final LiveTopic topic = mindmap.find(change.id());
        if (topic == null) {
            return;
        }
        final List<LiveFeature> result = new ArrayList<>(topic.features());
        change.removed().forEach(sign -> {
            final boolean wasThere = result.remove(new LiveFeature(sign.type(), sign.attributes()));
            if (!wasThere && LiveFeature.isSingle(sign.type())) {
                removeType(result, sign.type());
            }
        });
        final LiveTopic next = part.find(change.id());
        final List<LiveFeature> incoming = next == null ? List.of() : next.features();
        for (int i = 0; i < incoming.size(); i++) {
            final LiveFeature feature = incoming.get(i);
            if (feature.isSingle()) {
                removeType(result, feature.type());
            }
            final int place = i < change.places().size() ? change.places().get(i) : result.size();
            result.add(Math.clamp(place, 0, result.size()), feature);
        }
        topic.setFeatures(result);
    }

    private static void removeType(@NotNull List<LiveFeature> features, @NotNull String type) {
        for (int i = 0; i < features.size(); i++) {
            if (features.get(i).type().equals(type)) {
                features.remove(i);
                return;
            }
        }
    }

    private void playRelationships() {
        final MapAction.Relationships change = action.relationships();
        final List<LiveRelationship> incoming = part.relationships();
        final List<LiveRelationship> result = new ArrayList<>(
                mindmap.relationships().stream().filter(mindmap::isWhole).toList());
        change.removed().forEach(key -> {
            final int index = indexOf(result, key);
            if (index != -1) {
                result.remove(index);
            }
        });
        for (int i = 0; i < Math.min(change.changed().size(), incoming.size()); i++) {
            final String key = change.changed().get(i);
            final int exact = indexOf(result, key);
            // Somebody else changed it too, or took it off.
            final int index = exact != -1 ? exact : indexOfPair(result, key);
            if (index != -1) {
                result.set(index, incoming.get(i));
            }
        }
        incoming.stream().skip(change.changed().size()).limit(Math.max(0, change.added())).forEach(relationship -> {
            if (mindmap.isWhole(relationship) && indexOf(result, relationship.key()) == -1) {
                result.add(relationship);
            }
        });
        mindmap.setRelationships(result);
    }

    private void playStickyNotes() {
        final MapAction.StickyNotes change = action.stickyNotes();
        if (change == null) {
            return;
        }
        final Map<Long, LiveStickyNote> notes = mindmap.stickyNotes();
        change.removed().forEach(notes::remove);
        change.changed().forEach(changed -> {
            final LiveStickyNote note = notes.get(changed.id());
            final LiveStickyNote next = part.stickyNotes().get(changed.id());
            if (note != null && next != null) {
                mindmap.putStickyNote(note.take(next, changed.keys()));
            }
        });
        change.added().forEach(id -> {
            final LiveStickyNote note = part.stickyNotes().get(id);
            // Received twice: it is there already.
            if (note != null && !notes.containsKey(id)) {
                mindmap.putStickyNote(note);
            }
        });
    }

    private static int indexOf(@NotNull List<LiveRelationship> relationships, @NotNull String key) {
        for (int i = 0; i < relationships.size(); i++) {
            if (relationships.get(i).key().equals(key)) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfPair(@NotNull List<LiveRelationship> relationships, @NotNull String key) {
        for (int i = 0; i < relationships.size(); i++) {
            if (relationships.get(i).isSamePair(key)) {
                return i;
            }
        }
        return -1;
    }
}
