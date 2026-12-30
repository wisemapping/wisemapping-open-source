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


package com.wisemapping.storage;

import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Gives each entity whose content may be in the bucket the store of the API that loaded it. Hibernate creates the
 * listeners through Spring, which injects the store, so that an entity reads from the bucket of its own application
 * context, even when the tests run several in one JVM. An entity that was never loaded nor persisted reads through
 * {@link MapContents} instead.
 */
public class MapContentBinding {

    @Autowired(required = false)
    private MapContentStore store;

    @PostLoad
    @PostPersist
    void bind(Object entity) {
        if (store != null && entity instanceof ReadsContent content) {
            content.readWith(store);
        }
    }
}
