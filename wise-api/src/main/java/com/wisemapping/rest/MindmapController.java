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

package com.wisemapping.rest;

import com.wisemapping.collaboration.MapRoomService;
import com.wisemapping.collaboration.MapRoomService.SharedDocument;
import com.wisemapping.exceptions.*;
import com.wisemapping.mindmap.MapPreviewDocument;
import com.wisemapping.model.*;
import com.wisemapping.rest.model.*;
import com.wisemapping.security.Utils;
import com.wisemapping.service.*;
import com.wisemapping.service.SpamDetectionService;
import com.wisemapping.service.spam.MapContentStamp;
import com.wisemapping.service.spam.SpamContentExtractor;
import com.wisemapping.service.spam.SpamDetectionResult;
import com.wisemapping.validator.MapInfoValidator;
import com.wisemapping.validator.HtmlContentValidator;
import com.wisemapping.view.MindMapBean;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.validator.routines.EmailValidator;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.resilience4j.ratelimiter.annotation.RateLimiter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/restful/maps")
public class MindmapController {
    private static final Logger logger = LoggerFactory.getLogger(MindmapController.class);

    private static final String LATEST_HISTORY_REVISION = "latest";

    // ObjectMapper is thread-safe once configured; isShowcaseModeEnabled used to
    // build a new one on every call.
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Qualifier("mindmapService")
    @Autowired
    private MindmapService mindmapService;

    @Qualifier("labelService")
    @Autowired
    private LabelService labelService;

    @Qualifier("userService")
    @Autowired
    private UserService userService;

    @Autowired
    private MapRoomService mapRoomService;

    @Autowired
    private MapContentMover mapContentMover;

    @Autowired
    private SaveLimiter saveLimiter;

    @Autowired
    private InvitationLimiter invitationLimiter;

    @Autowired
    private SpamDetectionService spamDetectionService;

    @Autowired
    private MapContentStamp contentStamp;

    @Autowired
    private HtmlContentValidator htmlContentValidator;

    @Autowired
    private SpamContentExtractor spamContentExtractor;


    @Autowired
    private MetricsService metricsService;

    @Value("${app.accounts.max-inactive:10}")
    private int maxAccountsInactive;

    @Value("${app.mindmap.note.max-length:10000}")
    private int maxNoteLength;
    
