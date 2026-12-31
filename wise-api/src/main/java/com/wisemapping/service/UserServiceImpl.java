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

import com.wisemapping.dao.LabelManager;
import com.wisemapping.dao.UserManager;
import com.wisemapping.exceptions.AccountAlreadyActivatedException;
import com.wisemapping.exceptions.InvalidActivationCodeException;
import com.wisemapping.exceptions.InvalidMindmapException;
import com.wisemapping.exceptions.InvalidResetTokenException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.*;
import com.wisemapping.rest.model.RestResetPasswordAction;
import com.wisemapping.rest.model.RestResetPasswordResponse;
import com.wisemapping.security.LocalLoginPolicy;
import com.wisemapping.security.OAuthTokenEncryptionService;
import com.wisemapping.security.Utils;
import com.wisemapping.util.VelocityEngineUtils;
import com.wisemapping.util.VelocityEngineWrapper;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service("userService")
@Transactional(propagation = Propagation.REQUIRED)
public class UserServiceImpl
        implements UserService {
    /** The zoom of the try page of the app, which shows the same map. */
    private static final String WELCOME_MAP_PROPERTIES = "{\"zoom\":1.2}";

    @Autowired
    private UserManager userManager;
    @Autowired
    private MindmapService mindmapService;
    @Autowired
    private LabelManager labelManager;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private MessageSource messageSource;
    @Autowired
    private VelocityEngineWrapper velocityEngineWrapper;
    @Autowired
    private MetricsService metricsService;
    @Autowired
    private OAuthTokenEncryptionService oauthTokenEncryptionService;

    @Autowired
    private LocalLoginPolicy localLoginPolicy;

    final private static Logger logger = LoggerFactory.getLogger(UserServiceImpl.class);

    @Override
    public void activateAccount(long code)
            throws InvalidActivationCodeException, AccountAlreadyActivatedException {
        final Account user = userManager.getUserByActivationCode(code);
        if (user == null) {
            throw new InvalidActivationCodeException();
        } else if (user.isActive()) {
            throw new AccountAlreadyActivatedException();
        } else {
            final Calendar now = Calendar.getInstance();
            user.setActivationDate(now);
            userManager.updateUser(user);            
            // Track account activation
            metricsService.trackUserActivation(user);
            
        }
    }

    @Override
    public RestResetPasswordResponse resetPassword(@NotNull String email)
            throws InvalidUserEmailException {
        final Account user = userManager.getUserBy(email);
        if (user != null) {
            final RestResetPasswordResponse response = new RestResetPasswordResponse();
            // With OpenID Connect configured local accounts cannot sign in with a password,
            // so no reset link is sent: they are told to use the external provider instead.
            if (user.getAuthenticationType() != AuthenticationType.DATABASE || !localLoginPolicy.isLocalLoginEnabled()) {
                response.setAction(RestResetPasswordAction.OAUTH2_USER);
                return response;
            }

            // Generate a secure token and send a reset link — the password is NOT changed here
            sendPasswordResetLink(user);
            logger.info("Password reset link sent for user id {}, token expires in 1 hour", user.getId());

            response.setAction(RestResetPasswordAction.EMAIL_SENT);
            return response;
        } else {
            throw new InvalidUserEmailException("The email '" + email + "' does not exists.");
        }
    }

    @Override
    public void resetPasswordFromToken(@NotNull String rawToken, @NotNull String newPassword)
            throws InvalidResetTokenException {
        final String hashedToken = sha256Hex(rawToken);
        final Account user = userManager.getUserByResetPasswordToken(hashedToken);

        if (user == null) {
            throw new InvalidResetTokenException("Token not found or already used.");
        }
        if (user.getResetPasswordTokenExpiry() == null || user.getResetPasswordTokenExpiry().isBefore(LocalDateTime.now())) {
            // Clear expired token
            user.setResetPasswordToken(null);
            user.setResetPasswordTokenExpiry(null);
            userManager.updateUser(user);
            throw new InvalidResetTokenException("Reset token has expired.");
        }

        // Set new password and invalidate the token (single-use)
        user.setPassword(newPassword);
        user.setResetPasswordToken(null);
        user.setResetPasswordTokenExpiry(null);
        userManager.updateUser(user);
        notificationService.passwordChanged(user);
        logger.info("Password successfully reset for user id {} via reset token", user.getId());
    }

    /**
     * Generates a secure reset token, stores its hash on the account, and emails the reset link.
     * The user's existing password is NOT modified.
     */
    private void sendPasswordResetLink(@NotNull Account user) {
        final String rawToken = UUID.randomUUID().toString().replace("-", "");
        final String hashedToken = sha256Hex(rawToken);
        user.setResetPasswordToken(hashedToken);
        user.setResetPasswordTokenExpiry(LocalDateTime.now().plusHours(1));
        userManager.updateUser(user);
        notificationService.sendPasswordResetLink(user, rawToken);
    }

    @Override
    @Nullable
    public Account getUserByFacebookId(@NotNull String facebookId) {
        // Build a candidate list containing both the plaintext and encrypted forms so
        // that the query matches legacy rows (stored as plain IDs) and new rows (stored
        // with the {enc} prefix) without requiring a schema migration.
        final List<String> candidates = new ArrayList<>();
        candidates.add(facebookId);
        final String encrypted = oauthTokenEncryptionService.encrypt(facebookId);
        if (encrypted != null && !encrypted.equals(facebookId)) {
            candidates.add(encrypted);
        }
        return userManager.getUserByFacebookId(candidates);
    }

    @Override
    public void removeFacebookAccount(@NotNull Account user) throws WiseMappingException {
        if (user.getAuthenticationType() != AuthenticationType.FACEBOOK_OAUTH2) {
            throw new WiseMappingException("Account is not a Facebook OAuth2 account");
        }

        // Reload fresh copy from DB before mutating
        final Account managed = userManager.getUserBy(user.getEmail());

        // Clear all Facebook-specific OAuth data
        managed.setOauthToken(null);
        managed.setOauthSync(false);
        managed.setSyncCode(null);

        // Revert to DATABASE authentication so the account can be accessed via email/password
        managed.setAuthenticationType(AuthenticationType.DATABASE);

        // Send a reset link so the user can set a new password.
        // The existing password field is already empty (set to "" during Facebook OAuth linking),
        // so no password login is possible until the user completes the reset flow.
        sendPasswordResetLink(managed);

        logger.info("Facebook account association removed for user id {}", managed.getId());
    }

    @Override
    public void removeUser(@NotNull Account user) {
        // Force object reload before removing....
        final Account userBy = userManager.getUserBy(user.getEmail());
        userManager.removeUser(userBy);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteAccount(int accountId) throws WiseMappingException {
        // The second of two requests waits here for the first one, and then finds nothing to do.
        final Account account = userManager.lockUser(accountId);
        if (account == null) {
            logger.info("The account {} was already deleted", accountId);
            return;
        }

        final Set<Integer> removedMaps = new HashSet<>();
        for (final Collaboration collaboration : mindmapService.findCollaborations(account)) {
            final Mindmap mindmap = collaboration.getMindMap();
            if (removedMaps.add(mindmap.getId())) {
                // The map of somebody else stays, and would save the labels of this account again.
                mindmap.getLabels().removeIf(label -> label.getCreator().getId() == accountId);
                mindmapService.removeMindmap(mindmap, account);
            }
        }

        // No label is inside another one while they are deleted: the database would delete it with its parent.
        final List<MindmapLabel> labels = labelManager.getAllLabels(account);
        labels.forEach(label -> label.setParent(null));
        labels.forEach(labelManager::removeLabel);

        userManager.removeUser(account);
    }

    @Override
    public void auditLogin(@NotNull Account user) {
        if (user == null) {
            throw new IllegalArgumentException("User can not be null");
        }
        final AccessAuditory accessAuditory = new AccessAuditory();
        accessAuditory.setUser(user);
        accessAuditory.setLoginDate(Calendar.getInstance());
        userManager.auditLogin(accessAuditory);

        // Track user login with enhanced metrics
        metricsService.trackUserLogin(user, "database");
    }

    @NotNull
    public Account createUser(@NotNull Account user, boolean emailConfirmEnabled, boolean welcomeEmail) throws WiseMappingException {
        final UUID uuid = UUID.randomUUID();
        user.setCreationDate(Calendar.getInstance());
        user.setActivationCode(uuid.getLeastSignificantBits());

        if (emailConfirmEnabled) {
            user.setActivationDate(null);
        } else {
            user.setActivationDate(Calendar.getInstance());
        }

        final Collaborator col = userManager.getCollaboratorBy(user.getEmail());
        if (col != null) {
            userManager.createUser(user, col);
        } else {
            userManager.createUser(user);
        }

        //create welcome map
        final Mindmap mindMap = buildTutorialMindmap(user.getFirstname());
        mindmapService.addMindmap(mindMap, user);
        // It has more topics than a new map: opened a bit further away, it fits in the window.
        mindMap.findCollaborationProperties(user).setMindmapProperties(WELCOME_MAP_PROPERTIES);

        // Send registration email.
        if (emailConfirmEnabled) {
            notificationService.sendRegistrationEmail(user);
        } else if (welcomeEmail) {
            // Send a welcome email ..
            notificationService.newAccountCreated(user);
        }

        return user;
    }

    @Override
    public Account confirmAccountSync(@NotNull String email,
                                      @NotNull String code,
                                      @Nullable String provider) throws WiseMappingException {
        final Account existingUser = userManager.getUserBy(email);

        if (existingUser == null) {
            logger.warn("OAuth account sync confirmation failed: user not found");
            throw new WiseMappingException("User not found / incorrect code");
        }

        final Account caller = Utils.getUser(true);
        if (caller.getId() != existingUser.getId()) {
            logger.warn("OAuth account sync confirmation failed: caller id {} does not match user id {}", caller.getId(), existingUser.getId());
            throw new WiseMappingException("User not found / incorrect code");
        }

        final String userSyncCode = existingUser.getSyncCode();
        if (userSyncCode == null) {
            logger.warn("OAuth account sync confirmation failed: no sync code set for user id {}", existingUser.getId());
            throw new WiseMappingException("User not found / incorrect code");
        }

        if (!MessageDigest.isEqual(code.getBytes(StandardCharsets.UTF_8), userSyncCode.getBytes(StandardCharsets.UTF_8))) {
            logger.warn("OAuth account sync confirmation failed: invalid code for user id {}", existingUser.getId());
            throw new WiseMappingException("User not found / incorrect code");
        }

        final AuthenticationType targetAuthType = resolveAuthenticationTypeForSync(existingUser, provider);

        existingUser.setOauthSync(true);
        existingUser.setSyncCode(null);
        existingUser.setAuthenticationType(targetAuthType);
        existingUser.setPassword("");
        userManager.updateUser(existingUser);

        logger.info("OAuth account sync confirmed for user id {} using provider {}", existingUser.getId(), targetAuthType);
        return existingUser;
    }

    private AuthenticationType resolveAuthenticationTypeForSync(@NotNull Account existingUser,
                                                                @Nullable String provider) {
        if (provider != null && !provider.isEmpty()) {
            final String normalized = provider.toLowerCase(Locale.ROOT);
            if ("facebook".equals(normalized)) {
                return AuthenticationType.FACEBOOK_OAUTH2;
            }
            if ("google".equals(normalized)) {
                return AuthenticationType.GOOGLE_OAUTH2;
            }
            if ("oidc".equals(normalized)) {
                return AuthenticationType.OIDC;
            }
            logger.warn("Unknown provider {} received during account sync confirmation. Defaulting to GOOGLE.", provider);
        }

        if (existingUser.getAuthenticationType() != AuthenticationType.DATABASE) {
            return existingUser.getAuthenticationType();
        }

        return AuthenticationType.GOOGLE_OAUTH2;
    }

    public Mindmap buildTutorialMindmap(@NotNull String firstName) throws InvalidMindmapException {
        //To change body of created methods use File | Settings | File Templates.
        final Locale locale = LocaleContextHolder.getLocale();
        Mindmap result = new Mindmap();
        final Map<String, Object> model = new HashMap<String, Object>();
        model.put("messages", messageSource);
        model.put("noArgs", new Object[]{});
        model.put("locale", locale);
        // In a week, so that it is not overdue when the person sees the map for the first time.
        model.put("dueDate", LocalDate.now().plusDays(7).toString());

        final String mapXml = VelocityEngineUtils
                .mergeTemplateIntoString(velocityEngineWrapper
                        .getVelocityEngine(), "/samples/tutorial.vm", model);

        result.setXmlStr(mapXml);
        result.setTitle(messageSource.getMessage("WELCOME", null, locale) + " " + firstName);
        result.setDescription("");

        return result;
    }

    @Override
    public void changePassword(@NotNull Account user) {
        notificationService.passwordChanged(user);
        userManager.updateUser(user);
    }

    @Override
    public Account getUserBy(String email) {
        return userManager.getUserBy(email);
    }

    @Override
    @NotNull
    public List<Account> getUsersByEmailIgnoreCase(@NotNull String email) {
        return userManager.getUsersByEmailIgnoreCase(email);
    }

    @Override
    @Nullable
    public Account getUserBy(int id) {
        return userManager.getUserBy(id);
    }

    @Override
    public java.util.List<Account> getAllUsers() {
        return userManager.getAllUsers();
    }

    @Override
    public void updateUser(@NotNull Account user) {
        userManager.updateUser(user);
    }

    public void setUserManager(@NotNull UserManager userManager) {
        this.userManager = userManager;
    }

    public void setMindmapService(@NotNull MindmapService mindmapService) {
        this.mindmapService = mindmapService;
    }

    public void setNotificationService(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    public void setMessageSource(@NotNull MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    public void setVelocityEngineWrapper(VelocityEngineWrapper velocityEngineWrapper) {
        this.velocityEngineWrapper = velocityEngineWrapper;
    }

    @Override
    public Account getCasUserBy(String uid) {
        // TODO Auto-generated method stub
        return null;
    }

    @Override
    public List<Account> getAllUsers(int page, int pageSize) {
        int offset = page * pageSize;
        return userManager.getAllUsers(offset, pageSize);
    }

    @Override
    public long countAllUsers() {
        return userManager.countAllUsers();
    }

    @Override
    public List<Account> searchUsers(String search, int page, int pageSize) {
        int offset = page * pageSize;
        return userManager.searchUsers(search, offset, pageSize);
    }

    @Override
    public long countUsersBySearch(String search) {
        return userManager.countUsersBySearch(search);
    }

    @Override
    public int unsuspendUser(@NotNull Account user) {
        return userManager.unsuspendUser(user);
    }

    @Override
    public List<Account> getUsersWithFilters(String search, Boolean filterActive, Boolean filterSuspended, 
                                            String filterAuthType, int page, int pageSize) {
        int offset = page * pageSize;
        return userManager.getUsersWithFilters(search, filterActive, filterSuspended, filterAuthType, offset, pageSize);
    }

    @Override
    public long countUsersWithFilters(String search, Boolean filterActive, Boolean filterSuspended, String filterAuthType) {
        return userManager.countUsersWithFilters(search, filterActive, filterSuspended, filterAuthType);
    }

    private static String sha256Hex(@NotNull String input) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            final StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
