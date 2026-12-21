package io.flowtrace.common.security;

public enum Role {
    OWNER,
    ADMIN,
    ENGINEER,
    QA_VIEWER;

    public boolean canManageOrganization() {
        return this == OWNER || this == ADMIN;
    }

    public boolean canConfigureSdk() {
        return this == OWNER || this == ADMIN || this == ENGINEER;
    }
}
