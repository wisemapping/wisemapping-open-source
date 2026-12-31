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

import com.wisemapping.mindmap.MapDocuments;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * A map as it is edited: Mindmap.ts of the frontend, in Java.
 *
 * <p>While several people edit a map, the API plays each of their actions on this one, which is the one
 * saved, and every browser plays them on its own. All of them must end with the same map, so <b>this package
 * is a copy of the frontend's model and must not differ from it</b>: see "The map model has a copy in Java" in
 * the CLAUDE.md of the frontend for what is the copy of what, and how to bring a change here.
 * {@code MindmapContractTest} fails when they do differ.
 */
public final class LiveMindmap {
    static final String MINDMAP_LAYOUT = "mindmap";
    static final String CLASSIC_THEME = "classic";

    private final String id;
    private String theme = CLASSIC_THEME;
    private String layout = MINDMAP_LAYOUT;
    @Nullable
    private CanvasStyle canvasStyle;
    private boolean tasksToCentral;
    private final List<LiveTopic> branches = new ArrayList<>();
    private List<LiveRelationship> relationships = new ArrayList<>();
    /** By id, which is how they are saved. */
    private final Map<Long, LiveStickyNote> stickyNotes = new TreeMap<>();
    /** The topics by id, built again after the tree changes. */
    @Nullable
    private Map<Long, LiveTopic> index;

    LiveMindmap(@NotNull String id) {
        this.id = id;
    }

    /**
     * Reads a saved map.
     *
     * @param id what the map says that it is called
     * @throws UnsupportedMapException when it can not be edited here: it is damaged, or of the first version
     */
    @NotNull
    public static LiveMindmap parse(@NotNull String id, @NotNull String xml) throws UnsupportedMapException {
        return new MindmapReader(id).read(xml);
    }

    /** The document to save. */
    @NotNull
    public String toXml() {
        return MindmapWriter.write(this);
    }

    /**
     * The map after an action, as a new one: this one stays as it was, also when it fails.
     *
     * @throws UnsupportedMapException when the action has no valid document
     */
    @NotNull
    public LiveMindmap play(@NotNull MapAction action) throws UnsupportedMapException {
        final LiveMindmap result = copy();
        new ActionPlayer(result, action).play();
        return result;
    }

    /**
     * The map as it is on a canvas and as it is saved from it: old maps repeat orders of main topics, or skip
     * some, and have topics collapsed without children. Whoever comes to edit it does the same, so all start
     * from the same one.
     */
    @NotNull
    public LiveMindmap normalized() {
        final LiveMindmap result = copy();
        final LiveTopic central = result.central();
        if (central != null) {
            result.renumber(central, sortedChildren(central, Set.of()));
        }
        result.branches.forEach(branch -> branch.visit(topic -> {
            if (topic.children().isEmpty()) {
                topic.setCollapsed(false);
            }
            putInOrder(topic);
        }));
        return result;
    }

    /** Whether it can be saved: it has no more topics and sticky notes, nor deeper, than a map may. */
    public boolean isWithinLimits() {
        List<LiveTopic> level = branches;
        int topics = stickyNotes.size();
        for (int depth = 0; !level.isEmpty(); depth++) {
            topics += level.size();
            if (depth >= MapDocuments.MAX_DEPTH || topics > MapDocuments.MAX_TOPICS) {
                return false;
            }
            level = level.stream().flatMap(topic -> topic.children().stream()).toList();
        }
        return topics <= MapDocuments.MAX_TOPICS;
    }

    /** The topic, and those under it, by id. Empty when it is not there. */
    @NotNull
    public Set<Long> branchIds(long topicId) {
        final LiveTopic topic = find(topicId);
        return topic == null ? Set.of() : idsOf(topic);
    }

    @NotNull
    private LiveMindmap copy() {
        final LiveMindmap result = new LiveMindmap(id);
        result.theme = theme;
        result.layout = layout;
        result.canvasStyle = canvasStyle;
        result.tasksToCentral = tasksToCentral;
        branches.forEach(branch -> result.addBranch(branch.copyBranch()));
        result.relationships.addAll(relationships);
        result.stickyNotes.putAll(stickyNotes);
        return result;
    }

