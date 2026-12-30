package com.wisemapping.security;

public enum MapAccessPermission {
    READ,
    WRITE,
    /**
     * The map is shared with the user: its creator, a collaborator of any role, or the administrator. That the
     * map is public does not count: it shows the map as it is now, not what it was before being published.
     */
    SHARED
}
