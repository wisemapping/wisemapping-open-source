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
import jakarta.persistence.*;
import org.hibernate.annotations.LazyGroup;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;

import java.io.Serializable;
import java.util.Calendar;

/**
 * Entity representing mindmaps that have been moved from inactive users.
 * These mindmaps are no longer accessible through normal application flows.
 */
@Entity
@Table(name = "mindmap_inactive_user")
@EntityListeners(MapContentBinding.class)
public class InactiveMindmap implements Serializable, ReadsContent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    @Column(name = "original_mindmap_id")
    private int originalMindmapId;

    /** Kept to give it back to the map if it is restored. Null in those archived before maps had one. */
    @Column(name = "map_hash", length = 32)
    private String hash;

    @Column(name = "creation_date")
    private Calendar creationTime;

    @Column(name = "edition_date")
    private Calendar lastModificationTime;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "creator_id")
    @JsonIgnore
    private Account creator;

    @ManyToOne(optional = true)
    @JoinColumn(name = "last_editor_id")
    @NotFound(action = NotFoundAction.IGNORE)
    @JsonIgnore
    private Account lastEditor;

    private String description;

    @Column(name = "public")
    private boolean isPublic;

    private String title;

    @Column(name = "xml")
    @Lob
    @Basic(fetch = FetchType.LAZY)
    @LazyGroup("xmlContent")
    @JsonIgnore
    @org.hibernate.annotations.JdbcTypeCode(java.sql.Types.VARBINARY)
    private byte[] zippedXml;

    /** The object of the bucket with the content, which it keeps from the map; null while it is in the column. */
    @Column(name = "storage_key")
    private String storageKey;

    @Column(name = "content_version")
    private String contentVersion;

    /** Where the content of the map was when it was archived. */
    @Column(name = "content_store")
    @Convert(converter = ContentLocationConverter.class)
    private ContentLocation contentLocation;

    /** Read from the bucket. */
    /** Where it reads its content from the bucket: the store of the API that loaded it. */
    @Transient
    private ContentReader reader;

    @Transient
    private byte[] content;

    @Column(name = "migration_date")
    private Calendar migrationDate;

    @Column(name = "migration_reason")
    private String migrationReason;

    public InactiveMindmap() {
    }

    public InactiveMindmap(Mindmap originalMindmap, String migrationReason) {
        this.originalMindmapId = originalMindmap.getId();
        this.hash = originalMindmap.getHash();
        this.creationTime = originalMindmap.getCreationTime();
        this.lastModificationTime = originalMindmap.getLastModificationTime();
        this.creator = originalMindmap.getCreator();
        this.lastEditor = originalMindmap.getLastEditor();
        this.description = originalMindmap.getDescription();
        this.isPublic = originalMindmap.isPublic();
        this.title = originalMindmap.getTitle();
        // Wherever it is: the content of the bucket stays where it is, and this row points to it.
        final MindmapXml xml = originalMindmap.getMindmapXml();
        if (xml != null) {
            this.zippedXml = xml.getColumn();
            this.storageKey = xml.getStorageKey();
            this.contentVersion = xml.getContentVersion();
        } else {
            this.zippedXml = new byte[]{};
            this.contentVersion = ContentVersion.ofZipped(this.zippedXml);
        }
        this.contentLocation = xml != null && xml.getStorageKey() != null ? ContentLocation.S3 : ContentLocation.DATABASE;
        this.migrationDate = Calendar.getInstance();
        this.migrationReason = migrationReason;
    }

    // Getters and Setters
    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getOriginalMindmapId() {
        return originalMindmapId;
    }

    public void setOriginalMindmapId(int originalMindmapId) {
        this.originalMindmapId = originalMindmapId;
    }

    public String getHash() {
        return hash;
    }

    public void setHash(String hash) {
        this.hash = hash;
    }

    public Calendar getCreationTime() {
        return creationTime;
    }

    public void setCreationTime(Calendar creationTime) {
        this.creationTime = creationTime;
    }

    public Calendar getLastModificationTime() {
        return lastModificationTime;
    }

    public void setLastModificationTime(Calendar lastModificationTime) {
        this.lastModificationTime = lastModificationTime;
    }

    public Account getCreator() {
        return creator;
    }

    public void setCreator(Account creator) {
        this.creator = creator;
    }

    public Account getLastEditor() {
        return lastEditor;
    }

    public void setLastEditor(Account lastEditor) {
        this.lastEditor = lastEditor;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public boolean isPublic() {
        return isPublic;
    }

    public void setPublic(boolean isPublic) {
        this.isPublic = isPublic;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    /** The content, read from the bucket when it is there. */
    public byte[] getZippedXml() {
        if (content == null) {
            content = storageKey == null ? getColumn() : MapContents.read(reader, storageKey, getContentVersion(), this::getColumn);
        }
        return content;
    }

    public void setZippedXml(byte[] zippedXml) {
        this.zippedXml = zippedXml;
        this.content = zippedXml;
        this.storageKey = null;
        this.contentVersion = zippedXml == null ? null : ContentVersion.ofZipped(zippedXml);
    }

    /** The column as it is, without the content of the bucket. */
    @org.jetbrains.annotations.NotNull
    public byte[] getColumn() {
        return zippedXml != null ? zippedXml : new byte[]{};
    }

    @org.jetbrains.annotations.Nullable
    public String getStorageKey() {
        return storageKey;
    }

    /**
     * Kept for a row in the bucket, which is checked against it. A row in the column has it worked out from the
     * bytes: the release before this one writes the column without it, so after a rollback it may be out of date.
     */
    @org.jetbrains.annotations.NotNull
    public String getContentVersion() {
        return storageKey != null && contentVersion != null ? contentVersion : ContentVersion.ofZipped(getColumn());
    }

    @org.jetbrains.annotations.NotNull
    public ContentLocation getContentLocation() {
        return contentLocation == null ? ContentLocation.DATABASE : contentLocation;
    }

    public Calendar getMigrationDate() {
        return migrationDate;
    }

    public void setMigrationDate(Calendar migrationDate) {
        this.migrationDate = migrationDate;
    }

    public String getMigrationReason() {
        return migrationReason;
    }

    public void setMigrationReason(String migrationReason) {
        this.migrationReason = migrationReason;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof InactiveMindmap))
            return false;
        InactiveMindmap that = (InactiveMindmap) o;
        return id == that.id && originalMindmapId == that.originalMindmapId;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(id);
    }

    @Override
    public String toString() {
        return "InactiveMindmap{" +
                "id=" + id +
                ", originalMindmapId=" + originalMindmapId +
                ", title='" + title + '\'' +
                ", migrationDate=" + migrationDate +
                ", migrationReason='" + migrationReason + '\'' +
                '}';
    }

    @Override
    public void readWith(@org.jetbrains.annotations.NotNull ContentReader reader) {
        this.reader = reader;
    }
}
