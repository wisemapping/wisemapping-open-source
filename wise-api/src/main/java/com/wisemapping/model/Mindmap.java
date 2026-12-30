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

import com.wisemapping.exceptions.AccessDeniedSecurityException;
import com.wisemapping.exceptions.InvalidMindmapException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.util.ZipUtils;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import jakarta.persistence.*;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.io.IOException;
import java.io.Serializable;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Entity
@Table(name = "mindmap")
// Only what changed: a save of the content must not put back whether the map was public when it was read.
@DynamicUpdate
@NamedQueries({
    @NamedQuery(
        name = "Mindmap.findPublicMindmaps",
        query = "SELECT m FROM Mindmap m JOIN m.creator c WHERE m.isPublic = true AND c.suspended = false"
    ),
    @NamedQuery(
        name = "Mindmap.countAllPublicMindmaps",
        query = "SELECT COUNT(m) FROM Mindmap m WHERE m.isPublic = true"
    ),
    @NamedQuery(
        name = "Mindmap.getAllMindmaps",
        query = "SELECT m FROM Mindmap m ORDER BY m.creationTime DESC"
    ),
    @NamedQuery(
        name = "Mindmap.countAllMindmaps",
        query = "SELECT COUNT(m) FROM Mindmap m"
    )
})
public class Mindmap implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    /** What the map is known by outside the API, which never shows its id: see {@link MapHash}. */
    @Column(name = "map_hash", unique = true, updatable = false, length = 32)
    private String hash;

    /** Whether it is from when maps were known by their id: the links with it still open the map. */
    @Column(name = "legacy_id", nullable = false, updatable = false)
    private boolean legacyId;

    @Column(name = "creation_date")
    private Calendar creationTime;

    @Column(name = "edition_date")
    private Calendar lastModificationTime;

    @ManyToOne(fetch = FetchType.EAGER)
    @Fetch(FetchMode.JOIN)
    @JoinColumn(name = "creator_id")
    @JsonIgnore
    private Account creator;

    @ManyToOne
    @JoinColumn(name = "last_editor_id", nullable = false)
    @NotFound(action = NotFoundAction.IGNORE)
    @JsonIgnore
    private Account lastEditor;

    private String description;

    @Column(name = "public")
    private boolean isPublic;

    @OneToOne(mappedBy = "mindmap", cascade = CascadeType.ALL, fetch = FetchType.LAZY, orphanRemoval = true)
    @JsonIgnore
    private MindmapSpamInfo spamInfo;

    @OneToMany(mappedBy = "mindMap", orphanRemoval = true, cascade = {CascadeType.ALL}, fetch = FetchType.LAZY)
    @Fetch(FetchMode.SUBSELECT)
    @JsonIgnore
    private Set<Collaboration> collaborations = new HashSet<>();

    @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.REFRESH, CascadeType.MERGE}, fetch = FetchType.LAZY)
    @Fetch(FetchMode.SUBSELECT)
    @BatchSize(size = 50)
    @JoinTable(
            name = "r_label_mindmap",
            joinColumns = @JoinColumn(name = "mindmap_id"),
            inverseJoinColumns = @JoinColumn(name = "label_id"))
    @JsonIgnore
    private Set<MindmapLabel> labels = new LinkedHashSet<>();

    private String title;

    @OneToOne(mappedBy = "mindmap", cascade = CascadeType.ALL, fetch = FetchType.LAZY, orphanRemoval = true)
    @JsonIgnore
    private MindmapXml mindmapXml;

    /** Where its content and its history are: see {@link ContentLocation}. */
    @Column(name = "content_store")
    @Convert(converter = ContentLocationConverter.class)
    private ContentLocation contentLocation;

    @Column(name = "content_store_changed_at")
    private Calendar contentLocationChangedAt;

    @Formula("(select count(distinct c.id) from collaboration c where c.mindmap_id = id)")
    private int collaboratorCount;

    @Transient
    private Calendar storedTime;

    @Transient
    private Account storedEditor;

    public Mindmap() {
    }

    @PrePersist
    void created() {
        if (hash == null) {
            hash = MapHash.create();
        }
    }

    @PostLoad
    void loaded() {
        storedTime = lastModificationTime;
        storedEditor = lastEditor;
    }

    /**
     * What a save of the map replaces: the content it was read with, in the column or in the bucket, and its
     * version.
     *
     * @param zippedXml  the column, empty when the content is only in the bucket
     * @param storageKey its object in the bucket, null while it is in the column
     */
    public record StoredContent(@NotNull byte[] zippedXml, @Nullable String storageKey, @NotNull String version,
                                @NotNull Calendar savedAt, @Nullable Account editor) {
    }

    /** The content that the map was loaded with, when it is another one now. */
    @JsonIgnore
    @NotNull
    public Optional<StoredContent> getReplacedContent() {
        final MindmapXml.Stored stored = mindmapXml == null ? null : mindmapXml.getStored();
        if (stored == null || storedTime == null) {
            return Optional.empty();
        }
        // As MindmapXml#getContentVersion: the one kept only for a content in the bucket.
        final String version = stored.storageKey() != null && stored.contentVersion() != null
                ? stored.contentVersion() : ContentVersion.ofZipped(stored.column());
        return version.equals(getContentVersion()) ? Optional.empty()
                : Optional.of(new StoredContent(stored.column(), stored.storageKey(), version, storedTime, storedEditor));
    }

    /** The {@link ContentVersion} of its content, without reading the bucket. */
    @JsonIgnore
    @NotNull
    public String getContentVersion() {
        return mindmapXml == null ? ContentVersion.ofZipped(new byte[]{}) : mindmapXml.getContentVersion();
    }

    @JsonIgnore
    @NotNull
    public ContentLocation getContentLocation() {
        return contentLocation == null ? ContentLocation.DATABASE : contentLocation;
    }

    /** Where its content is now. */
    public void setContentLocation(@NotNull ContentLocation location) {
        if (contentLocation != location) {
            contentLocation = location;
            contentLocationChangedAt = Calendar.getInstance();
        }
    }

    @JsonIgnore
    @Nullable
    public Calendar getContentLocationChangedAt() {
        return contentLocationChangedAt;
    }

    public void setUnzipXml(@NotNull byte[] value) {
        try {
            final byte[] zip = ZipUtils.bytesToZip(value);
            this.setZippedXml(zip);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public void setXmlStr(@NotNull String xml) throws InvalidMindmapException {
        // Is a valid mindmap ... ?
        MindmapUtils.verifyMindmap(xml);
        this.setUnzipXml(xml.getBytes(StandardCharsets.UTF_8));
    }

    @NotNull
    public byte[] getUnzipXml() {
        byte[] result = new byte[]{};
        final byte[] zip = this.getZippedXml();
        if (zip.length > 0) {
            try {
                result = ZipUtils.zipToBytes(zip);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return result;
    }

    @NotNull
    public String getXmlStr() throws UnsupportedEncodingException {
        return new String(this.getUnzipXml(), StandardCharsets.UTF_8);
    }

    @NotNull
    public byte[] getZippedXml() {
        if (mindmapXml == null) {
            return new byte[]{};
        }
        return mindmapXml.getZippedXml();
    }

    public void setZippedXml(@NotNull byte[] value) {
        ensureXmlContainer().setZippedXml(value);
    }

    /** The content of another row, such as that of an archived map, kept where it is: see {@link MindmapXml#takeContent}. */
    public void takeContent(@NotNull byte[] column, @Nullable String storageKey, @Nullable String contentVersion) {
        ensureXmlContainer().takeContent(column, storageKey, contentVersion);
    }

    @JsonIgnore
    public MindmapXml getMindmapXml() {
        return mindmapXml;
    }

    public void setMindmapXml(MindmapXml mindmapXml) {
        this.mindmapXml = mindmapXml;
        if (mindmapXml != null && mindmapXml.getMindmap() != this) {
            mindmapXml.setMindmap(this);
        }
    }

    private MindmapXml ensureXmlContainer() {
        if (mindmapXml == null) {
            mindmapXml = new MindmapXml(this);
        }
        return mindmapXml;
    }

    public Set<Collaboration> getCollaborations() {
        return collaborations;
    }

    public void setCollaborations(Set<Collaboration> collaborations) {
        this.collaborations = collaborations;
    }

    public void addCollaboration(@NotNull Collaboration collaboration) {
        collaborations.add(collaboration);
    }

    public void removedCollaboration(@NotNull Collaboration collaboration) {
        // https://stackoverflow.com/questions/25125210/hibernate-persistentset-remove-operation-not-working
        this.collaborations.remove(collaboration);
        // Set mindMap to null to maintain referential integrity before deletion
        // This prevents the collaboration from being in an inconsistent state
        collaboration.setMindMap(null);
    }

    public void removedCollaboration(@NotNull Set<Collaboration> collaborations) {
        this.collaborations.removeAll(collaborations);
    }

    @NotNull
    public Set<MindmapLabel> getLabels() {
        return labels;
    }

    public void setLabels(@NotNull final Set<MindmapLabel> labels) {
        this.labels = labels;
    }

    public void addLabel(@NotNull final MindmapLabel label) {
        this.labels.add(label);
    }

    public int getCollaboratorCount() {
        return collaboratorCount;
    }

    public Optional<Collaboration> findCollaboration(@NotNull Collaborator collaborator) {
        return this.collaborations
                .stream()
                .filter(c -> c.getCollaborator().identityEquality(collaborator))
                .findAny();
    }

    @Nullable
    public Collaboration findCollaboration(@NotNull String email) {
        Collaboration result = null;
        for (Collaboration collaboration : collaborations) {
            if (collaboration.getCollaborator().getEmail().equals(email)) {
                result = collaboration;
                break;
            }
        }
        return result;
    }

    public boolean isCreator(@NotNull Account user) {
        return this.getCreator() != null && this.getCreator().identityEquality(user);
    }

    public boolean isPublic() {
        return isPublic;
    }


    public void setPublic(boolean isPublic) {
        this.isPublic = isPublic;
    }

    public boolean isSpamDetected() {
        return spamInfo != null && spamInfo.isSpamDetected();
    }

    public void setSpamDetected(boolean spamDetected) {
        if (spamInfo == null) {
            spamInfo = new MindmapSpamInfo(this);
        }
        spamInfo.setSpamDetected(spamDetected);
    }

    public String getSpamDescription() {
        return spamInfo != null ? spamInfo.getSpamDescription() : null;
    }

    public void setSpamDescription(String spamDescription) {
        if (spamInfo == null) {
            spamInfo = new MindmapSpamInfo(this);
        }
        spamInfo.setSpamDescription(spamDescription);
    }

    public int getSpamDetectionVersion() {
        return spamInfo != null ? spamInfo.getSpamDetectionVersion() : 0;
    }

    public void setSpamDetectionVersion(int spamDetectionVersion) {
        if (spamInfo == null) {
            spamInfo = new MindmapSpamInfo(this);
        }
        spamInfo.setSpamDetectionVersion(spamDetectionVersion);
    }

    public SpamStrategyType getSpamTypeCode() {
        return spamInfo != null ? spamInfo.getSpamTypeCode() : null;
    }

    public void setSpamTypeCode(SpamStrategyType spamTypeCode) {
        if (spamInfo == null) {
            spamInfo = new MindmapSpamInfo(this);
        }
        spamInfo.setSpamTypeCode(spamTypeCode);
    }

    public MindmapSpamInfo getSpamInfo() {
        return spamInfo;
    }

    public void setSpamInfo(MindmapSpamInfo spamInfo) {
        this.spamInfo = spamInfo;
        if (spamInfo != null && spamInfo.getMindmap() != this) {
            spamInfo.setMindmap(this);
        }
    }

    public Calendar getLastModificationTime() {
        return lastModificationTime;
    }

    public void setLastModificationTime(Calendar lastModificationTime) {
        this.lastModificationTime = lastModificationTime;
    }

    @Nullable
    public Account getLastEditor() {
        return lastEditor;
    }

    public void setLastEditor(@Nullable Account lastEditor) {
        this.lastEditor = lastEditor;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    /** Null until the map is saved for the first time. */
    public String getHash() {
        return hash;
    }

    public void setHash(@Nullable String hash) {
        this.hash = hash;
    }

    public boolean isLegacyId() {
        return legacyId;
    }

    public void setLegacyId(boolean legacyId) {
        this.legacyId = legacyId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    @NotNull
    public String getXmlAsJsLiteral()
            throws IOException {
        String xml = this.getXmlStr();

        xml = xml.replace("'", "\\'");
        xml = xml.replace("\n", "\\n");
        xml = xml.replace("\r", "");

        xml = xml.replace("\\b", "\\\\b");
        xml = xml.replace("\\t", "\\\\t");
        xml = xml.replace("\\r", "\\\\r");
        xml = xml.replace("\\f", "\\\\f");
        xml = xml.trim();
        return xml;
    }


    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Calendar getCreationTime() {
        return creationTime;
    }

    public void setCreationTime(Calendar creationTime) {
        this.creationTime = creationTime;
    }

    public void setCreator(@NotNull Account creator) {
        this.creator = creator;
    }

    public Account getCreator() {
        return creator;
    }

    @Nullable
    private CollaborationProperties findUserProperty(@NotNull Collaborator collaborator) {
        final Optional<Collaboration> collaboration = this.findCollaboration(collaborator);
        return collaboration.map(Collaboration::getCollaborationProperties).orElse(null);
    }

    public void setStarred(@NotNull Collaborator collaborator, boolean value) throws WiseMappingException {
        final CollaborationProperties collaborationProperties = findCollaborationProperties(collaborator);
        collaborationProperties.setStarred(value);
    }

    @NotNull
    public CollaborationProperties findCollaborationProperties(@NotNull Collaborator collaborator) throws WiseMappingException {
        return Objects.requireNonNull(this.findCollaborationProperties(collaborator, true));
    }

    @Nullable
    public CollaborationProperties findCollaborationProperties(@NotNull Collaborator collaborator, boolean forceCheck) throws WiseMappingException {
        if (collaborator == null) {
            throw new IllegalStateException("Collaborator can not be null");
        }

        final Optional<Collaboration> collaboration = this.findCollaboration(collaborator);
        CollaborationProperties result = null;
        if (collaboration.isPresent()) {
            result = collaboration.get().getCollaborationProperties();
        } else {
            if (forceCheck)
                throw new AccessDeniedSecurityException("Collaborator " + collaborator.getEmail() + " could not access " + this.getId());
        }
        return result;
    }

    public boolean isStarred(@NotNull Collaborator collaborator) {
        final CollaborationProperties collaboratorProperty = this.findUserProperty(collaborator);
        return collaboratorProperty != null && collaboratorProperty.getStarred();
    }

    public static String getDefaultMindmapXml(@NotNull final String title) {
        return getDefaultMindmapXml(title, MapLayout.MINDMAP);
    }

    public static String getDefaultMindmapXml(@NotNull final String title, @NotNull final MapLayout layout) {
        return "<map version=\"tango\" theme=\"prism\" layout=\"" + layout.getXmlValue() + "\">" +
                "<topic central=\"true\" text=\"" +
                escapeXmlAttribute(title) +
                "\"/></map>";
    }

    static private String escapeXmlAttribute(String attValue) {
        // Hack: Find out of the box function.
        String result = attValue.replace("&", "&amp;");
        result = result.replace("<", "&lt;");
        result = result.replace(">", "&gt;");
        result = result.replace("\"", "&quot;");
        return result;
    }

    public Mindmap shallowClone() {
        final Mindmap result = new Mindmap();
        result.setDescription(this.getDescription());
        result.setTitle(this.getTitle());
        result.setUnzipXml(this.getUnzipXml());

        return result;
    }

    public boolean hasPermissions(@Nullable Collaborator collaborator, @NotNull CollaborationRole role) {
        boolean result = false;
        if (collaborator != null) {
            final Optional<Collaboration> collaboration = this.findCollaboration(collaborator);
            if (collaboration.isPresent()) {
                result = collaboration.get().hasPermissions(role);
            }
        }
        return result;

    }

    public boolean hasLabel(@NotNull final String name) {
        for (MindmapLabel label : this.labels) {
            if (label.getTitle().equals(name)) {
                return true;
            }
        }
        return false;
    }

    public void removeLabel(@NotNull final MindmapLabel label) {
        this.labels.remove(label);
    }
}
