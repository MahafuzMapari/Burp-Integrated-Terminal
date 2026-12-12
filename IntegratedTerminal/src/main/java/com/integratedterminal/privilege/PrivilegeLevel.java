package com.integratedterminal.privilege;

public enum PrivilegeLevel {
    NORMAL,
    /** Elevation was requested; the OS has not (yet) been observed to grant it. */
    ELEVATED_REQUESTED,
    /** A process owned by root was observed below the session's root process. */
    ELEVATED_VERIFIED;

    public boolean isElevated() { return this != NORMAL; }
}
