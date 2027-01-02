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

package com.wisemapping.model;

import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/**
 * How the editor lays out the topics of a map: the values of the <code>layout</code> attribute of
 * the map XML. Keep them in line with LayoutType in mindmap.xsd.
 */
public enum MapLayout {

    MINDMAP("mindmap"),
    TREE("tree"),
    LIST("list"),
    TIMELINE("timeline"),
    FISHBONE("fishbone");

    private final String xmlValue;

    MapLayout(@NotNull String xmlValue) {
        this.xmlValue = xmlValue;
    }

    @NotNull
    public String getXmlValue() {
        return xmlValue;
    }

    @NotNull
    public static MapLayout fromXmlValue(@NotNull String value) {
        return Arrays.stream(values())
                .filter(layout -> layout.xmlValue.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown map layout: " + value));
    }
}
