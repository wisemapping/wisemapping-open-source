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

import com.wisemapping.storage.ContentReader;
import com.wisemapping.storage.MapContentBinding;
import com.wisemapping.storage.MapContents;
import com.wisemapping.storage.ReadsContent;
import com.wisemapping.util.ZipUtils;
import org.hibernate.annotations.LazyGroup;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import jakarta.persistence.*;
import java.io.IOException;
import java.util.Calendar;

@Entity
@Table(name = "mindmap_history")
@EntityListeners(MapContentBinding.class)
public class MindMapHistory implements ReadsContent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    @Column(name = "creation_date")
    private Calendar creationTime;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "editor_id", nullable = true, unique = false)
    private Account editor;

    @Column(name = "xml")
    @Lob
    @Basic(fetch = FetchType.LAZY)
    @LazyGroup("xmlContent")
    @org.hibernate.annotations.JdbcTypeCode(java.sql.Types.VARBINARY)
    private byte[] zippedXml;

    @Column(name = "mindmap_id")
    private int mindmapId;

    /** The object of the bucket with this version; null while it is in the column. */
    @Column(name = "storage_key")
    private String storageKey;

    /** The {@link ContentVersion}; null in the rows written before it was kept. */
    @Column(name = "content_version")
    private String contentVersion;

    /** Read from the bucket. */
    /** Where it reads its content from the bucket: the store of the API that loaded it. */
    @Transient
    private ContentReader reader;

    @Transient
    private byte[] content;

    /** The version of a row written before it was kept, worked out from the column. Not written back. */
    @Transient
    private String computedVersion;

    public MindMapHistory() {

    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getMindmapId() {
        return mindmapId;
    }

    public void setMindmapId(int id) {
        this.mindmapId = id;
    }

    @NotNull
    public Calendar getCreationTime() {
        return creationTime;
    }

    public void setCreationTime(Calendar creationTime) {
        this.creationTime = creationTime;
    }

    @Nullable
    public Account getEditor() {
        return editor;
    }

    public void setEditor(@Nullable Account editor) {
        this.editor = editor;
    }

    /** The content, read from the bucket when it is there. */
    @NotNull
    public byte[] getZippedXml() {
        if (content == null) {
            content = storageKey == null ? getColumn() : MapContents.read(reader, storageKey, getContentVersion(), this::getColumn);
        }
        return content;
    }

    /** A content kept in the column. */
    public void setZippedXml(@NotNull byte[] value) {
        zippedXml = value;
        content = value;
        storageKey = null;
        contentVersion = ContentVersion.ofZipped(value);
        computedVersion = contentVersion;
    }

    /** A content kept in the bucket, with that key. */
    public void setStored(@NotNull String storageKey, @NotNull String contentVersion) {
        this.zippedXml = new byte[]{};
        this.content = null;
        this.storageKey = storageKey;
        this.contentVersion = contentVersion;
    }

    /** The column as it is, without the content of the bucket. */
    @NotNull
    public byte[] getColumn() {
        return zippedXml != null ? zippedXml : new byte[]{};
    }

    @Nullable
    public String getStorageKey() {
        return storageKey;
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

    public byte[] getUnzipXml() throws IOException {
        return ZipUtils.zipToBytes(getZippedXml());
    }

    @Override
    public void readWith(@NotNull ContentReader reader) {
        this.reader = reader;
    }
}
