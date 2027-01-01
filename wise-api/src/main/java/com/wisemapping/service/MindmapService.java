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

import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.*;
import org.jetbrains.annotations.Nullable;

import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface MindmapService {

    @Nullable
    Mindmap findMindmapById(int id);

    /**
     * The map as the database has it now, also when the request loaded it before. For whoever changes its content:
     * somebody else may have saved it since then. What was set on the map loaded before is lost.
     */
    @Nullable
    Mindmap reloadMindmapById(int id);

    @NotNull
    List<Mindmap> findMindmapsByUser(@NotNull Account user);

    Mindmap getMindmapByTitle(@NotNull  String title, Account user);

    List<Collaboration> findCollaborations(@NotNull Account user);

    void updateMindmap(Mindmap mindMap, boolean saveHistory) throws WiseMappingException;

    void addMindmap(Mindmap map, Account user) throws WiseMappingException;

    void addCollaboration(@NotNull Mindmap mindmap, @NotNull String email, @NotNull CollaborationRole role, @Nullable String message)
            throws CollaborationException;

    void removeCollaboration(@NotNull Mindmap mindmap, @NotNull Collaboration collaboration) throws CollaborationException;

    void removeMindmap(@NotNull final Mindmap mindmap, @NotNull final Account user) throws WiseMappingException;

    /**
     * Deletes a map and its history whoever created it. Admin only: unlike
     * {@link #removeMindmap(Mindmap, Account)} it does not act on behalf of a collaborator.
     */
    void removeMindmapAsAdmin(@NotNull final Mindmap mindmap);

    List<MindMapHistory> findMindmapHistory(int mindmapId);

    boolean hasPermissions(@Nullable Account user, Mindmap map, CollaborationRole allowedRole);

    boolean hasPermissions(@Nullable Account user, int mapId, CollaborationRole allowedRole);

    /**
     * Whether the map is shared with the user: its creator, a collaborator of any role, or the administrator. Unlike
     * {@link #hasPermissions}, a public map is not shared with everybody.
     */
    boolean isSharedWith(@Nullable Account user, @Nullable Mindmap map);

    boolean isSharedWith(@Nullable Account user, int mapId);

    boolean isMindmapPublic(int mapId);

    /**
     * What the account may do on a map shared with it, read from the database. Empty when the map does
     * not exist or is not shared with the account, and when the account is suspended or not active: unlike {@link #hasPermissions}, a public map does not
     * make everybody a member, nor does being the administrator.
     */
    @NotNull
    Optional<MapMembership> findMembership(int accountId, int mapId);

    /**
     * The id of the map with that hash, which is what the rest of the API works with. It says nothing
     * about the map: whoever asks for it must check the permissions on the id.
     */
    @NotNull
    Optional<Integer> findMapId(@NotNull String hash);

    /** The map an old link names by its id. Access is denied when the map was created after links stopped doing it. */
    Mindmap findLegacyMindmap(int mapId);

    /** What a map is known by outside the API. */
    @NotNull
    Optional<String> findMapHash(int mapId);

    /** What is saved now: read from the database, not from a map loaded before. Empty without a map. */
    @NotNull
    Optional<SavedVersion> findSavedVersion(int mapId);

    void revertChange(@NotNull Mindmap map, int historyId) throws WiseMappingException, IOException;

    MindMapHistory findMindmapHistory(int id, int hid) throws WiseMappingException;

    void updateCollaboration(@NotNull Collaborator collaborator, @NotNull Collaboration collaboration) throws WiseMappingException;

    boolean isAdmin(@Nullable Account user);

    List<Mindmap> getAllMindmaps();

    /**
     * Get all mindmaps with pagination support (admin only)
     * @param page page number (0-based)
     * @param pageSize number of mindmaps per page
     * @return list of mindmaps for the given page
     */
    List<Mindmap> getAllMindmaps(int page, int pageSize);

    /**
     * Get all mindmaps with pagination and spam filtering support (admin only)
     * @param filterSpam filter by spam status (null for all, true for spam only, false for non-spam only)
     * @param page page number (0-based)
     * @param pageSize number of mindmaps per page
     * @return list of mindmaps for the given page
     */
    List<Mindmap> getAllMindmaps(Boolean filterSpam, int page, int pageSize);

    /**
     * Get all mindmaps with pagination, spam filtering, and date filtering support (admin only)
     * @param filterSpam filter by spam status (null for all, true for spam only, false for non-spam only)
     * @param dateFilter filter by creation date ("1" = last 1 month, "3" = last 3 months, "6" = last 6 months, "all" = no filter)
     * @param page page number (0-based)
     * @param pageSize number of mindmaps per page
     * @return list of mindmaps for the given page
     */
    List<Mindmap> getAllMindmaps(Boolean filterPublic, Boolean filterSpam, String dateFilter, int page, int pageSize);

    /**
     * Count total number of mindmaps (admin only)
     * @return total count of mindmaps
     */
    long countAllMindmaps();

    /**
     * Count total number of mindmaps with spam filtering (admin only)
     * @param filterSpam filter by spam status (null for all, true for spam only, false for non-spam only)
     * @return total count of mindmaps
     */
    long countAllMindmaps(Boolean filterSpam);

    /**
     * Count total number of mindmaps with spam filtering and date filtering (admin only)
     * @param filterSpam filter by spam status (null for all, true for spam only, false for non-spam only)
     * @param dateFilter filter by creation date ("1" = last 1 month, "3" = last 3 months, "6" = last 6 months, "all" = no filter)
     * @return total count of mindmaps
     */
    long countAllMindmaps(Boolean filterPublic, Boolean filterSpam, String dateFilter);

    /**
     * Count the mindmaps by where their content is (admin only), without the spam ones, as countAllMindmaps(false)
     * @return the count of each location, zero included
     */
    Map<ContentLocation, Long> countMindmapsByContentLocation();

    /**
     * Count the mindmaps in the bucket whose current content has no copy left in the database (admin only), without
     * the spam ones: part of the S3 count of countMindmapsByContentLocation. It reads the content column of each map
     * in the bucket, so it is slow with many maps.
     */
    long countMindmapsRemovedFromDatabase();

    /**
     * Search mindmaps with filtering and pagination (admin only)
     * @param search search term for title or description
     * @param filterPublic filter by public status (null for all)
     * @param page page number (0-based)
     * @param pageSize number of mindmaps per page
     * @return list of filtered mindmaps for the given page
     */
    List<Mindmap> searchMindmaps(String search, Boolean filterPublic, int page, int pageSize);

    /**
     * Search mindmaps with filtering and pagination including spam filter (admin only)
     * @param search search term for title or description
     * @param filterPublic filter by public status (null for all)
     * @param filterSpam filter by spam status (null for all, true for spam only, false for non-spam only)
     * @param page page number (0-based)
     * @param pageSize number of mindmaps per page
     * @return list of filtered mindmaps for the given page
     */
    List<Mindmap> searchMindmaps(String search, Boolean filterPublic, Boolean filterSpam, int page, int pageSize);

    /**
     * Count mindmaps matching search criteria (admin only)
     * @param search search term for title or description
     * @param filterPublic filter by public status (null for all)
     * @return total count of matching mindmaps
     */
    long countMindmapsBySearch(String search, Boolean filterPublic);

    /**
     * Count mindmaps matching search criteria including spam filter (admin only)
     * @param search search term for title or description
     * @param filterPublic filter by public status (null for all)
     * @param filterSpam filter by spam status (null for all, true for spam only, false for non-spam only)
     * @return total count of matching mindmaps
     */
    long countMindmapsBySearch(String search, Boolean filterPublic, Boolean filterSpam);
}
