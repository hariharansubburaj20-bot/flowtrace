package io.flowtrace.api.savedview;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "saved_views")
public class SavedView {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "page_key", nullable = false, length = 40)
    private String pageKey;

    @Column(name = "filter_state_json", nullable = false, columnDefinition = "TEXT")
    private String filterStateJson;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected SavedView() {
    }

    public SavedView(
            UUID id,
            UUID organizationId,
            UUID projectId,
            String name,
            String pageKey,
            String filterStateJson,
            UUID createdBy) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.name = name;
        this.pageKey = pageKey;
        this.filterStateJson = filterStateJson;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public String getName() { return name; }
    public String getPageKey() { return pageKey; }
    public String getFilterStateJson() { return filterStateJson; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
}
