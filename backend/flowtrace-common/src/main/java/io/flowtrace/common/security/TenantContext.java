package io.flowtrace.common.security;

import java.util.UUID;

public final class TenantContext {

    private static final ThreadLocal<TenantPrincipal> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void set(TenantPrincipal principal) {
        CURRENT.set(principal);
    }

    public static TenantPrincipal get() {
        return CURRENT.get();
    }

    public static UUID requireOrganizationId() {
        TenantPrincipal principal = CURRENT.get();
        if (principal == null || principal.organizationId() == null) {
            throw new IllegalStateException("No organization context present in current request");
        }
        return principal.organizationId();
    }

    public static void clear() {
        CURRENT.remove();
    }

    public record TenantPrincipal(
            UUID userId,
            UUID organizationId,
            String email,
            Role role
    ) {
    }
}