    @Value("${app.mindmap.list.max-size:500}")
    private int maxMindmapListSize;

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.GET, value = "/{id}", produces = { "application/json" })
    @ResponseBody
    public RestMindmap retrieve(@PathVariable String id) throws WiseMappingException {
        final Account user = Utils.getUser(true);
        final Mindmap mindMap = findMindmapById(id);
        return new RestMindmap(mindMap, user);
    }

    /**
     * The map that the id in an old link is of, as {@code {"id": "<hash>"}}: maps were once known by the id
     * they have in the database. The id of a map created since then answers as that of a map that does not exist.
     */
    @PreAuthorize("permitAll()")
    @RequestMapping(method = RequestMethod.GET, value = "/legacy/{legacyId}", produces = { "application/json" })
    @ResponseBody
    public Map<String, String> retrieveLegacy(@PathVariable int legacyId) {
        return Map.of("id", mindmapService.findLegacyMindmap(legacyId).getHash());
    }

    @PreAuthorize("permitAll()")
    @RequestMapping(method = RequestMethod.GET, value = "/{id}/metadata", produces = { "application/json" })
    @ResponseBody
    public RestMindmapMetadata retrieveMetadata(@PathVariable String id,
            @RequestParam(required = false, defaultValue = "false") boolean xml) throws WiseMappingException {
        final Account user = Utils.getUser(false);
        final Mindmap mindmap = findMindmapById(id);

        // If it's not authenticated and map is spam-detected, block access
        if (user == null && mindmap.isSpamDetected()) {
            throw new SpamContentException(mindmap, true);
        }

        // For private maps, check if user has permission to access
        if (!mindmap.isPublic() && !mindmapService.hasPermissions(user, mindmap, CollaborationRole.VIEWER)) {
            throw new AccessDeniedSecurityException("You do not have enough right access to see this map");
        }

        // For public maps, check if the creator is not suspended
        if (mindmap.isPublic() && mindmap.getCreator().isSuspended()) {
            throw new AccessDeniedSecurityException(
                    "This map is no longer available because the creator's account has been suspended.",
                    "SUSPENDED_USER_MAP_NOT_AVAILABLE");
        }

        final MindMapBean mindMapBean = new MindMapBean(mindmap, user);

        Collaborator collaborator = null;
        if (user != null) {
            collaborator = user;
        }

        RestMindmapMetadata metadata;
        if (mindmap.isPublic() && collaborator == null) {
            metadata = RestMindmapMetadata.createPublic(mindmap, mindMapBean.getProperties());
        } else {
            metadata = RestMindmapMetadata.create(mindmap, collaborator, mindMapBean.getProperties());
        }

        if (xml) {
            final Optional<SharedDocument> shared = mapRoomService.findSharedDocument(mindmap.getId());
            metadata.setXml(shared.isPresent() ? shared.get().xml() : getMapXmlString(mindmap));
            metadata.setSequence(shared.map(SharedDocument::sequence).orElse(null));
            metadata.setVersion(mindmap.getContentVersion());
        }

        return metadata;
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.GET, value = { "", "/" }, produces = { "application/json" })
    public RestMindmapList retrieveList(@RequestParam(required = false) String q, HttpServletRequest request) {
        long startTime = System.currentTimeMillis();
        if (logger.isTraceEnabled()) {
            logger.trace("retrieveList: Starting execution");
        }

        final Account user = Utils.getUser(true);
        
        final MindmapFilter filter = MindmapFilter.parse(q);
        
        List<Mindmap> mindmaps = mindmapService.findMindmapsByUser(user);
        
        // Safety check: Limit the number of mindmaps loaded to prevent memory issues
        int originalSize = mindmaps.size();
        if (originalSize > maxMindmapListSize) {
            logger.warn("User {} has {} mindmaps, limiting to {} to prevent memory issues. " +
                       "Consider implementing pagination for better performance.",
                       user.getEmail(), originalSize, maxMindmapListSize);
            mindmaps = mindmaps.stream()
                    .limit(maxMindmapListSize)
                    .collect(java.util.stream.Collectors.toList());
        }
        
        final Map<Integer, Collaboration> collaborationsByMap = buildCollaborationsByMindmap(mindmaps, user);
        
        long stepStart = System.currentTimeMillis();
        mindmaps = mindmaps
                .stream()
                .filter(m -> filter.accept(m, user, collaborationsByMap.get(m.getId()))).toList();
        if (logger.isTraceEnabled()) {
            logger.trace("retrieveList: filter.accept completed in {}ms, {} mindmaps after filtering",
                    System.currentTimeMillis() - stepStart, mindmaps.size());
        }

        stepStart = System.currentTimeMillis();
        final RestMindmapList response = new RestMindmapList(mindmaps, user, collaborationsByMap);
        if (logger.isTraceEnabled()) {
            logger.trace("retrieveList: RestMindmapList creation completed in {}ms",
                    System.currentTimeMillis() - stepStart);
            logger.trace("retrieveList: Total execution time {}ms", System.currentTimeMillis() - startTime);
        }
        return response;
    }

    private Map<Integer, Collaboration> buildCollaborationsByMindmap(@NotNull List<Mindmap> mindmaps,
            @NotNull Account user) {
        final Map<Integer, Collaboration> result = new HashMap<>(mindmaps.size());
        for (Mindmap mindmap : mindmaps) {
            mindmap.findCollaboration(user).ifPresent(collaboration -> result.put(mindmap.getId(), collaboration));
        }
        return result;
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.GET, value = "/{id}/history/", produces = { "application/json" })
    public RestMindmapHistoryList fetchHistory(@PathVariable String id) {
        final List<MindMapHistory> histories = mindmapService.findMindmapHistory(findMapId(id));
        final RestMindmapHistoryList result = new RestMindmapHistoryList();
        for (MindMapHistory history : histories) {
            result.addHistory(new RestMindmapHistory(history));
        }
        return result;
    }

    @RequestMapping(method = RequestMethod.PUT, value = "/{id}/document", consumes = {
            "application/json" }, produces = { "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    public void updateDocument(@RequestBody RestMindmap restMindmap, @PathVariable String id,
            @RequestParam(required = false) boolean minor,
            @RequestHeader(name = MapVersion.HEADER, required = false) @Nullable String editedVersion,
            @RequestParam(required = false) @Nullable String base,
            @NotNull HttpServletResponse response) throws WiseMappingException, IOException {

        // In a header, the address is always the same, and a browser on another origin asks for permission
        // (a CORS preflight) once and not before each save. The first editors sent it as a parameter.
        final String version = editedVersion != null ? editedVersion : base;
        final Account user = Utils.getUser(true);
        saveLimiter.check(user.getId());

        // Validate arguments ...
        final String properties = restMindmap.getProperties();
        if (properties == null) {
            throw new IllegalArgumentException("Map properties can not be null");
        }

        // Both before taking the seat, which a refused save must not keep from the rest, and after it,
        // when nobody else can save any more.
        final int mapId = findMapId(id);
        final String xml = restMindmap.getXml();
        checkIsLastVersion(mapId, version, xml, user);
        checkCanEdit(findMindmapById(id), user);
        mapRoomService.changeContent(mapId, user, () -> {
            checkIsLastVersion(mapId, version, xml, user);
            final Mindmap mindmap = reloadToEdit(mapId, user);
            htmlContentValidator.validateMapXml(mapId, xml);

            // Update collaboration properties ...
            final CollaborationProperties collaborationProperties = mindmap.findCollaborationProperties(user);
            collaborationProperties.setMindmapProperties(properties);
            saveContent(mindmap, xml, minor, user);
            final String savedVersion = mindmap.getContentVersion();
            response.setHeader(MapVersion.HEADER, savedVersion);
            return savedVersion;
        });
    }

    /** The caller has validated the XML: what is set on the map may reach the database before the save. */
    private void saveContent(@NotNull Mindmap mindmap, @NotNull String xml, boolean minor, @NotNull Account user)
            throws WiseMappingException {
        mindmap.setXmlStr(xml);
        saveMindmapDocument(minor, mindmap, user);
    }

    /**
     * The map to change its content, once nobody else can: while the request waited for that, somebody may have
     * saved it, or taken the permission away.
     */
    @NotNull
    private Mindmap reloadToEdit(int id, @NotNull Account user) throws WiseMappingException {
        final Mindmap result = mindmapService.reloadMindmapById(id);
        if (result == null) {
            throw new MapCouldNotFoundException("Map could not be found.");
        }
        checkCanEdit(result, user);
        return result;
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(value = "/{id}/history/{hid}", method = RequestMethod.POST)
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void updateRevertMindmap(@PathVariable String id, @PathVariable String hid)
            throws WiseMappingException, IOException {
        final Account user = Utils.getUser(true);
        checkCanEdit(findMindmapById(id), user);

        final int mapId = findMapId(id);
        mapRoomService.replaceContent(mapId, user, () -> {
            final Mindmap mindmap = reloadToEdit(mapId, user);
            if (LATEST_HISTORY_REVISION.equals(hid)) {
                // Revert to the latest stored version ...
                List<MindMapHistory> mindmapHistory = mindmapService.findMindmapHistory(mindmap.getId());
                if (mindmapHistory.size() > 0) {
                    final MindMapHistory mindMapHistory = mindmapHistory.get(0);
                    mindmap.setZippedXml(mindMapHistory.getZippedXml());
                    // With an entry in the history of what it replaces, however recent the last one is.
                    saveMindmapDocument(false, mindmap, user);
                }
            } else {
                // It is a change of the caller's, as any other save.
                mindmap.setLastModificationTime(Calendar.getInstance());
                mindmap.setLastEditor(user);
                mindmapService.revertChange(mindmap, Integer.parseInt(hid));
            }
            return null;
        });
    }

    @PreAuthorize("permitAll()")
    @RequestMapping(method = RequestMethod.GET, value = { "/{id}/document/xml",
            "/{id}/document/xml-pub" }, produces = { "application/xml; charset=UTF-8" })
    @ResponseBody
    public byte[] retrieveDocument(@PathVariable String id, @NotNull HttpServletResponse response)
            throws WiseMappingException, IOException {
        final Mindmap mindmap = findDocumentToRead(id);

        // While several people edit it, the last changes are not in the database yet.
        final Optional<SharedDocument> shared = mapRoomService.findSharedDocument(mindmap.getId());
        shared.ifPresent(document -> response.setHeader(SharedDocument.HEADER, document.sequence()));
        String xmlStr = shared.isPresent() ? shared.get().xml() : getMapXmlString(mindmap);
        response.setHeader(MapVersion.HEADER, mindmap.getContentVersion());
        setDownloadOnly(response);
        // Opened in the editor or as a public map, not by a preview or a list: the most used maps move first.
        mapContentMover.opened(mindmap);
        return xmlStr.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The map with only what its preview draws (see {@link MapPreviewDocument}), to whoever may read the whole one.
     * {@code 204 No Content} when it has no preview.
     */
    @PreAuthorize("permitAll()")
    @RequestMapping(method = RequestMethod.GET, value = "/{id}/document/preview", produces = {
            "application/xml; charset=UTF-8" })
    @ResponseBody
    public ResponseEntity<byte[]> retrievePreviewDocument(@PathVariable String id,
            @NotNull HttpServletResponse response) throws WiseMappingException {
        final Mindmap mindmap = findDocumentToRead(id);
        final Optional<SharedDocument> shared = mapRoomService.findSharedDocument(mindmap.getId());
        final String xml = shared.isPresent() ? shared.get().xml() : getMapXmlString(mindmap);
        setDownloadOnly(response);
        return MapPreviewDocument.of(xml)
                .map(preview -> ResponseEntity.ok(preview.getBytes(StandardCharsets.UTF_8)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** The map, if whoever asks may read its document. */
    @NotNull
    private Mindmap findDocumentToRead(@NotNull String id) throws WiseMappingException {
        final Account user = Utils.getUser(false);
        final Mindmap mindmap = findMindmapById(id);

        // If it's not authenticated and map is spam-detected, block access
        if (user == null && mindmap.isSpamDetected()) {
            throw new SpamContentException(mindmap, true);
        }

        // For public maps, check if the creator is not suspended
        if (mindmap.isPublic() && mindmap.getCreator().isSuspended()) {
            throw new AccessDeniedSecurityException(
                    "This map is no longer available because the creator's account has been suspended.",
                    "SUSPENDED_USER_MAP_NOT_AVAILABLE");
        }
        return mindmap;
    }

    /**
     * Map documents hold user-supplied XML: a browser that opens one must download it, not
     * render it on the app's origin. The editor reads them with fetch(), which ignores this.
     */
    static void setDownloadOnly(@NotNull HttpServletResponse response) {
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"mindmap.xml\"");
    }

    /**
     * Retrieves the XML string representation of a mindmap.
     * This is a helper method used by both retrieveMetadata and retrieveDocument.
     * 
     * @param mindmap The mindmap to get XML from
     * @return The XML string representation
     * @throws WiseMappingException if XML retrieval fails
     */
    private String getMapXmlString(Mindmap mindmap) throws WiseMappingException {
        try {
            return mindmap.getXmlStr();
        } catch (Exception e) {
            throw new WiseMappingException("Failed to retrieve map XML", e);
        }
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.PUT, value = { "/{id}/document/xml" }, consumes = { "text/plain" })
    @ResponseBody
    public void updateDocument(@PathVariable String id, @RequestBody String xmlDoc)
            throws WiseMappingException, IOException {
        final Account user = Utils.getUser(true);
        saveLimiter.check(user.getId());
        final int mapId = findMapId(id);
        checkCanEdit(findMindmapById(id), user);
        mapRoomService.changeContent(mapId, user, () -> {
            final Mindmap mindmap = reloadToEdit(mapId, user);
            htmlContentValidator.validateMapXml(mapId, xmlDoc);
            saveContent(mindmap, xmlDoc, false, user);
            return null;
        });
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.GET, value = { "/{id}/{hid}/document/xml" }, produces = {
            "application/xml; charset=UTF-8" })
    @ResponseBody
    public byte[] retrieveDocument(@PathVariable String id, @PathVariable int hid, @NotNull HttpServletResponse response)
            throws WiseMappingException, IOException {
        final MindMapHistory mindmapHistory = mindmapService.findMindmapHistory(findMapId(id), hid);
        setDownloadOnly(response);
        return mindmapHistory.getUnzipXml();
    }

    /**
     * The intention of this method is the update of several properties at once ...
     */
    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.PUT, value = "/{id}", consumes = { "application/json" }, produces = {
            "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void updateProperties(@RequestBody RestMindmap restMindmap, @PathVariable String id,
            @RequestParam(required = false) boolean minor) throws IOException, WiseMappingException {

        final Mindmap mindmap = findMindmapById(id);
        final Account user = Utils.getUser(true);

        // Must run before the map is modified ...
        if (!mindmapService.hasPermissions(user, mindmap, CollaborationRole.EDITOR)) {
            throw new AccessDeniedSecurityException("You do not have enough right access to update this map");
        }

        final String xml = restMindmap.getXml();
        if (xml == null || xml.isEmpty()) {
            updateProperties(restMindmap, mindmap, user);
            saveMindmapDocument(minor, mindmap, user);
            return;
        }
        mapRoomService.changeContent(mindmap.getId(), user, () -> {
            final Mindmap current = reloadToEdit(mindmap.getId(), user);
            // Same checks as the document endpoints: this one also accepts the map XML.
            htmlContentValidator.validateMapXml(mindmap.getId(), xml);
            updateProperties(restMindmap, current, user);
            saveContent(current, xml, minor, user);
            return null;
        });
    }

    private void updateProperties(@NotNull RestMindmap restMindmap, @NotNull Mindmap mindmap, @NotNull Account user)
            throws WiseMappingException, IOException {
        // Must run before the map is modified. One that does not change is let through, however long it is.
        final String description = restMindmap.getDescription();
        if (description != null && !description.equals(mindmap.getDescription())) {
            MapInfoValidator.checkDescription(description);
        }

        // Update title ...
        final String title = restMindmap.getTitle();
        if (title != null && !title.equals(mindmap.getTitle())) {
            // Check if showcase mode is enabled - if so, disable rename
            if (isShowcaseModeEnabled(mindmap, user)) {
                throw buildValidationException("Renaming is not allowed in showcase mode");
            }

            MapInfoValidator.checkTitle(title);
            if (mindmapService.getMindmapByTitle(title, user) != null) {
                throw buildValidationException("You already have a map with this title");
            }
            mindmap.setTitle(title);
        }

        // Update description ...
        if (description != null) {
            mindmap.setDescription(description);
        }

        // Update document properties ...
        final String properties = restMindmap.getProperties();
        if (properties != null) {
            final CollaborationProperties collaborationProperties = mindmap.findCollaborationProperties(user);
            collaborationProperties.setMindmapProperties(properties);
        }
    }

    @NotNull
    private Mindmap findMindmapById(@NotNull String id) throws MapCouldNotFoundException, AccessDeniedSecurityException {
        final Mindmap result = mindmapService.findMindmapById(findMapId(id));
        if (result == null) {
            throw new MapCouldNotFoundException("Map could not be found. Id:" + id);
        }
        return result;
    }

    /**
     * The id in the database of the map a request names by its hash. Without one, the answer is the same as
     * for a map the caller can not read: it does not tell which maps exist.
     */
    private int findMapId(@NotNull String id) {
        return mindmapService.findMapId(id)
                .orElseThrow(() -> new AuthorizationDeniedException("Map could not be found. Id:" + id));
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.PUT, value = "/{id}/title", consumes = { "text/plain" }, produces = {
            "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void updateTitle(@RequestBody String title, @PathVariable String id) throws WiseMappingException {

        final Mindmap mindMap = findMindmapById(id);
        final Account user = Utils.getUser(true);
        checkCanEdit(mindMap, user);

        // Check if showcase mode is enabled - if so, disable rename
        if (isShowcaseModeEnabled(mindMap, user)) {
            throw buildValidationException("Renaming is not allowed in showcase mode");
        }

        MapInfoValidator.checkTitle(title);

        // Is there a map with the same name ?
        if (mindmapService.getMindmapByTitle(title, user) != null) {
            throw buildValidationException("You already have a mindmap with this title");
        }

        // Update map ...
        mindMap.setTitle(title);
        mindmapService.updateMindmap(mindMap, false);
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.POST, value = "/{id}/collabs/", consumes = {
            "application/json" }, produces = { "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void updateCollabs(@PathVariable String id, @NotNull @RequestBody RestCollaborationList restCollabs)
            throws CollaborationException, MapCouldNotFoundException, AccessDeniedSecurityException,
            InvalidEmailException, TooManyInactiveAccountsExceptions {
        final Mindmap mindMap = findMindmapById(id);

        // Only owner can change collaborators...
        final Account user = Utils.getUser();
        if (!mindMap.hasPermissions(user, CollaborationRole.OWNER)) {
            throw new IllegalArgumentException("No enough permissions");
        }

        // Do not allow more than 10 inactive collabs total across all maps
        verifyActiveCollabs(restCollabs, user);
        invitationLimiter.check(user.getId(), countInvitations(mindMap, restCollabs));

        // Compare one by one if some of the elements has been changed ....
        final Set<Collaboration> collabsToRemove = new HashSet<>(mindMap.getCollaborations());
        for (RestCollaboration restCollab : restCollabs.getCollaborations()) {
            final String email = restCollab.getEmail();

            // Is a valid email address ?
            if (!EmailValidator.getInstance().isValid(email)) {
                throw new InvalidEmailException(email);
            }

            final Collaboration collaboration = mindMap.findCollaboration(email);
            // Validate role format ...
            String roleStr = restCollab.getRole();
            if (roleStr == null) {
                throw new IllegalArgumentException(roleStr + " is not a valid role");
            }

            // Remove from the list of pending to remove ...
            if (collaboration != null) {
                collabsToRemove.remove(collaboration);
            }

            // Is owner ?
            final CollaborationRole role = CollaborationRole.valueOf(roleStr.toUpperCase());
            if (role != CollaborationRole.OWNER) {
                mindmapService.addCollaboration(mindMap, restCollab.getEmail(), role, restCollabs.getMessage());

                 // Track mindmap sharing
                 metricsService.trackMindmapShared(mindMap, role.name(), user);
            }
        }

        // Remove all collaborations that no applies anymore ..
        for (final Collaboration collaboration : collabsToRemove) {
            mindmapService.removeCollaboration(mindMap, collaboration);
        }
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.PUT, value = "/{id}/collabs/", consumes = {
            "application/json" }, produces = { "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void addCollab(@PathVariable String id, @NotNull @RequestBody RestCollaborationList restCollabs)
            throws CollaborationException, MapCouldNotFoundException, AccessDeniedSecurityException,
            InvalidEmailException, TooManyInactiveAccountsExceptions, OwnerCannotChangeException {
        final Mindmap mindMap = findMindmapById(id);

        // Only owner can change collaborators...
        final Account user = Utils.getUser();
        if (!mindMap.hasPermissions(user, CollaborationRole.OWNER)) {
            throw new AccessDeniedSecurityException("User must be owner to share mindmap");
        }

        // Do not allow more than 20 collabs not active
        verifyActiveCollabs(restCollabs, user);

        // Is valid email address ?
        final EmailValidator emailValidator = EmailValidator.getInstance();
        final Set<String> invalidEmails = restCollabs
                .getCollaborations()
                .stream()
                .map(RestCollaboration::getEmail)
                .filter(e -> !emailValidator.isValid(e)).collect(Collectors.toSet());

        if (!invalidEmails.isEmpty()) {
            throw new InvalidEmailException(String.join(", ", invalidEmails));
        }
        invitationLimiter.check(user.getId(), countInvitations(mindMap, restCollabs));

        // Has any role changed ?
        final Map<String, Collaboration> collabByEmail = mindMap
                .getCollaborations()
                .stream()
                .collect(Collectors.toMap(collaboration -> collaboration.getCollaborator().getEmail(),
                        collaboration -> collaboration));

        // Great, let's add all the collabs again ...
        for (RestCollaboration restCollab : restCollabs.getCollaborations()) {
            // Validate newRole format ...
            final String roleStr = restCollab.getRole();
            if (roleStr == null) {
                throw new IllegalArgumentException(roleStr + " is not a valid newRole");
            }

            // Had the newRole changed ?. Otherwise, don't touch it.
            final CollaborationRole newRole = CollaborationRole.valueOf(roleStr.toUpperCase());
            final String collabEmail = restCollab.getEmail();
            final Collaboration currentCollab = collabByEmail.get(collabEmail);
            if (currentCollab == null || currentCollab.getRole() != newRole) {

                // Are we trying to change the owner ...
                if (currentCollab != null && currentCollab.getRole() == CollaborationRole.OWNER) {
                    throw new OwnerCannotChangeException(collabEmail);
                }

                // Role can not be changed ...
                if (newRole == CollaborationRole.OWNER) {
                    throw new OwnerCannotChangeException(collabEmail);
                }

                // One that is there gets its new role in place: removing it first took the person off the map for a
                // moment, and lost their labels and star.
                mindmapService.addCollaboration(mindMap, collabEmail, newRole, restCollabs.getMessage());

                 // Track mindmap sharing (role change is also a sharing event)
                 metricsService.trackMindmapShared(mindMap, newRole.name(), user);
            }
        }
    }

    /**
     * How many invitation emails a request sends: one to each new collaborator, and one to each whose role changes
     * (see {@link MindmapService#addCollaboration}). The owner role is never given, so it sends none.
     */
    private static int countInvitations(@NotNull Mindmap mindMap, @NotNull RestCollaborationList restCollabs) {
        return (int) restCollabs.getCollaborations().stream()
                .filter(collab -> collab.getRole() != null
                        && !CollaborationRole.OWNER.name().equalsIgnoreCase(collab.getRole()))
                .filter(collab -> {
                    final Collaboration current = mindMap.findCollaboration(collab.getEmail());
                    return current == null || !current.getRole().name().equalsIgnoreCase(collab.getRole());
                })
                .map(RestCollaboration::getEmail)
                .distinct()
                .count();
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.GET, value = "/{id}/collabs", produces = { "application/json" })
    public RestCollaborationList retrieveList(@PathVariable String id)
            throws MapCouldNotFoundException, AccessDeniedSecurityException {
        final Mindmap mindMap = findMindmapById(id);

        // It has the email of everybody: that a map is public does not make them public.
        final Account user = Utils.getUser(true);
        final boolean isShared = mindMap.isCreator(user) || mindMap.findCollaboration(user).isPresent();
        if (!isShared && !mindmapService.isAdmin(user)) {
            throw new AccessDeniedSecurityException(mindMap.getId(), user);
        }

        final Set<Collaboration> collaborations = mindMap.getCollaborations();
        final List<RestCollaboration> collabs = new ArrayList<>();
        for (Collaboration collaboration : collaborations) {
            collabs.add(new RestCollaboration(collaboration));
        }

        final RestCollaborationList result = new RestCollaborationList();
        result.setCollaborations(collabs);

        return result;
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.PUT, value = "/{id}/description", consumes = { "text/plain" }, produces = {
            "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void updateDescription(@RequestBody String description, @PathVariable String id) throws WiseMappingException {
        final Mindmap mindmap = findMindmapById(id);
        checkCanEdit(mindmap, Utils.getUser(true));
        MapInfoValidator.checkDescription(description);
        mindmap.setDescription(description);
        mindmapService.updateMindmap(mindmap, false);
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.PUT, value = "/{id}/publish", consumes = { "application/json" }, produces = {
            "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void updatePublishState(@RequestBody Map<String, Boolean> request, @PathVariable String id)
            throws WiseMappingException {
        // application/json format: {"isPublic": true} or {"isPublic": false}
        Boolean isPublic = request.get("isPublic");
        if (isPublic == null) {
            throw new IllegalArgumentException("Map properties can not be null");
        }
        updatePublishStateInternal(isPublic, id);
    }

    private void updatePublishStateInternal(Boolean isPublic, String id) throws WiseMappingException {
        final Mindmap mindMap = findMindmapById(id);

        final Account user = Utils.getUser();
        if (!mindMap.hasPermissions(user, CollaborationRole.OWNER)) {
            throw new IllegalArgumentException("No enough to execute this operation");
        }

        // Check if user is suspended - suspended users cannot publish maps
        if (user.isSuspended()) {
            throw new AccessDeniedSecurityException(
                    "Suspended users cannot publish maps. Please contact support for assistance.",
                    "SUSPENDED_USER_CANNOT_PUBLISH_MAPS");
        }

        // Check for spam content when trying to make public
        if (isPublic) {
            SpamDetectionResult spamResult = spamDetectionService.detectSpam(mindMap, "publish");
            if (spamResult.isSpam()) {
                // Mark the map as spam detected and throw exception
                mindMap.setSpamDetected(true);
                mindMap.setSpamDescription(spamResult.getDetails());
                mindMap.setSpamTypeCode(spamResult.getStrategyType());
                mindMap.setPublic(false);
                mindmapService.updateMindmap(mindMap, false);

                // Track spam prevention using MetricsService
                metricsService.trackSpamPrevention(mindMap, "publish");

                throw new SpamContentException(mindMap, true);
            } else {
                // Making public and no spam detected - clear spam flag and make public
                mindMap.setSpamDetected(false);
                mindMap.setSpamDescription(null);
                mindMap.setPublic(true);

                // Track mindmap made public
                metricsService.trackMindmapMadePublic(mindMap, user);
            }
        } else {
            // Making private - only update public flag, preserve existing spam flag
            mindMap.setPublic(false);
        }

        // Update map status ...
        mindmapService.updateMindmap(mindMap, false);

    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.DELETE, value = "/{id}")
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void deleteMapById(@PathVariable String id) throws WiseMappingException {
        final Account user = Utils.getUser();
        final Mindmap mindmap = findMindmapById(id);
        mindmapService.removeMindmap(mindmap, user);
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.DELETE, value = "/{id}/collabs")
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void deleteCollabByEmail(@PathVariable String id, @RequestParam(required = false) String email)
            throws WiseMappingException {
        logger.debug("Deleting collaborator permission");

        // Is a valid email address ?
        final EmailValidator emailValidator = EmailValidator.getInstance();
        if (!emailValidator.isValid(email)) {
            throw new InvalidEmailException(email);
        }

        final Mindmap mindmap = findMindmapById(id);
        final Account user = Utils.getUser();

        // Only owner can change collaborators...
        if (!mindmap.hasPermissions(user, CollaborationRole.OWNER)) {
            throw new IllegalArgumentException("No enough permissions");
        }

        final Collaboration collab = mindmap.findCollaboration(email);
        if (collab != null) {
            CollaborationRole role = collab.getRole();

            // Owner collab can not be removed ...
            if (role == CollaborationRole.OWNER) {
                throw new IllegalArgumentException("Can not remove owner collab");
            }
            mindmapService.removeCollaboration(mindmap, collab);
        }
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.PUT, value = "/{id}/starred", consumes = { "text/plain" }, produces = {
            "application/json" })
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void updateStarredState(@RequestBody String value, @PathVariable String id) throws WiseMappingException {

        logger.debug("Update starred: {}", value);
        final Mindmap mindmap = findMindmapById(id);
        final Account user = Utils.getUser();

        // Update map status ...
        final boolean starred = Boolean.parseBoolean(value);
        final Optional<Collaboration> collaboration = mindmap.findCollaboration(user);
        if (collaboration.isEmpty()) {
            throw new WiseMappingException("No enough permissions.");
        }
        collaboration.get().getCollaborationProperties().setStarred(starred);
        mindmapService.updateCollaboration(user, collaboration.get());
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.GET, value = "/{id}/starred", produces = { "text/plain" })
    @ResponseBody
    public String fetchStarred(@PathVariable String id) throws WiseMappingException {
        final Mindmap mindmap = findMindmapById(id);
        final Account user = Utils.getUser();

        final Optional<Collaboration> collaboration = mindmap.findCollaboration(user);
        if (collaboration.isEmpty()) {
            throw new WiseMappingException("No enough permissions.");
        }
        boolean result = collaboration.get().getCollaborationProperties().getStarred();
        return Boolean.toString(result);
    }

    /**
     * Validates note content and provides character count information.
     * This endpoint helps users understand character limits for notes.
     */
    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.POST, value = "/validate-note", consumes = { "text/plain" }, produces = {
            "application/json" })
    @ResponseBody
    public NoteValidationResponse validateNoteContent(@RequestBody String noteContent) {
        try {
            SpamContentExtractor.NoteCharacterCount characterCount = spamContentExtractor
                    .getNoteCharacterCount(noteContent);

            return new NoteValidationResponse(
                    characterCount.getRawLength(),
                    characterCount.getTextLength(),
                    characterCount.isHtml(),
                    characterCount.getRemainingChars(),
                    characterCount.isOverLimit(),
                    characterCount.getUsagePercentage());
        } catch (RuntimeException e) {
            // Deliberately not swallowed. The previous fallback returned a
            // fabricated "0 characters, not over limit" response, which told the
            // caller its note was fine when validation had in fact failed. Let it
            // surface so the caller sees a real error.
            logger.error("Error validating note content", e);
            throw e;
        }
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.DELETE, value = "/batch")
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void batchDelete(@RequestParam() String ids) throws WiseMappingException {
        final Account user = Utils.getUser();

        // Parse and validate the whole id list up-front. A malformed id is a client error (400) and
        // must not be reported as a permission problem (403).
        final List<String> mapIds = parseMapIds(ids);

        for (final String mapId : mapIds) {
            final Mindmap mindmap = findMindmapById(mapId);
            mindmapService.removeMindmap(mindmap, user);
        }
    }

    /**
     * Parses a comma separated list of mindmap identifiers.
     *
     * @param ids the raw request parameter.
     * @return the parsed identifiers, in the order they were supplied.
     * @throws IllegalArgumentException if the list is empty or contains a malformed identifier.
     */
    @NotNull
    private List<String> parseMapIds(@Nullable final String ids) {
        if (ids == null || ids.isBlank()) {
            throw new IllegalArgumentException("No map identifier has been supplied. Maps to be deleted:" + ids);
        }

        final List<String> result = new ArrayList<>();
        for (final String mapId : ids.split(",", -1)) {
            final String candidate = mapId.trim();
            if (candidate.isEmpty()) {
                throw new IllegalArgumentException("Map identifier can not be empty. Maps to be deleted:" + ids);
            }
            if (!MapHash.isValid(candidate)) {
                logger.warn("Invalid map identifier supplied on batch delete: {}", candidate);
                throw new IllegalArgumentException("Map identifier is not valid. Invalid value:" + candidate);
            }
            result.add(candidate);
        }
        return result;
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.POST, value = "", consumes = { "application/xml", "application/json" })
    @ResponseStatus(value = HttpStatus.CREATED)
    @RateLimiter(name = "mindmapCreateLimiter")
    public void createMap(@RequestBody(required = false) String mapXml, @NotNull HttpServletResponse response,
            @RequestParam(required = false) String title, @RequestParam(required = false) String description,
            @RequestParam(required = false) MapLayout layout)
            throws WiseMappingException {

        // Check if user is suspended - suspended users cannot create maps
        final Account user = Utils.getUser(true);
        if (user.isSuspended()) {
            throw new AccessDeniedSecurityException(
                    "Suspended users cannot create maps. Please contact support for assistance.",
                    "SUSPENDED_USER_CANNOT_CREATE_MAPS");
        }

        final Mindmap mindmap = new Mindmap();
        if (title != null && !title.isEmpty()) {
            mindmap.setTitle(title);
        }

        if (description != null && !description.isEmpty()) {
            mindmap.setDescription(description);
        }

        // Validate ...
        final BindingResult result = new BeanPropertyBindingResult(mindmap, "");
        new MapInfoValidator(mindmapService).validate(mindmap, result);
        if (result.hasErrors()) {
            throw new ValidationException(result);
        }

        // If the user has not specified the xml content, add one ...
        if (mapXml == null || mapXml.isEmpty()) {
            mapXml = Mindmap.getDefaultMindmapXml(mindmap.getTitle(), layout != null ? layout : MapLayout.MINDMAP);
        }
        // Validate HTML content in notes
        htmlContentValidator.validateMapXml(mindmap.getId(), mapXml);
        mindmap.setXmlStr(mapXml);

        // Check for spam content during creation
        if (mindmap.isPublic()) {
            SpamDetectionResult spamResult = spamDetectionService.detectSpam(mindmap, "creation");
            if (spamResult.isSpam()) {
                mindmap.setSpamDetected(true);
                mindmap.setSpamDescription(spamResult.getDetails());
                // Get strategy name as enum
                mindmap.setSpamTypeCode(spamResult.getStrategyType());

                // Track spam detection during creation
                metricsService.trackSpamDetection(mindmap, spamResult, "creation");
            } else {
                mindmap.setSpamDetected(false);
                mindmap.setSpamDescription(null);
                mindmap.setSpamTypeCode(null);
            }
        }

        // Add new mindmap ...
        mindmapService.addMindmap(mindmap, user);

        // Track mindmap creation
        metricsService.trackMindmapCreation(mindmap, user, "new");

        // Return the new created map ...
        response.setHeader("Location", "/api/restful/maps/" + mindmap.getHash());
        response.setHeader("ResourceId", mindmap.getHash());
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.POST, value = "/{id}", consumes = { "application/json" }, produces = {
            "application/json", "text/plain" })
    @ResponseStatus(value = HttpStatus.CREATED)
    public void createDuplicate(@RequestBody RestMindmapInfo restMindmap, @PathVariable String id,
            @NotNull HttpServletResponse response) throws WiseMappingException {
        // Check if user is suspended - suspended users cannot duplicate maps
        final Account user = Utils.getUser(true);
        if (user.isSuspended()) {
            throw new AccessDeniedSecurityException(
                    "Suspended users cannot duplicate maps. Please contact support for assistance.",
                    "SUSPENDED_USER_CANNOT_DUPLICATE_MAPS");
        }

        // Validate ...
        final BindingResult result = new BeanPropertyBindingResult(restMindmap, "");
        new MapInfoValidator(mindmapService).validate(restMindmap.getDelegated(), result);
        if (result.hasErrors()) {
            throw new ValidationException(result);
        }

        // Create a shallowCopy of the map ...
        final Mindmap mindMap = findMindmapById(id);
        final Mindmap clonedMap = mindMap.shallowClone();
        clonedMap.setTitle(restMindmap.getTitle());
        clonedMap.setDescription(restMindmap.getDescription());

        // Check for spam content in the duplicated map
        SpamDetectionResult spamResult = spamDetectionService.detectSpam(clonedMap, "duplicate");
        if (spamResult.isSpam()) {
            clonedMap.setSpamDetected(true);
            clonedMap.setSpamDescription(spamResult.getDetails());
            // Get strategy name as enum
            clonedMap.setSpamTypeCode(spamResult.getStrategyType());
        } else {
            clonedMap.setSpamDetected(false);
            clonedMap.setSpamDescription(null);
            clonedMap.setSpamTypeCode(null);
        }

        // Add new mindmap ...
        mindmapService.addMindmap(clonedMap, user);

        // Track mindmap duplication
        metricsService.trackMindmapCreation(clonedMap, user, "duplicate");

        // Return the new created map ...
        response.setHeader("Location", "/api/restful/maps/" + clonedMap.getHash());
        response.setHeader("ResourceId", clonedMap.getHash());
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.DELETE, value = "/{id}/labels/{lid}")
    @ResponseStatus(value = HttpStatus.NO_CONTENT)
    public void removeLabelFromMap(@PathVariable String id, @PathVariable int lid) throws WiseMappingException {
        final Account user = Utils.getUser(true);
        final Mindmap mindmap = findMindmapById(id);
        checkCanEdit(mindmap, user);
        final MindmapLabel label = labelService.findLabelById(lid, user);

        if (label == null) {
            throw new LabelCouldNotFoundException("Label could not be found. Id: " + lid);
        }

        mindmap.removeLabel(label);
        mindmapService.updateMindmap(mindmap, false);
    }

    @PreAuthorize("isAuthenticated() and hasRole('ROLE_USER')")
    @RequestMapping(method = RequestMethod.POST, value = "/{id}/labels", consumes = { "application/json" })
    @ResponseStatus(value = HttpStatus.OK)
    public void updateLabel(@PathVariable String id, @RequestBody int lid) throws WiseMappingException {
        final Account user = Utils.getUser(true);
        final Mindmap mindmap = findMindmapById(id);
        checkCanEdit(mindmap, user);
        final MindmapLabel label = labelService.findLabelById(lid, user);
        if (label == null) {
            throw new LabelCouldNotFoundException("Label could not be found. Id: " + lid);
        }

        mindmap.addLabel(label);
        mindmapService.updateMindmap(mindmap, false);
    }

    /**
     * To be called before a request changes anything of the map. The map is a managed entity: what is set on it
     * reaches the database even when the service then refuses the update.
     */
    private void checkCanEdit(@NotNull Mindmap mindmap, @NotNull Account user) throws WiseMappingException {
        if (!mindmapService.hasPermissions(user, mindmap, CollaborationRole.EDITOR)) {
            throw new AccessDeniedSecurityException(mindmap.getId(), user);
        }
    }

    /**
     * Refuses a save that would undo what was saved after its map was loaded, also by the same account: from
     * another of its tabs, or by the API with the changes of several people, which has the account of the last one.
     *
     * @param base the version that was edited; not checked without one
     * @param xml  what is to be saved: when the database already has it, its answer was lost and it is sent again
     */
    private void checkIsLastVersion(int mapId, @Nullable String base, @Nullable String xml, @NotNull Account user)
            throws MapChangedException {
        final Optional<SavedVersion> saved = base != null ? mindmapService.findSavedVersion(mapId) : Optional.empty();
        if (saved.isEmpty() || saved.get().version().equals(base)) {
            return;
        }
        if (xml == null || !saved.get().version().equals(MapVersion.of(xml.getBytes(StandardCharsets.UTF_8)))) {
            throw new MapChangedException(mapId, user);
        }
    }

    private void saveMindmapDocument(boolean minor, @NotNull final Mindmap mindMap, @NotNull final Account user)
            throws WiseMappingException {
        contentStamp.stamp(mindMap, user);
        mindmapService.updateMindmap(mindMap, !minor);
    }

    private ValidationException buildValidationException(@NotNull String message) throws WiseMappingException {
        final BindingResult result = new BeanPropertyBindingResult(new RestMindmap(), "");
        result.rejectValue("title", "error.not-specified", null, message);
        return new ValidationException(result);
    }

    /**
     * Checks if showcase mode is enabled for the given mindmap and user.
     * Showcase mode is stored in the collaboration properties as a JSON property.
     * 
     * @param mindmap the mindmap to check
     * @param user    the user to check showcase mode for
     * @return true if showcase mode is enabled, false otherwise
     */
    private boolean isShowcaseModeEnabled(@NotNull Mindmap mindmap, @NotNull Account user) {
        try {
            final CollaborationProperties collaborationProperties = mindmap.findCollaborationProperties(user, false);
            if (collaborationProperties == null) {
                return false;
            }

            final String propertiesJson = collaborationProperties.getMindmapProperties();
            if (propertiesJson == null || propertiesJson.isEmpty()) {
                return false;
            }

            final JsonNode jsonNode = OBJECT_MAPPER.readTree(propertiesJson);
            final JsonNode showcaseNode = jsonNode.get("showcase");

            return showcaseNode != null && showcaseNode.asBoolean(false);
        } catch (Exception e) {
            logger.debug("Error checking showcase mode for mindmap {}: {}", mindmap.getId(), e.getMessage());
            return false;
        }
    }

    private void verifyActiveCollabs(@NotNull RestCollaborationList restCollabs, Account user)
            throws TooManyInactiveAccountsExceptions {
        // Do not allow more than 10 inactive accounts total across all mindmaps where
        // user is owner
        final List<Mindmap> userMindmaps = mindmapService.findMindmapsByUser(user);
        final Set<String> allEmails = userMindmaps
                .stream()
                .filter(m -> m.hasPermissions(user, CollaborationRole.OWNER))
                .map(Mindmap::getCollaborations)
                .flatMap(Collection::stream)
                .map(c -> c.getCollaborator().getEmail())
                .collect(Collectors.toSet());

        allEmails.addAll(restCollabs
                .getCollaborations().stream()
                .map(RestCollaboration::getEmail)
                .collect(Collectors.toSet()));

        // Count inactive accounts: either not registered yet OR registered but not
        // activated
        long inactiveAccounts = allEmails.stream().filter(e -> {
            Account account = userService.getUserBy(e);
            return account == null || !account.isActive();
        }).count();

        if (inactiveAccounts > maxAccountsInactive) {
            throw new TooManyInactiveAccountsExceptions(inactiveAccounts, user.getId(), user.getEmail());
        }
    }
}
