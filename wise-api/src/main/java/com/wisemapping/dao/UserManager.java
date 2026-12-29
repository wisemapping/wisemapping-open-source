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

package com.wisemapping.dao;

import com.wisemapping.model.AccessAuditory;
import com.wisemapping.model.Collaborator;
import com.wisemapping.model.Account;
import com.wisemapping.model.InactiveUserResult;
import com.wisemapping.model.SuspensionReason;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Calendar;
import java.util.Collection;
import java.util.List;

public interface UserManager {

    List<Account> getAllUsers();

    Account getUserBy(String email);

    /**
     * Accounts whose email matches ignoring case. Not index-backed: prefer {@link #getUserBy(String)}
     * and use this only as a fallback when the exact lookup finds nothing.
     */
    @NotNull
    List<Account> getUsersByEmailIgnoreCase(@NotNull String email);

    Account getUserBy(int id);

    void createUser(Account user);

    void auditLogin(@NotNull AccessAuditory accessAuditory);

    void updateUser(Account user);

    Account getUserByActivationCode(long code);

    @Nullable
    Account getUserByResetPasswordToken(@NotNull String hashedToken);

    Collaborator getCollaboratorBy(String email);

    Account createUser(Account user, Collaborator col);

    /** The account, locked until the transaction ends, or null when it does not exist (any more). */
    @Nullable
    Account lockUser(int id);

    void removeUser(@NotNull Account user);

    /**
     * Get all users with pagination support
     * @param offset starting position for pagination
     * @param limit maximum number of results to return
     * @return list of users for the given page
     */
    List<Account> getAllUsers(int offset, int limit);

    /**
     * Count total number of users
     * @return total count of users
     */
    long countAllUsers();

    /**
     * Get users with search filtering and pagination
     * @param search search term for email, firstname, or lastname
     * @param offset starting position for pagination
     * @param limit maximum number of results to return
     * @return list of filtered users for the given page
     */
    List<Account> searchUsers(String search, int offset, int limit);

    /**
     * Count users matching search criteria
     * @param search search term for email, firstname, or lastname
     * @return total count of matching users
     */
    long countUsersBySearch(String search);

    /**
     * Find users who are inactive since a specific date
     * @param cutoffDate users created before this date and with no activity since
     * @param creationCutoffDate only check users created before this date
     * @param offset starting position for pagination
     * @param limit maximum number of results to return
     * @return list of inactive users
     */
    List<Account> findUsersInactiveSince(Calendar cutoffDate, Calendar creationCutoffDate, int offset, int limit);
    
    List<InactiveUserResult> findInactiveUsersWithActivity(Calendar cutoffDate, Calendar creationCutoffDate, int offset, int limit);

    /**
     * Find suspended users for mindmap migration
     * @param offset starting position for pagination
     * @param limit maximum number of results to return
     * @return list of suspended users
     */
    List<Account> findSuspendedUsers(int offset, int limit);

    /**
     * Find users suspended for inactivity with pagination.
     * @param offset starting position
     * @param limit maximum number of results
     * @return list of users suspended for inactivity
     */
    List<Account> findUsersSuspendedForInactivity(int offset, int limit);

    /**
     * Count users who are inactive since a specific date
     * @param cutoffDate users created before this date and with no activity since
     * @param creationCutoffDate only check users created before this date
     * @return total count of inactive users
     */
    long countUsersInactiveSince(Calendar cutoffDate, Calendar creationCutoffDate);

    /**
     * Find the last login date for a user
     * @param userId the user ID
     * @return the last login date, or null if no login found
     */
    @Nullable
    Calendar findLastLoginDate(int userId);

    /**
     * Suspend a user with a specific reason
     * @param user the user to suspend
     * @param reason the suspension reason
     */
    void suspendUser(@NotNull Account user, @NotNull SuspensionReason reason);

    /**
     * Unsuspend a user and restore their mindmaps if they were suspended for inactivity
     * @param user the user to unsuspend
     * @return number of mindmaps restored, or 0 if none were restored
     */
    int unsuspendUser(@NotNull Account user);

    /**
     * Get users with advanced filtering and pagination
     * @param search optional search term for email, firstname, or lastname
     * @param filterActive optional filter for active status (true=active, false=inactive, null=all)
     * @param filterSuspended optional filter for suspended status (true=suspended, false=not suspended, null=all)
     * @param filterAuthType optional filter by authentication type
     * @param offset starting position for pagination
     * @param limit maximum number of results to return
     * @return list of filtered users for the given page
     */
    List<Account> getUsersWithFilters(String search, Boolean filterActive, Boolean filterSuspended, 
                                      String filterAuthType, int offset, int limit);

    /**
     * Find a Facebook OAuth2 user by their Facebook user ID (stored in oauth_token).
     * Accepts a collection of candidate token values so that both the legacy plaintext
     * form and the new encrypted form can be matched in a single query, preserving
     * backward compatibility during the transition period.
     *
     * @param candidateTokens one or more token values to match against oauth_token
     *                        (typically the raw Facebook ID plus its encrypted form)
     * @return the matching account, or null if not found
     */
    @Nullable
    Account getUserByFacebookId(@NotNull Collection<String> candidateTokens);

    /**
     * Count users matching advanced filtering criteria
     * @param search optional search term for email, firstname, or lastname
     * @param filterActive optional filter for active status (true=active, false=inactive, null=all)
     * @param filterSuspended optional filter for suspended status (true=suspended, false=not suspended, null=all)
     * @param filterAuthType optional filter by authentication type
     * @return total count of matching users
     */
    long countUsersWithFilters(String search, Boolean filterActive, Boolean filterSuspended, String filterAuthType);

}
