package io.flowtrace.api.security;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;

/**
 * Binds PostgreSQL transaction-local {@code app.current_org_id} for Row-Level Security enforcement.
 * Safe no-op on non-PostgreSQL databases (such as H2 in MockMvc tests).
 */
@Component
public class RlsContextHelper {

    public static final String SET_ORG_SQL = "SELECT set_config('app.current_org_id', :orgId, true)";

    private final boolean postgres;

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    public RlsContextHelper(DataSource dataSource) {
        this.postgres = detectPostgres(dataSource);
    }

    RlsContextHelper(boolean postgres) {
        this.postgres = postgres;
    }

    public boolean isPostgres() {
        return postgres;
    }

    /**
     * Binds {@code app.current_org_id} transaction-locally on the current JPA EntityManager.
     */
    public void applyOrgContext(UUID organizationId) {
        if (!postgres || organizationId == null || entityManager == null) {
            return;
        }
        applyOrgContext(entityManager, organizationId);
    }

    /**
     * Binds {@code app.current_org_id} transaction-locally on the given JPA EntityManager.
     */
    public void applyOrgContext(EntityManager em, UUID organizationId) {
        if (!postgres || organizationId == null || em == null) {
            return;
        }
        em.createNativeQuery(SET_ORG_SQL)
                .setParameter("orgId", organizationId.toString())
                .getSingleResult();
    }

    private static boolean detectPostgres(DataSource dataSource) {
        if (dataSource == null) {
            return false;
        }
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            String product = meta != null ? meta.getDatabaseProductName() : "";
            return product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
        } catch (SQLException ex) {
            throw new IllegalStateException("Unable to detect database product for RLS configuration", ex);
        }
    }
}
