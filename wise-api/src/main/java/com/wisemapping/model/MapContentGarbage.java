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

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.jetbrains.annotations.NotNull;

import java.util.Calendar;

/**
 * An object of the bucket to delete, once no row points to it: a save replaced it, or its map or version was
 * deleted. Written in the transaction that drops it, so a rollback keeps it; deleted by {@code map-content-sweep}.
 */
@Entity
@Table(name = "map_content_garbage")
public class MapContentGarbage {
    @Id
    @Column(name = "storage_key")
    private String storageKey;

    @Column(name = "since", nullable = false)
    private Calendar since;

    public MapContentGarbage() {
    }

    public MapContentGarbage(@NotNull String storageKey) {
        this.storageKey = storageKey;
        this.since = Calendar.getInstance();
    }

    @NotNull
    public String getStorageKey() {
        return storageKey;
    }

    @NotNull
    public Calendar getSince() {
        return since;
    }
}
