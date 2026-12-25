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
package com.wisemapping.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wisemapping.model.Account;
import com.wisemapping.model.AuthenticationType;
import com.wisemapping.service.MetricsService;
import com.wisemapping.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

@Component
public class OAuth2AuthenticationSuccessHandler implements AuthenticationSuccessHandler {
    
    private static final Logger logger = LoggerFactory.getLogger(OAuth2AuthenticationSuccessHandler.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    
    @Autowired
    private JwtTokenUtil jwtTokenUtil;
    
    @Autowired
    private UserDetailsService userDetailsService;
    
    @Autowired
    private UserService userService;
    
    @Autowired
    private MetricsService metricsService;

    @Autowired
    private OAuthTokenEncryptionService oauthTokenEncryptionService;
    
    @Value("${app.site.ui-base-url:}")
    private String uiBaseUrl;
    
    @Value("${app.admin.user:}")
    private String adminUser;
    
    @Value("${app.chatgpt.ai-base-url:https://ai.wisemapping.com}")
    private String chatgptAiBaseUrl;

    // Accounts are matched by email, so an email the provider has not verified would let its
    // owner sign in as whoever registered that address here, the admin included.
    @Value("${app.oauth.require-verified-email:true}")
    private boolean requireVerifiedEmail;
    
    private final ObjectMapper objectMapper = new ObjectMapper();
    
    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, 
                                       HttpServletResponse response, 
                                       Authentication authentication) throws IOException {
        
        logger.debug("OAuth2 authentication successful");
        
        // Get the OAuth2/OIDC user from Spring Security
        OAuth2User oauth2User = (OAuth2User) authentication.getPrincipal();
        
        // Extract user info from OAuth2 attributes
        String email = extractEmail(oauth2User);
        String firstName = extractFirstName(oauth2User);
        String lastName = extractLastName(oauth2User);
        String provider = extractProvider(request);
        String providerId = extractProviderId(oauth2User);

        // Accounts are matched by email, so a provider that does not release the claim cannot sign in.
        if (email == null || email.isBlank()) {
            logger.warn("OAuth2 login via {} rejected: the provider returned no email claim. "
                    + "Request the 'email' scope and make sure the provider releases the claim.", provider);
            response.sendRedirect(uiBaseUrl + "/c/login?error=oauth_failed");
            return;
        }
        email = email.trim();

        final boolean emailVerified = isEmailVerified(oauth2User, provider);
        if (requireVerifiedEmail && !emailVerified) {
            logger.warn("OAuth2 login via {} rejected: the provider did not mark the email as verified "
                    + "(email_verified claim missing or false). See doc/oidc/README.md.", provider);
            response.sendRedirect(uiBaseUrl + "/c/login?error=oauth_failed");
            return;
        }

        try {
            // Find or create WiseMapping account
            Account account = findOrCreateOAuthUser(email, firstName, lastName, provider, providerId, emailVerified);
            
            // Generate JWT token using UserDetails
            String jwt = jwtTokenUtil.generateJwtToken(userDetailsService.loadUserByUsername(account.getEmail()));
            
            // Audit the login
            userService.auditLogin(account);
            
            // Track OAuth login telemetry
            String authType = mapProviderToAuthTypeString(provider);
            metricsService.trackUserLogin(account, authType);
            
            // Determine redirect URL based on OAuth flow type
            String state = request.getParameter("state");
            String redirectUrl;
            
            // Extract ChatGPT parameters from session using reference ID in state
            // Format: CHATGPT:<reference-id>:<spring-original-state>
            String chatgptParams = null;
            if (state != null && state.startsWith("CHATGPT:")) {
                logger.debug("Detected ChatGPT OAuth flow from state parameter");
                try {
                    String withoutPrefix = state.substring("CHATGPT:".length());
                    int lastColon = withoutPrefix.lastIndexOf(':');
                    
                    if (lastColon > 0) {
                        String referenceId = withoutPrefix.substring(0, lastColon);
                        logger.debug("Extracting ChatGPT params from session using reference ID: {}", referenceId);
                        
                        // Retrieve from session
                        String sessionKey = "CHATGPT_PARAMS_" + referenceId;
                        chatgptParams = (String) request.getSession().getAttribute(sessionKey);
                        
                        if (chatgptParams != null) {
                            logger.debug("Successfully retrieved ChatGPT params from session");
                            // Clean up session
                            request.getSession().removeAttribute(sessionKey);
                        } else {
                            logger.warn("ChatGPT params not found in session for reference ID: {}", referenceId);
                        }
                    }
                } catch (Exception e) {
                    logger.error("Error extracting ChatGPT params from session: {}", e.getMessage());
                }
            }
            
            boolean isChatGptFlow = (chatgptParams != null && !chatgptParams.isEmpty() && isChatGptOAuthFlow(chatgptParams));
            
            if (isChatGptFlow) {
                // Track ChatGPT OAuth flow usage
                metricsService.trackUserLogin(account, "chatgpt_oauth_" + provider.toLowerCase());
                
                // ChatGPT OAuth flow - redirect to ai.wisemapping.com for conversion
                redirectUrl = chatgptAiBaseUrl + "/oauth/social-callback" +
                    "?jwtToken=" + URLEncoder.encode(jwt, "UTF-8") +
                    "&state=" + URLEncoder.encode(chatgptParams, "UTF-8");
                logger.info("OAuth2 ChatGPT flow detected (userId={}, provider={})", account.getId(), provider);
                logger.debug("Redirecting to AI proxy: {}", redirectUrl);
            } else {
                // Normal OAuth flow - redirect to frontend oauth-callback page
                String baseUrl = (uiBaseUrl != null && !uiBaseUrl.isEmpty()) ? uiBaseUrl : "";
                String queryParams = "?jwtToken=" + URLEncoder.encode(jwt, "UTF-8") +
                                    "&email=" + URLEncoder.encode(account.getEmail(), "UTF-8") +
                                    "&oauthSync=" + account.getOauthSync() +
                                    // The frontend needs the provider to confirm an account link with the right type.
                                    "&provider=" + URLEncoder.encode(provider, "UTF-8");
                
                if (account.getSyncCode() != null) {
                    queryParams += "&syncCode=" + URLEncoder.encode(account.getSyncCode(), "UTF-8");
                }
                
                redirectUrl = baseUrl + "/c/oauth-callback" + queryParams;
                logger.debug("OAuth2 normal flow, redirecting to frontend: {}", redirectUrl);
            }
            
            // Redirect to determined URL
            response.sendRedirect(redirectUrl);
            
        } catch (UnsupportedEncodingException e) {
            logger.error("Error encoding OAuth callback URL", e);
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "OAuth callback error");
        } catch (Exception e) {
            logger.error("Error processing OAuth user", e);
            response.sendRedirect(uiBaseUrl + "/c/login?error=oauth_failed");
        }
        
