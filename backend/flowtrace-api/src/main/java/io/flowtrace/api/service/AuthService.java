package io.flowtrace.api.service;

import io.flowtrace.api.domain.Organization;
import io.flowtrace.api.domain.OrganizationMember;
import io.flowtrace.api.domain.Project;
import io.flowtrace.api.domain.User;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.OrganizationMemberRepository;
import io.flowtrace.api.repository.OrganizationRepository;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.repository.UserRepository;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.api.security.RlsContextHelper;
import io.flowtrace.common.security.Role;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final OrganizationMemberRepository memberRepository;
    private final ProjectRepository projectRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuditLogService auditLogService;
    private final RlsContextHelper rlsContextHelper;

    @Autowired
    public AuthService(
            UserRepository userRepository,
            OrganizationRepository organizationRepository,
            OrganizationMemberRepository memberRepository,
            ProjectRepository projectRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            AuditLogService auditLogService,
            RlsContextHelper rlsContextHelper) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.memberRepository = memberRepository;
        this.projectRepository = projectRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.auditLogService = auditLogService;
        this.rlsContextHelper = rlsContextHelper;
    }

    public AuthService(
            UserRepository userRepository,
            OrganizationRepository organizationRepository,
            OrganizationMemberRepository memberRepository,
            ProjectRepository projectRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            AuditLogService auditLogService) {
        this(userRepository, organizationRepository, memberRepository, projectRepository,
                passwordEncoder, jwtService, auditLogService, null);
    }

    @Transactional
    public AuthResult register(String email, String password, String fullName, String organizationName) {
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_EXISTS", "An account with this email already exists");
        }

        String slug = toUniqueSlug(organizationName);
        UUID orgId = UUID.randomUUID();
        Organization org = organizationRepository.save(new Organization(orgId, organizationName.trim(), slug));

        UUID userId = UUID.randomUUID();
        User user = userRepository.save(new User(userId, email.trim(), passwordEncoder.encode(password), fullName.trim()));

        memberRepository.save(new OrganizationMember(UUID.randomUUID(), orgId, userId, Role.OWNER));

        // Bind RLS org context before inserting tenant-scoped default project and audit log
        if (rlsContextHelper != null) {
            rlsContextHelper.applyOrgContext(orgId);
        }

        // Provision a default project so new tenants can start instrumenting immediately
        projectRepository.save(new Project(UUID.randomUUID(), orgId, "Default Project", "PRODUCTION", 30));

        auditLogService.record(orgId, userId, "USER_REGISTERED", "ORGANIZATION", orgId.toString(), null);

        String token = jwtService.generateToken(user.getId(), org.getId(), user.getEmail(), Role.OWNER);
        return new AuthResult(token, user.getId(), user.getEmail(), user.getFullName(), org.getId(), org.getName(), Role.OWNER);
    }

    @Transactional(readOnly = true)
    public AuthResult login(String email, String password) {
        User user = userRepository.findByEmailIgnoreCase(email.trim())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password"));

        if (!user.isActive() || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password");
        }

        OrganizationMember membership = memberRepository.findByUserId(user.getId()).stream()
                .findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "NO_ORGANIZATION", "User does not belong to any organization"));

        Organization org = organizationRepository.findById(membership.getOrganizationId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORG_NOT_FOUND", "Organization not found"));

        String token = jwtService.generateToken(user.getId(), org.getId(), user.getEmail(), membership.getRole());
        return new AuthResult(token, user.getId(), user.getEmail(), user.getFullName(), org.getId(), org.getName(), membership.getRole());
    }

    private String toUniqueSlug(String name) {
        String base = name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        if (base.isBlank()) {
            base = "org";
        }
        String candidate = base;
        if (organizationRepository.existsBySlug(candidate)) {
            candidate = base + "-" + UUID.randomUUID().toString().substring(0, 6);
        }
        return candidate;
    }

    public record AuthResult(
            String accessToken,
            UUID userId,
            String email,
            String fullName,
            UUID organizationId,
            String organizationName,
            Role role
    ) {
    }
}
