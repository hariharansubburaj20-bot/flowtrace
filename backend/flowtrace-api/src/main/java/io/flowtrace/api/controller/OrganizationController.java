package io.flowtrace.api.controller;

import io.flowtrace.api.domain.Organization;
import io.flowtrace.api.service.OrganizationService;
import io.flowtrace.api.service.OrganizationService.MemberView;
import io.flowtrace.common.security.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/orgs")
public class OrganizationController {

    private final OrganizationService organizationService;

    public OrganizationController(OrganizationService organizationService) {
        this.organizationService = organizationService;
    }

    @GetMapping("/current")
    public ResponseEntity<Organization> getCurrent() {
        return ResponseEntity.ok(organizationService.getCurrentOrganization());
    }

    @GetMapping("/{orgId}/members")
    public ResponseEntity<List<MemberView>> listMembers(@PathVariable UUID orgId) {
        return ResponseEntity.ok(organizationService.listMembers(orgId));
    }

    @PostMapping("/{orgId}/members")
    public ResponseEntity<MemberView> addMember(
            @PathVariable UUID orgId,
            @Valid @RequestBody AddMemberRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(organizationService.addMember(orgId, request.email(), request.role()));
    }

    public record AddMemberRequest(
            @NotBlank @Email String email,
            @NotNull Role role
    ) {
    }
}
