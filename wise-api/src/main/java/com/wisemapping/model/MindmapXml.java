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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.wisemapping.storage.ContentReader;
import com.wisemapping.storage.MapContentBinding;
import com.wisemapping.storage.MapContents;
import com.wisemapping.storage.ReadsContent;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PostLoad;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.io.Serializable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The content a map has now. It is either in the column {@code xml} or, with {@code storage_key}, in the bucket
 * (see {@link MapContents}); {@code content_version} is its {@link ContentVersion}, whichever it is.
 */
@Entity
@Table(name = "mindmap_xml")
@EntityListeners(MapContentBinding.class)
public class MindmapXml implements Serializable, ReadsContent {

    @Id
    @Column(name = "mindmap_id")
    private Integer mindmapId;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mindmap_id")
    @MapsId
    @JsonIgnore
    private Mindmap mindmap;

    /** Empty while the content is in the bucket, unless its copy here has not been released yet. */
    @Lob
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "xml", nullable = false)
    @org.hibernate.annotations.JdbcTypeCode(java.sql.Types.VARBINARY)
    private byte[] zippedXml = new byte[] {};

    /** The object of the bucket with the content; null while it is only in the column. */
    @Column(name = "storage_key")
    private String storageKey;

    /** Null in the rows written before it was kept. */
    @Column(name = "content_version")
    private String contentVersion;

    /** The content once it was set, or read from the bucket. */
    /** Where it reads its content from the bucket: the store of the API that loaded it. */
    @Transient
    private ContentReader reader;

    @Transient
    private byte[] content;

    /** Whether the content was set since the row was read: a save then writes it. */
    @Transient
    private boolean changed;

    /** The version, when the row has none and it was worked out from the column. */
    @Transient
    private String computedVersion;

    /** As it was read from the database, whatever it is set to later. */
    @Transient
    private Stored stored;

    /** What a row had when it was read. */
    record Stored(@NotNull byte[] column, @Nullable String storageKey, @Nullable String contentVersion) {
    }

    public MindmapXml() {
    }

    public MindmapXml(@NotNull Mindmap mindmap) {
        this.setMindmap(mindmap);
    }

    public Integer getMindmapId() {
        return mindmapId;
    }

    public Mindmap getMindmap() {
        return mindmap;
    }

    public void setMindmap(Mindmap mindmap) {
        this.mindmap = mindmap;
        if (mindmap != null && mindmap.getId() != 0) {
            this.mindmapId = mindmap.getId();
        } else if (mindmap == null) {
            this.mindmapId = null;
        }
    }

    @PostLoad
    void loaded() {
        stored = new Stored(getColumn(), storageKey, contentVersion);
    }

    @Nullable
    Stored getStored() {
        return stored;
    }

    /** The key it was read with: the object a save replaces. */
    @Nullable
    public String getStoredKey() {
        return stored == null ? null : stored.storageKey();
    }

    /** The content, read from the bucket the first time when it is there. */
    @NotNull
    public byte[] getZippedXml() {
        if (content == null) {
            content = storageKey == null ? getColumn() : MapContents.read(reader, storageKey, getContentVersion(), this::getColumn);
        }
        return content;
    }

    /**
     * A new content: a save writes it to where new contents go. The same content as the object it was read with is
     * not new: the save keeps that object, rather than writing a copy and discarding it (an edit undone, a save of a
     * map that did not change).
     */
    public void setZippedXml(@NotNull byte[] zippedXml) {
        final String version = ContentVersion.ofZipped(zippedXml);
        if (stored != null && stored.storageKey() != null && version.equals(stored.contentVersion())) {
            this.content = zippedXml;
            this.zippedXml = stored.column();
            this.storageKey = stored.storageKey();
            this.contentVersion = version;
            this.computedVersion = version;
            this.changed = false;
            return;
        }
        this.content = zippedXml;
        this.zippedXml = zippedXml;
        this.storageKey = null;
        this.contentVersion = version;
        this.computedVersion = version;
        this.changed = true;
    }

    /**
     * The content of another row, such as that of an archived map, wherever it is: it stays there, and a save does
     * not write it again.
     */
    public void takeContent(@NotNull byte[] column, @Nullable String storageKey, @Nullable String contentVersion) {
        this.zippedXml = column;
        this.storageKey = storageKey;
        this.contentVersion = contentVersion;
        this.content = null;
        this.computedVersion = null;
        this.changed = false;
    }

    /** The content is now in the bucket, with that key: the column keeps nothing. */
    public void storedAt(@NotNull String storageKey) {
        final byte[] value = getZippedXml();
        this.storageKey = storageKey;
        this.zippedXml = new byte[] {};
        this.content = value;
        this.changed = false;
    }

    /** It was written where new contents go. */
    public void markWritten() {
        this.changed = false;
    }

    public boolean isChanged() {
        return changed;
    }

    @Nullable
    public String getStorageKey() {
        return storageKey;
    }

    /** The column as it is, without the content of the bucket. */
    @NotNull
    public byte[] getColumn() {
        return zippedXml != null ? zippedXml : new byte[] {};
    }

    /**
     * Kept for a row in the bucket, which is checked against it. A row in the column has it worked out from the
     * bytes: the release before this one writes the column without it, so after a rollback it may be out of date.
     */
    @NotNull
    public String getContentVersion() {
        if (storageKey != null && contentVersion != null) {
            return contentVersion;
        }
        if (computedVersion == null) {
            computedVersion = ContentVersion.ofZipped(getColumn());
        }
        return computedVersion;
    }

    @Override
    public void readWith(@NotNull ContentReader reader) {
        this.reader = reader;
    }
}
