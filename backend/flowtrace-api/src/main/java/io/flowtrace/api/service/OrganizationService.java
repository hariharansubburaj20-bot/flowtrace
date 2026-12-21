package io.flowtrace.api.service;

import io.flowtrace.api.domain.Organization;
import io.flowtrace.api.domain.OrganizationMember;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.OrganizationMemberRepository;
import io.flowtrace.api.repository.OrganizationRepository;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.common.security.Role;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class OrganizationService {

    private final OrganizationRepository organizationRepository;
    private final OrganizationMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;

    public OrganizationService(
            OrganizationRepository organizationRepository,
            OrganizationMemberRepository memberRepository,
            UserRepository userRepository,
            AuditLogService auditLogService) {
        this.organizationRepository = organizationRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public Organization getCurrentOrganization() {
        UUID orgId = TenantContext.requireOrganizationId();
        return organizationRepository.findById(orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found"));
    }

    @Transactional(readOnly = true)
    public List<MemberView> listMembers(UUID requestedOrgId) {
        UUID activeOrgId = TenantContext.requireOrganizationId();
        if (!activeOrgId.equals(requestedOrgId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found");
        }
        return memberRepository.findByOrganizationId(activeOrgId).stream()
                .map(m -> {
                    User u = userRepository.findById(m.getUserId()).orElse(null);
                    return new MemberView(
                            m.getId(),
                            m.getUserId(),
                            u != null ? u.getEmail() : "unknown",
                            u != null ? u.getFullName() : "Unknown",
                            m.getRole(),
                            m.getCreatedAt().toString()
                    );
                })
                .toList();
    }

    @Transactional
    public MemberView addMember(UUID requestedOrgId, String email, Role role) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.organizationId().equals(requestedOrgId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found");
        }
        if (!principal.role().canManageOrganization()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only OWNER or ADMIN can manage members");
        }

        User user = userRepository.findByEmailIgnoreCase(email.trim())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found"));

        if (memberRepository.findByOrganizationIdAndUserId(requestedOrgId, user.getId()).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_MEMBER", "User is already a member of this organization");
        }

        OrganizationMember saved = memberRepository.save(
                new OrganizationMember(UUID.randomUUID(), requestedOrgId, user.getId(), role)
        );
        auditLogService.record(requestedOrgId, principal.userId(), "MEMBER_ADDED", "USER", user.getId().toString(), null);
        return new MemberView(saved.getId(), user.getId(), user.getEmail(), user.getFullName(), saved.getRole(), saved.getCreatedAt().toString());
    }

    public record MemberView(
            UUID memberId,
            UUID userId,
            String email,
            String fullName,
            Role role,
            String joinedAt
    ) {
    }
}
