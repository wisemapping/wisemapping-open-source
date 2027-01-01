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
package com.wisemapping.service;

import com.wisemapping.dao.MindmapManager;
import com.wisemapping.exceptions.MapCouldNotFoundException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.*;
import com.wisemapping.security.Utils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.prepost.PostAuthorize;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.io.UnsupportedEncodingException;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service("mindmapService")
@Transactional(propagation = Propagation.REQUIRED)
public class MindmapServiceImpl
        implements MindmapService {
    @Autowired
    private MindmapManager mindmapManager;
    @Autowired
    @Qualifier("userService")
    private UserService userService;
    @Autowired
    private NotificationService notificationService;
    @Value("${app.admin.user}")
    private String adminUser;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private MapContentMover mapContentMover;

    @Override
    public boolean hasPermissions(@Nullable Account user, int mapId, @NotNull CollaborationRole grantedRole) {
        final Mindmap map = mindmapManager.getMindmapById(mapId);
        return hasPermissions(user, map, grantedRole);
    }

    @Override
    public boolean isMindmapPublic(int mapId) {
        final Mindmap map = mindmapManager.getMindmapById(mapId);
        return map != null && map.isPublic();
    }

    @Override
    @NotNull
    public Optional<MapMembership> findMembership(int accountId, int mapId) {
        // Queried, not read from the collections of the map: in the request that changes the
        // collaborators, the map may be loaded with the ones it had before.
        final Collaboration collaboration = mindmapManager.findCollaboration(mapId, accountId);
        if (collaboration == null) {
            return Optional.empty();
        }
        final Account account = userService.getUserBy(accountId);
        if (account == null || account.isSuspended() || !account.isActive()) {
            return Optional.empty();
        }
        return Optional.of(new MapMembership(collaboration.hasPermissions(CollaborationRole.EDITOR)));
    }

    @Override
    @NotNull
    public Optional<Integer> findMapId(@NotNull String hash) {
        return MapHash.isValid(hash) ? mindmapManager.findMindmapId(hash) : Optional.empty();
    }

    @Override
    @NotNull
    public Optional<String> findMapHash(int mapId) {
        return mindmapManager.findMindmapHash(mapId);
    }

    @Override
    @NotNull
    public Optional<SavedVersion> findSavedVersion(int mapId) {
        return mindmapManager.findSavedVersion(mapId);
    }

    @Override
    public boolean hasPermissions(@Nullable Account user, @Nullable Mindmap map, @NotNull CollaborationRole role) {
        // In case, users should have access to public maps.
        return map != null && (isSharedWith(user, map, role) || (map.isPublic() && role == CollaborationRole.VIEWER));
    }

    @Override
    public boolean isSharedWith(@Nullable Account user, @Nullable Mindmap map) {
        return map != null && isSharedWith(user, map, CollaborationRole.VIEWER);
    }

    @Override
    public boolean isSharedWith(@Nullable Account user, int mapId) {
        return isSharedWith(user, mindmapManager.getMindmapById(mapId));
    }

    /** Whether the user has the role on the map as the administrator, its creator or a collaborator: not as a visitor. */
    private boolean isSharedWith(@Nullable Account user, @NotNull Mindmap map, @NotNull CollaborationRole role) {
        boolean result = false;
        // Admin always has access
        if (isAdmin(user)) {
            result = true;
        } else if (user != null) {
            // Check if user is the creator/owner
            if (map.isCreator(user)) {
                result = true;
            } else {
                final Optional<Collaboration> collaboration = map.findCollaboration(user);
                if (collaboration.isPresent()) {
                    result = collaboration.get().hasPermissions(role);
                }
            }
        }
        return result;
    }

    public boolean isAdmin(@Nullable Account user) {
        return user != null && user.getEmail() != null && user.getEmail().trim().equals(adminUser);
    }

    @Override
    public List<Mindmap> getAllMindmaps() {
        return mindmapManager.getAllMindmaps();
    }

    @Override
    @PreAuthorize("hasPermission(#user, 'READ')")
    public Mindmap getMindmapByTitle(String title, Account user) {
        return mindmapManager.getMindmapByTitle(title, user);
    }

    @Override
    @Nullable
    // Checked on the loaded map: checking #mapId first would load the same map twice.
    @PostAuthorize("hasPermission(returnObject, 'READ')")
    public Mindmap findMindmapById(int mapId) {
        return mindmapManager.getMindmapById(mapId);
    }

    @Override
    // Denied without a map too: a new one, one that does not exist and one that is private answer the same.
    @PostAuthorize("hasPermission(returnObject, 'READ')")
    public Mindmap findLegacyMindmap(int mapId) {
        final Mindmap mindmap = mindmapManager.getMindmapById(mapId);
        return mindmap != null && mindmap.isLegacyId() ? mindmap : null;
    }

    @Override
    @Nullable
    @PostAuthorize("hasPermission(returnObject, 'READ')")
    public Mindmap reloadMindmapById(int mapId) {
        return mindmapManager.reloadMindmap(mapId);
    }

    @NotNull
    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#user, 'READ')")
    public List<Mindmap> findMindmapsByUser(@NotNull Account user) {
        return mindmapManager.findMindmapByUser(user);
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#user, 'READ')")
    public List<Collaboration> findCollaborations(@NotNull Account user) {
        return mindmapManager.findCollaboration(user.getId());
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#mindmap, 'WRITE')")
    public void updateMindmap(@NotNull Mindmap mindmap, boolean saveHistory) throws WiseMappingException {
        if (mindmap.getTitle() == null || mindmap.getTitle().length() == 0) {
            throw new WiseMappingException("The title can not be empty");
        }
        // Check that what we received a valid mindmap...
        final String xml;
        try {
            xml = mindmap.getXmlStr().trim();
        } catch (UnsupportedEncodingException e) {
            throw new WiseMappingException("Could not be decoded.", e);
        }
        if (!xml.endsWith("</map>")) {
            throw new WiseMappingException("Map seems not to be a valid mindmap: '" + xml + "'");
        }
        mindmapManager.updateMindmap(mindmap, saveHistory);
        // Edited: what it still has in the database follows its new content to the bucket.
        mapContentMover.opened(mindmap);
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#mindmap, 'WRITE')")
    public void removeCollaboration(@NotNull Mindmap mindmap, @NotNull Collaboration collaboration)
            throws CollaborationException {
        // remove collaborator association
        final Mindmap mindMap = collaboration.getMindMap();
        if (mindMap == null || mindMap.getId() != mindmap.getId()) {
            throw new CollaborationException("Collaboration does not belong to map id:" + mindmap.getId());
        }
        final Account creator = mindMap.getCreator();
        if (creator.identityEquality(collaboration.getCollaborator())) {
            throw new CollaborationException("User is the creator and must have ownership permissions.Creator Email:"
                    + mindMap.getCreator().getEmail() + ",Collaborator:" + collaboration.getCollaborator().getEmail());
        }
        // Check if collaboration still exists in the mindmap's collection
        // It might have been already removed by a bulk delete operation
        if (!mindMap.getCollaborations().contains(collaboration)) {
            // Collaboration already removed, nothing to do
            return;
        }
        // When you delete an object from hibernate you have to delete it from *all*
        // collections it exists in...
        mindMap.removedCollaboration(collaboration);
        eventPublisher.publishEvent(new CollaboratorsChangedEvent(mindmap.getId()));
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#mindmap, 'READ')")
    public void removeMindmap(@NotNull Mindmap mindmap, @NotNull Account user) throws WiseMappingException {
        if (mindmap.getCreator().identityEquality(user)) {
            mindmapManager.removeHistoryByMindmapId(mindmap.getId(),
                    com.wisemapping.dao.MapContentGarbageManager.Reason.MAP_DELETED);
            mindmapManager.removeMindmap(mindmap);
            eventPublisher.publishEvent(new CollaboratorsChangedEvent(mindmap.getId()));
        } else {
            final Optional<Collaboration> collaboration = mindmap.findCollaboration(user);
            if (collaboration.isPresent()) {
                this.removeCollaboration(mindmap, collaboration.get());
            }
        }
    }

    @Override
    @PreAuthorize("hasRole('ADMIN')")
    public void removeMindmapAsAdmin(@NotNull Mindmap mindmap) {
        mindmapManager.removeHistoryByMindmapId(mindmap.getId(),
                    com.wisemapping.dao.MapContentGarbageManager.Reason.MAP_DELETED);
        mindmapManager.removeMindmap(mindmap);
        eventPublisher.publishEvent(new CollaboratorsChangedEvent(mindmap.getId()));
    }

    @Override
    @PreAuthorize("hasPermission(#mindmap, 'WRITE')")
    public void addMindmap(@NotNull Mindmap mindmap, @NotNull Account user) {
        final String title = mindmap.getTitle();
        if (title == null || title.length() == 0) {
            throw new IllegalArgumentException("The tile can not be empty");
        }
        // noinspection ConstantConditions
        if (user == null) {
            throw new IllegalArgumentException("User can not be null");
        }
        final Calendar creationTime = Calendar.getInstance();
        mindmap.setLastEditor(user);
        mindmap.setCreationTime(creationTime);
        mindmap.setLastModificationTime(creationTime);
        mindmap.setCreator(user);
        // Add map creator with owner permissions ...
        final Account dbUser = userService.getUserBy(user.getId());
        final Collaboration collaboration = new Collaboration(CollaborationRole.OWNER, dbUser, mindmap);
        mindmap.getCollaborations().add(collaboration);
        mindmapManager.addMindmap(dbUser, mindmap);
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#mindmap, 'WRITE')")
    public void addCollaboration(@NotNull Mindmap mindmap, @NotNull String email, @NotNull CollaborationRole role,
            @Nullable String message)
            throws CollaborationException {
        // Validate input
        validateCollaborationRequest(mindmap, email, role);
        // Get or create collaborator
        final Collaborator collaborator = addCollaborator(email);
        // Check if collaboration already exists BEFORE creating it
        final Collaboration existingCollaboration = mindmapManager.findCollaboration(mindmap.getId(),
                collaborator.getId());
        // Read before the next step, which changes the role in place: the labels and the star of the person stay.
        final boolean isChanged = existingCollaboration == null || existingCollaboration.getRole() != role;
        // Use DAO's find-or-create pattern to prevent constraint violations
        final Collaboration collaboration = mindmapManager.findOrCreateCollaboration(mindmap, collaborator, role);
        eventPublisher.publishEvent(new CollaboratorsChangedEvent(mindmap.getId()));
        if (isChanged) {
            final Account user = Utils.getUser();
            afterCommit(() -> notificationService.newCollaboration(collaboration, mindmap, user, message));
        }
    }

    /** The mail server may take seconds, and until the commit nobody else sees the change nor can change the map. */
    private static void afterCommit(@NotNull Runnable task) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            task.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                task.run();
            }
        });
    }

    private void validateCollaborationRequest(@NotNull Mindmap mindmap, @NotNull String email,
            @NotNull CollaborationRole role)
            throws CollaborationException {
        final Collaborator owner = mindmap.getCreator();
        if (owner.getEmail().equals(email)) {
            throw new CollaborationException("The user " + owner.getEmail() + " is the owner");
        }
        if (role == CollaborationRole.OWNER) {
            throw new CollaborationException("Ownership can not be modified");
        }
    }

    private Collaborator addCollaborator(@NotNull String email) {
        // Find existing collaborator or create new one
        Collaborator collaborator = mindmapManager.findCollaborator(email);
        if (collaborator == null) {
            collaborator = new Collaborator();
            collaborator.setEmail(email);
            collaborator.setCreationDate(Calendar.getInstance());
            mindmapManager.addCollaborator(collaborator);
        }
        return collaborator;
    }

    @Override
    // Not READ: the history of a public map has what it was before being published.
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#mapId, 'SHARED')")
    public List<MindMapHistory> findMindmapHistory(int mapId) {
        return mindmapManager.getHistoryFrom(mapId);
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#mindmap, 'WRITE')")
    public void revertChange(@NotNull Mindmap mindmap, int historyId)
            throws WiseMappingException {
        final MindMapHistory history = mindmapManager.getHistory(historyId);
        if (history == null || history.getMindmapId() != mindmap.getId()) {
            throw new MapCouldNotFoundException("History could not be found. Id:" + historyId);
        }
        mindmap.setZippedXml(history.getZippedXml());
        updateMindmap(mindmap, true);
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#mapId, 'SHARED')")
    public MindMapHistory findMindmapHistory(int mapId, int hid) throws WiseMappingException {
        final List<MindMapHistory> mindmapHistory = this.findMindmapHistory(mapId);
        MindMapHistory result = null;
        for (MindMapHistory history : mindmapHistory) {
            if (history.getId() == hid) {
                result = history;
                break;
            }
        }
        if (result == null) {
            throw new WiseMappingException("History could not be found for mapid=" + mapId + ",hid" + hid);
        }
        return result;
    }

    @Override
    @PreAuthorize("hasAnyRole('USER', 'ADMIN') && hasPermission(#collaborator, 'WRITE')")
    public void updateCollaboration(@NotNull Collaborator collaborator, @NotNull Collaboration collaboration)
            throws WiseMappingException {
        if (!collaborator.identityEquality(collaboration.getCollaborator())) {
            throw new WiseMappingException("No enough permissions for this operation.");
        }
        mindmapManager.updateCollaboration(collaboration);
    }

    public void setMindmapManager(MindmapManager mindmapManager) {
        this.mindmapManager = mindmapManager;
    }

    public void setUserService(UserService userService) {
        this.userService = userService;
    }

    public void setNotificationService(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    public void setAdminUser(@NotNull String adminUser) {
        this.adminUser = adminUser;
    }

    @NotNull
    public String getAdminUser() {
        return adminUser;
    }

    @Override
    public List<Mindmap> getAllMindmaps(int page, int pageSize) {
        int offset = page * pageSize;
        return mindmapManager.getAllMindmaps(offset, pageSize);
    }

    @Override
    public long countAllMindmaps() {
        return mindmapManager.countAllMindmaps();
    }

    @Override
    public List<Mindmap> searchMindmaps(String search, Boolean filterPublic, int page, int pageSize) {
        int offset = page * pageSize;
        return mindmapManager.searchMindmaps(search, filterPublic, offset, pageSize);
    }

    @Override
    public long countMindmapsBySearch(String search, Boolean filterPublic) {
        return mindmapManager.countMindmapsBySearch(search, filterPublic);
    }

    @Override
    public List<Mindmap> getAllMindmaps(Boolean filterSpam, int page, int pageSize) {
        int offset = page * pageSize;
        return mindmapManager.getAllMindmaps(filterSpam, offset, pageSize);
    }

    @Override
    public List<Mindmap> getAllMindmaps(Boolean filterPublic, Boolean filterSpam, String dateFilter,
            int page, int pageSize) {
        int offset = page * pageSize;
        return mindmapManager.getAllMindmaps(filterPublic, filterSpam, dateFilter, offset, pageSize);
    }

    @Override
    public long countAllMindmaps(Boolean filterSpam) {
        return mindmapManager.countAllMindmaps(filterSpam);
    }

    @Override
    public long countAllMindmaps(Boolean filterPublic, Boolean filterSpam, String dateFilter) {
        return mindmapManager.countAllMindmaps(filterPublic, filterSpam, dateFilter);
    }

    @Override
    public Map<ContentLocation, Long> countMindmapsByContentLocation() {
        return mindmapManager.countMindmapsByContentLocation();
    }

    @Override
    public long countMindmapsRemovedFromDatabase() {
        return mindmapManager.countMindmapsRemovedFromDatabase();
    }

    @Override
    public List<Mindmap> searchMindmaps(String search, Boolean filterPublic, Boolean filterSpam, int page,
            int pageSize) {
        int offset = page * pageSize;
        return mindmapManager.searchMindmaps(search, filterPublic, filterSpam, offset, pageSize);
    }

    @Override
    public long countMindmapsBySearch(String search, Boolean filterPublic, Boolean filterSpam) {
        return mindmapManager.countMindmapsBySearch(search, filterPublic, filterSpam);
    }
}
