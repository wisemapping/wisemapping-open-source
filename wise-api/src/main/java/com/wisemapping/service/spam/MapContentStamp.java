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

package com.wisemapping.service.spam;

import com.wisemapping.model.Account;
import com.wisemapping.model.Mindmap;
import com.wisemapping.service.SpamDetectionService;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Calendar;

/** What every save of the content of a map does before it: who changed it and when, and the check for spam. */
@Component
public class MapContentStamp {

    @Autowired
    private SpamDetectionService spamDetectionService;

    /** @param editor who changed the content */
    public void stamp(@NotNull Mindmap mindmap, @Nullable Account editor) {
        mindmap.setLastModificationTime(Calendar.getInstance());
        mindmap.setLastEditor(editor);
        if (!mindmap.isPublic()) {
            return;
        }
        final SpamDetectionResult spamResult = spamDetectionService.detectSpam(mindmap, "update");
        if (spamResult.isSpam()) {
            // A public map that is now spam is made private.
            mindmap.setPublic(false);
            mindmap.setSpamDetected(true);
            mindmap.setSpamDescription(spamResult.getDetails());
            mindmap.setSpamTypeCode(spamResult.getStrategyType());
        }
    }
}
