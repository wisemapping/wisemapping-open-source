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

import com.wisemapping.exceptions.AccountAlreadyActivatedException;
import com.wisemapping.exceptions.InvalidActivationCodeException;
import com.wisemapping.exceptions.InvalidResetTokenException;
import com.wisemapping.exceptions.WiseMappingException;
import com.wisemapping.model.Account;
import com.wisemapping.rest.model.RestResetPasswordResponse;

import org.jetbrains.annotations.NotNull;

public interface UserService {

    void activateAccount(long code) throws InvalidActivationCodeException, AccountAlreadyActivatedException;

    Account createUser(@NotNull Account user, boolean emailConfirmEnabled, boolean welcomeEmail) throws WiseMappingException;

    void changePassword(@NotNull Account user);

    Account getUserBy(String email);

    @NotNull
    java.util.List<Account> getUsersByEmailIgnoreCase(@NotNull String email);

    Account getUserBy(int id);

    java.util.List<Account> getAllUsers();

    void updateUser(Account user);

    RestResetPasswordResponse resetPassword(@NotNull String email) throws InvalidUserEmailException;

    void resetPasswordFromToken(@NotNull String rawToken, @NotNull String newPassword) throws InvalidResetTokenException;

    void removeUser(@NotNull Account user);

    /**
     * Deletes an account with its maps, its labels and its part in the maps of others: all of it, or nothing.
     * An account that does not exist any more is left as it is, so two requests at once are as good as one.
     */
    void deleteAccount(int accountId) throws WiseMappingException;

    void auditLogin(@NotNull Account user);
    
    Account getCasUserBy(String uid);

    /**
     * Get all users with pagination support (admin only)
     * @param page page number (0-based)
     * @param pageSize number of users per page
     * @return list of users for the given page
     */
    java.util.List<Account> getAllUsers(int page, int pageSize);

    /**
     * Count total number of users (admin only)
     * @return total count of users
     */
    long countAllUsers();

    /**
     * Search users with pagination support (admin only)
     * @param search search term for email, firstname, or lastname
     * @param page page number (0-based)
     * @param pageSize number of users per page
     * @return list of filtered users for the given page
     */
    java.util.List<Account> searchUsers(String search, int page, int pageSize);

    /**
     * Count users matching search criteria (admin only)
     * @param search search term for email, firstname, or lastname
     * @return total count of matching users
     */
    long countUsersBySearch(String search);

    /**
     * Confirm linking between an existing DATABASE account and an OAuth provider.
     * @param email account email
     * @param code sync confirmation code issued during OAuth login
     * @param provider provider identifier (google, facebook, etc.)
     * @return updated account
     */
    Account confirmAccountSync(@NotNull String email,
            @NotNull String code,
            @org.jetbrains.annotations.Nullable String provider) throws WiseMappingException;

    /**
     * Remove the Facebook OAuth2 association from a user account.
     * Clears stored OAuth token and sync data, reverts authentication type to DATABASE,
     * and sends a password-reset email so the user can regain access.
     *
     * @param user the account whose Facebook association should be removed
     * @throws WiseMappingException if the account is not a Facebook OAuth2 account
     */
    void removeFacebookAccount(@NotNull Account user) throws WiseMappingException;

    /**
     * Find a Facebook OAuth2 user by the Facebook user ID received in a data deletion request.
     * @param facebookId the Facebook user ID (as sent by Facebook in the deletion callback)
     * @return the matching account, or null if not found
     */
    @org.jetbrains.annotations.Nullable
    Account getUserByFacebookId(@NotNull String facebookId);

    /**
     * Unsuspend a user and restore their mindmaps if they were suspended for inactivity
     * @param user the user to unsuspend
     * @return number of mindmaps restored, or 0 if none were restored
     */
    int unsuspendUser(@NotNull Account user);

    /**
     * Get users with advanced filtering and pagination (admin only)
     * @param search optional search term for email, firstname, or lastname
     * @param filterActive optional filter for active status (true=active, false=inactive, null=all)
     * @param filterSuspended optional filter for suspended status (true=suspended, false=not suspended, null=all)
     * @param filterAuthType optional filter by authentication type
     * @param page page number (0-based)
     * @param pageSize number of users per page
     * @return list of filtered users for the given page
     */
    java.util.List<Account> getUsersWithFilters(String search, Boolean filterActive, Boolean filterSuspended, 
                                                String filterAuthType, int page, int pageSize);

    /**
     * Count users matching advanced filtering criteria (admin only)
     * @param search optional search term for email, firstname, or lastname
     * @param filterActive optional filter for active status (true=active, false=inactive, null=all)
     * @param filterSuspended optional filter for suspended status (true=suspended, false=not suspended, null=all)
     * @param filterAuthType optional filter by authentication type
     * @return total count of matching users
     */
    long countUsersWithFilters(String search, Boolean filterActive, Boolean filterSuspended, String filterAuthType);
}
