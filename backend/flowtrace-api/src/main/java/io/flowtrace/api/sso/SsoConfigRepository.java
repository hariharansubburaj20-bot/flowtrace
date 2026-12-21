package io.flowtrace.api.sso;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface SsoConfigRepository extends JpaRepository<SsoConfig, UUID> {

    Optional<SsoConfig> findByOrganizationId(UUID organizationId);

    Optional<SsoConfig> findByEmailDomainIgnoreCaseAndEnabledTrue(String emailDomain);

    boolean existsByEmailDomainIgnoreCaseAndEnabledTrueAndOrganizationIdNot(String emailDomain, UUID organizationId);
}
