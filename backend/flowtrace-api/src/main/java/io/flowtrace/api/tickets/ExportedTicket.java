package io.flowtrace.api.tickets;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "exported_tickets")
public class ExportedTicket {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider", nullable = false, length = 24)
    private IssueTrackerProvider provider;

    @Column(name = "external_ticket_id", nullable = false, length = 120)
    private String externalTicketId;

    @Column(name = "external_url", nullable = false, length = 1024)
    private String externalUrl;

    @Column(name = "trace_id", length = 64)
    private String traceId;

    @Column(name = "error_fingerprint", length = 64)
    private String errorFingerprint;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ExportedTicket() {
    }

    public ExportedTicket(
            UUID id,
            UUID organizationId,
            UUID projectId,
            IssueTrackerProvider provider,
            String externalTicketId,
            String externalUrl,
            String traceId,
            String errorFingerprint,
            String title,
            UUID createdBy) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.provider = provider;
        this.externalTicketId = externalTicketId;
        this.externalUrl = externalUrl;
        this.traceId = traceId;
        this.errorFingerprint = errorFingerprint;
        this.title = title;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getProjectId() {
        return projectId;
    }

    public IssueTrackerProvider getProvider() {
        return provider;
    }

    public String getExternalTicketId() {
        return externalTicketId;
    }

    public String getExternalUrl() {
        return externalUrl;
    }

    public String getTraceId() {
        return traceId;
    }

    public String getErrorFingerprint() {
        return errorFingerprint;
    }

    public String getTitle() {
        return title;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
