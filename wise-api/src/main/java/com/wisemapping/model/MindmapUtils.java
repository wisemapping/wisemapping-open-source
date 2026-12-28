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


import com.wisemapping.exceptions.InvalidMindmapException;
import com.wisemapping.mindmap.MapDocuments;
import org.jetbrains.annotations.Nullable;

abstract public class MindmapUtils {

    public static void verifyMindmap(@Nullable String xmlDoc) throws InvalidMindmapException {
        if (xmlDoc == null || xmlDoc.trim().isEmpty()) {
            // Perform basic structure validation. Must have a map node and
            throw InvalidMindmapException.emptyMindmap();
        }

        // Perform basic structure validation without parsing the XML.
        if (!xmlDoc.trim().endsWith("</map>") || !xmlDoc.trim().startsWith("<map")) {
            throw InvalidMindmapException.invalidFormat(xmlDoc);
        }

        final int numberOfTopics = MapDocuments.countTopics(xmlDoc);
        if (numberOfTopics > MapDocuments.MAX_TOPICS) {
            throw InvalidMindmapException.tooBigMindnap(numberOfTopics);
        }

    }
}
