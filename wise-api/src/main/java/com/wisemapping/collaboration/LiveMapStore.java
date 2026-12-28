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

package com.wisemapping.collaboration;

import com.wisemapping.dao.MindmapManager;
import com.wisemapping.dao.UserManager;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.Account;
import com.wisemapping.model.Mindmap;
import com.wisemapping.service.MapVersion;
import com.wisemapping.service.spam.MapContentStamp;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.UnsupportedEncodingException;
import java.util.Optional;

/**
 * Reads and saves the maps that the API keeps in memory. There is no request behind a save, so no user to check:
 * who did each change could edit the map when it was accepted.
 */
@Service("liveMapStore")
@Transactional(propagation = Propagation.REQUIRED)
public class LiveMapStore {

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private UserManager userManager;

    @Autowired
    private MapContentStamp contentStamp;

    record StoredMap(@NotNull String xml, @NotNull String version) {
    }

    /** Empty when the map was deleted. */
    @NotNull
    @Transactional(readOnly = true)
    public Optional<StoredMap> load(int mapId) throws UnsupportedEncodingException {
        final Mindmap mindmap = mindmapManager.getMindmapById(mapId);
        return mindmap == null ? Optional.empty()
                : Optional.of(new StoredMap(mindmap.getXmlStr(), MapVersion.of(mindmap.getUnzipXml())));
    }

    /**
     * @param editorId who did the last change
     * @return the version saved, or empty when the map was deleted
     */
    @NotNull
    public Optional<String> save(int mapId, @NotNull String xml, @Nullable Integer editorId)
            throws WiseMappingException {
        final Mindmap mindmap = mindmapManager.getMindmapById(mapId);
        if (mindmap == null) {
            return Optional.empty();
        }
        mindmap.setXmlStr(xml);
        final Account editor = editorId == null ? null : userManager.getUserBy(editorId);
        contentStamp.stamp(mindmap, editor != null ? editor : mindmap.getLastEditor());
        mindmapManager.updateMindmap(mindmap, false);
        return Optional.of(MapVersion.of(mindmap.getUnzipXml()));
    }
}
