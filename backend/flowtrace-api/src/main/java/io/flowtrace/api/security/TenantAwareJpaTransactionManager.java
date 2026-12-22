package io.flowtrace.api.security;

import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

/**
 * Automatically binds PostgreSQL transaction-local {@code app.current_org_id} from {@link TenantContext}
 * at transaction begin so every authenticated JPA/repository operation executes under enforced RLS.
 * Because {@code is_local = true}, PostgreSQL automatically resets the setting on commit/rollback,
 * preventing cross-tenant leakage across pooled connections.
 */
@Configuration
public class TenantAwareJpaTransactionManager {

    @Bean
    @Primary
    public PlatformTransactionManager transactionManager(
            EntityManagerFactory entityManagerFactory,
            RlsContextHelper rlsContextHelper) {
        return new RlsJpaTransactionManager(entityManagerFactory, rlsContextHelper);
    }

    static final class RlsJpaTransactionManager extends JpaTransactionManager {

        private final RlsContextHelper rlsContextHelper;

        RlsJpaTransactionManager(EntityManagerFactory entityManagerFactory, RlsContextHelper rlsContextHelper) {
            super(entityManagerFactory);
            this.rlsContextHelper = rlsContextHelper;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            super.doBegin(transaction, definition);
            if (!rlsContextHelper.isPostgres()) {
                return;
            }
            TenantPrincipal principal = TenantContext.get();
            if (principal == null || principal.organizationId() == null) {
                return;
            }
            bindOrg(principal.organizationId());
        }

        private void bindOrg(UUID orgId) {
            EntityManagerFactory emf = getEntityManagerFactory();
            if (emf == null) {
                return;
            }
            EntityManagerHolder holder = (EntityManagerHolder) TransactionSynchronizationManager.getResource(emf);
            if (holder != null && holder.getEntityManager() != null) {
                rlsContextHelper.applyOrgContext(holder.getEntityManager(), orgId);
            }
        }
    }
}
