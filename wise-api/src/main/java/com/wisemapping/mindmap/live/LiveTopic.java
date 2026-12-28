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
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** A topic of a map: NodeModel.ts. Its map keeps an index of the ids, so only {@link LiveMindmap} moves it. */
final class LiveTopic {
    record Position(long x, long y) {
    }

    record Size(long width, long height) {
    }

    private final long id;
    private final boolean central;
    private final Map<ContentKey, Object> content = new EnumMap<>(ContentKey.class);
    private List<LiveFeature> features = new ArrayList<>();
    private final List<LiveTopic> children = new ArrayList<>();
    @Nullable
    private LiveTopic parent;
    @Nullable
    private Position position;
    @Nullable
    private Long order;
    private boolean collapsed;

    LiveTopic(long id, boolean central) {
        this.id = id;
        this.central = central;
    }

    /** A copy of its branch, that hangs from nothing. What it shares with this one never changes. */
    @NotNull
    LiveTopic copyBranch() {
        final LiveTopic result = new LiveTopic(id, central);
        result.content.putAll(content);
        result.features.addAll(features);
        result.position = position;
        result.order = order;
        result.collapsed = collapsed;
        children.forEach(child -> result.append(child.copyBranch()));
        return result;
    }

    long id() {
        return id;
    }

    boolean isCentral() {
        return central;
    }

    @Nullable
    Object get(@NotNull ContentKey key) {
        return content.get(key);
    }

    /** The value as a text, null when there is none or it is empty. */
    @Nullable
    String text(@NotNull ContentKey key) {
        final Object value = content.get(key);
        return value == null || value.toString().isEmpty() ? null : value.toString();
    }

    void put(@NotNull ContentKey key, @Nullable Object value) {
        if (value == null) {
            content.remove(key);
        } else {
            content.put(key, value);
        }
    }

    @NotNull
    List<LiveFeature> features() {
        return features;
    }

    void setFeatures(@NotNull List<LiveFeature> features) {
        this.features = features;
    }

    boolean hasFeature(@NotNull String type) {
        return features.stream().anyMatch(feature -> feature.type().equals(type));
    }

    @NotNull
    List<LiveTopic> children() {
        return children;
    }

    void append(@NotNull LiveTopic child) {
        children.add(child);
        child.parent = this;
    }

    void remove(@NotNull LiveTopic child) {
        children.removeIf(other -> other == child);
        child.parent = null;
    }

    @Nullable
    LiveTopic parent() {
        return parent;
    }

    @Nullable
    Position position() {
        return position;
    }

    void setPosition(@NotNull Position position) {
        this.position = position;
    }

    @Nullable
    Long order() {
        return order;
    }

    long orderOrZero() {
        return order == null ? 0 : order;
    }

    void setOrder(@Nullable Long order) {
        this.order = order;
    }

    boolean isCollapsed() {
        return collapsed;
    }

    void setCollapsed(boolean collapsed) {
        this.collapsed = collapsed;
    }

    /** This topic and every one under it, each before its children. */
    void visit(@NotNull Consumer<LiveTopic> visitor) {
        visitor.accept(this);
        children.forEach(child -> child.visit(visitor));
    }
}