    @NotNull
    static Set<Long> idsOf(@NotNull LiveTopic topic) {
        final Set<Long> result = new HashSet<>();
        topic.visit(other -> result.add(other.id()));
        return result;
    }

    @Nullable
    LiveTopic find(long topicId) {
        if (index == null) {
            final Map<Long, LiveTopic> topics = new HashMap<>();
            branches.forEach(branch -> branch.visit(topic -> topics.putIfAbsent(topic.id(), topic)));
            index = topics;
        }
        return index.get(topicId);
    }

    boolean isWhole(@NotNull LiveRelationship relationship) {
        return find(relationship.from()) != null && find(relationship.to()) != null;
    }

    @Nullable
    LiveTopic central() {
        return branches.isEmpty() ? null : branches.getFirst();
    }

    void addBranch(@NotNull LiveTopic topic) {
        if (branches.isEmpty() != topic.isCentral()) {
            throw new IllegalArgumentException("A map has one central topic, and it is the first one");
        }
        if (topic.isCentral()) {
            topic.setPosition(new LiveTopic.Position(0, 0));
        }
        branches.add(topic);
        treeChanged();
    }

    /** Takes a topic, with its branch, from where it hangs. */
    void detach(@NotNull LiveTopic topic) {
        final LiveTopic parent = topic.parent();
        if (parent == null) {
            branches.removeIf(branch -> branch == topic);
        } else {
            parent.remove(topic);
        }
        treeChanged();
    }

    void treeChanged() {
        index = null;
    }

    /**
     * Orders the children of a topic, as a saved map has them: one after another from zero, and for the central
     * topic of a mind map, each side with its own even or odd orders.
     */
    void renumber(@NotNull LiveTopic parent, @NotNull List<LiveTopic> sorted) {
        if (!parent.isCentral() || !MINDMAP_LAYOUT.equals(layout)) {
            for (int i = 0; i < sorted.size(); i++) {
                sorted.get(i).setOrder((long) i);
            }
            return;
        }
        final long[] next = {0, 1};
        sorted.forEach(child -> {
            final int side = (int) (Math.abs(child.orderOrZero()) % 2);
            child.setOrder(next[side]);
            next[side] += 2;
        });
    }

    /** The children by their orders. {@code last} go after those of the same order. */
    @NotNull
    static List<LiveTopic> sortedChildren(@NotNull LiveTopic parent, @NotNull Set<Long> last) {
        return parent.children().stream()
                .sorted(Comparator.comparingLong(LiveTopic::orderOrZero)
                        .thenComparing(topic -> last.contains(topic.id()))
                        .thenComparingLong(LiveTopic::id))
                .toList();
    }

    static void putInOrder(@NotNull LiveTopic parent) {
        final List<LiveTopic> sorted = sortedChildren(parent, Set.of());
        parent.children().clear();
        parent.children().addAll(sorted);
    }

    @NotNull
    String id() {
        return id;
    }

    @NotNull
    String theme() {
        return theme;
    }

    void setTheme(@NotNull String theme) {
        this.theme = theme;
    }

    @NotNull
    String layout() {
        return layout;
    }

    void setLayout(@NotNull String layout) {
        this.layout = layout;
    }

    @Nullable
    CanvasStyle canvasStyle() {
        return canvasStyle;
    }

    void setCanvasStyle(@Nullable CanvasStyle canvasStyle) {
        this.canvasStyle = canvasStyle;
    }

    boolean tasksToCentral() {
        return tasksToCentral;
    }

    void setTasksToCentral(boolean tasksToCentral) {
        this.tasksToCentral = tasksToCentral;
    }

    @NotNull
    List<LiveTopic> branches() {
        return branches;
    }

    @NotNull
    List<LiveRelationship> relationships() {
        return relationships;
    }

    void setRelationships(@NotNull List<LiveRelationship> relationships) {
        this.relationships = relationships;
    }

    @NotNull
    Map<Long, LiveStickyNote> stickyNotes() {
        return stickyNotes;
    }

    void putStickyNote(@NotNull LiveStickyNote note) {
        stickyNotes.put(note.id(), note);
    }
}