        logger.debug("OAuth2 authentication completed successfully");
    }
    
    private String extractEmail(OAuth2User oauth2User) {
        if (oauth2User instanceof OidcUser) {
            return ((OidcUser) oauth2User).getEmail();
        }
        return (String) oauth2User.getAttributes().get("email");
    }
    
    /**
     * Whether the provider vouches that the user controls the email address. OpenID Connect
     * providers and Google say so in the {@code email_verified} claim, which some providers send
     * as the string "true". Facebook has no such claim: its Graph API only releases an email the
     * user has confirmed.
     */
    static boolean isEmailVerified(OAuth2User oauth2User, String provider) {
        if ("facebook".equalsIgnoreCase(provider)) {
            return true;
        }
        if (oauth2User instanceof OidcUser oidcUser) {
            return Boolean.TRUE.equals(oidcUser.getEmailVerified());
        }
        final Object claim = oauth2User.getAttributes().get("email_verified");
        return Boolean.TRUE.equals(claim) || (claim instanceof String value && "true".equalsIgnoreCase(value));
    }

    private String extractFirstName(OAuth2User oauth2User) {
        Map<String, Object> attributes = oauth2User.getAttributes();
        // Try OIDC claim first
        String firstName = (String) attributes.get("given_name");
        if (firstName == null) {
            // Fall back to Facebook format
            firstName = (String) attributes.get("first_name");
        }
        return firstName;
    }
    
    private String extractLastName(OAuth2User oauth2User) {
        Map<String, Object> attributes = oauth2User.getAttributes();
        // Try OIDC claim first
        String lastName = (String) attributes.get("family_name");
        if (lastName == null) {
            // Fall back to Facebook format
            lastName = (String) attributes.get("last_name");
        }
        return lastName;
    }
    
    private String extractProviderId(OAuth2User oauth2User) {
        // Facebook and most OAuth2 providers expose the user's unique ID as "id" or "sub"
        Object id = oauth2User.getAttributes().get("id");
        if (id != null) {
            return id.toString();
        }
        if (oauth2User instanceof OidcUser) {
            return ((OidcUser) oauth2User).getSubject();
        }
        return null;
    }

    private String extractProvider(HttpServletRequest request) {
        // Extract provider from the callback URL path
        String uri = request.getRequestURI();
        if (uri.contains("/oauth2/code/")) {
            String[] parts = uri.split("/");
            return parts[parts.length - 1];
        }
        return "unknown";
    }
    
    private Account findOrCreateOAuthUser(String email, String firstName, String lastName, String provider, String providerId,
                                          boolean emailVerified) throws Exception {
        AuthenticationType authType = mapProviderToAuthType(provider);

        // Check if user exists
        Account existingUser = findUserByEmail(email);

        if (existingUser == null) {
            // Create new OAuth user
            return createNewOAuthUser(email, firstName, lastName, authType, providerId);
        } else {
            // Handle existing user — also refresh stored provider ID
            return handleExistingUser(existingUser, authType, providerId, emailVerified);
        }
    }

    private Account findUserByEmail(String email) throws Exception {
        // Exact match first: it is index-backed and covers the common case.
        final Account exact = userService.getUserBy(email);
        if (exact != null) {
            return exact;
        }

        // Providers do not preserve the casing the user registered with (e.g. Entra ID returns
        // "John.Doe@Example.com"); without this fallback a second account would be created.
        final List<Account> candidates = userService.getUsersByEmailIgnoreCase(email);
        if (candidates.size() > 1) {
            logger.warn("OAuth2 login rejected: {} accounts match the provider email ignoring case", candidates.size());
            throw new Exception("Ambiguous account email");
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private Account createNewOAuthUser(String email, String firstName, String lastName, AuthenticationType authType, String providerId) throws Exception {
        Account newUser = new Account();
        newUser.setEmail(email);
        newUser.setFirstname(firstName);
        newUser.setLastname(lastName);
        newUser.setAuthenticationType(authType);
        newUser.setOauthToken(oauthTokenEncryptionService.encrypt(providerId));  // store encrypted provider user ID for data deletion lookups
        newUser.setPassword("");
        newUser.setOauthSync(true);

        return userService.createUser(newUser, false, true);
    }

    private Account handleExistingUser(Account existingUser, AuthenticationType authType, String providerId,
                                       boolean emailVerified) throws Exception {
        AuthenticationType existingAuthType = existingUser.getAuthenticationType();
        
        if (existingAuthType != AuthenticationType.DATABASE && existingAuthType != authType) {
            logger.warn("User (userId={}) attempted to login with {} but account uses {}",
                       existingUser.getId(), authType, existingAuthType);
            throw new Exception("Account is registered with a different authentication provider");
        }
        
        // For existing OAuth users with same auth type, update if needed
        if (existingAuthType == authType) {
            boolean needsUpdate = (existingUser.getOauthSync() == null || !existingUser.getOauthSync());
            // Refresh provider ID if it was never stored or has changed.
            // Decrypt the stored value first so we compare plain IDs regardless of
            // whether the row was written before or after encryption was enabled.
            final String storedProviderId = oauthTokenEncryptionService.decrypt(existingUser.getOauthToken());
            if (providerId != null && !providerId.equals(storedProviderId)) {
                existingUser.setOauthToken(oauthTokenEncryptionService.encrypt(providerId));
                needsUpdate = true;
            }
            if (needsUpdate) {
                existingUser.setOauthSync(true);
                existingUser.setSyncCode(null);
                userService.updateUser(existingUser);
            }
            return existingUser;
        }
        
        // Handle linking for DATABASE accounts
        if (existingUser.getAuthenticationType() == AuthenticationType.DATABASE) {
            if (!existingUser.isActive() && emailVerified) {
                return activateAsProviderAccount(existingUser, authType, providerId);
            }
            if (existingUser.getOauthSync() == null || !existingUser.getOauthSync()) {
                existingUser.setOauthSync(false);
                existingUser.setSyncCode(generateSyncCode());
                userService.updateUser(existingUser);
            }
        }
        
        return existingUser;
    }
    
    /**
     * A password account whose email was never confirmed becomes an account of the provider that
     * has just verified that email, in one step: activated, linked, and with no password.
     *
     * <p>Nobody has shown they own the email of such an account, and nobody can sign in to it
     * (AuthenticationProvider refuses an account that is not active), so it has no owner to ask.
     * The provider's verified email proves what the activation link would have proved. Linking it
     * on confirmation instead, as an active account is, can not work: the frontend confirms with
     * the session, and an account that is not active gets none. And activating it here while
     * waiting for that confirmation would make its password usable in between, a password that
     * may have been chosen by someone who registered an email they do not own.
     */
    private Account activateAsProviderAccount(Account existingUser, AuthenticationType authType, String providerId) {
        existingUser.setActivationDate(Calendar.getInstance());
        existingUser.setAuthenticationType(authType);
        existingUser.setPassword("");
        existingUser.setOauthSync(true);
        existingUser.setSyncCode(null);
        existingUser.setOauthToken(oauthTokenEncryptionService.encrypt(providerId));
        userService.updateUser(existingUser);
        metricsService.trackUserActivation(existingUser);
        logger.info("Account never activated (userId={}) activated and linked to {} on sign-in, its password removed",
                existingUser.getId(), authType);
        return existingUser;
    }

    private static String generateSyncCode() {
        final byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private AuthenticationType mapProviderToAuthType(String provider) {
        return switch (provider.toLowerCase()) {
            case "google" -> AuthenticationType.GOOGLE_OAUTH2;
            case "facebook" -> AuthenticationType.FACEBOOK_OAUTH2;
            case "oidc" -> AuthenticationType.OIDC;
            default -> throw new IllegalArgumentException("Unsupported OAuth provider: " + provider);
        };
    }
    
    private String mapProviderToAuthTypeString(String provider) {
        return switch (provider.toLowerCase()) {
            case "google" -> "google_oauth";
            case "facebook" -> "facebook_oauth";
            case "oidc" -> "oidc_oauth";
            default -> throw new IllegalArgumentException("Unsupported OAuth provider: " + provider);
        };
    }
    
    /**
     * Check if the state parameter indicates this is a ChatGPT OAuth flow.
     * ChatGPT OAuth state is base64-encoded JSON containing "chatgptRedirectUri".
     */
    private boolean isChatGptOAuthFlow(String state) {
        if (state == null || state.isEmpty()) {
            return false;
        }
        
        try {
            // Try to decode as base64 and parse as JSON
            String decoded = new String(Base64.getDecoder().decode(state));
            JsonNode stateData = objectMapper.readTree(decoded);
            
            // Check if it has chatgptRedirectUri field
            boolean hasChatGptField = stateData.has("chatgptRedirectUri");
            
            if (hasChatGptField) {
                logger.debug("ChatGPT OAuth flow detected");
            }
            
            return hasChatGptField;
            
        } catch (Exception e) {
            logger.debug("State is not ChatGPT OAuth format: {}", e.getMessage());
            return false;
        }
    }
}
