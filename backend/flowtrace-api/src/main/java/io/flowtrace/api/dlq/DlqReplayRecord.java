package io.flowtrace.api.dlq;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dlq_replays",
       uniqueConstraints = @UniqueConstraint(name = "uq_dlq_replay_project_dlq", columnNames = {"project_id", "dlq_id"}))
public class DlqReplayRecord {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "dlq_id", nullable = false, length = 128)
    private String dlqId;

    @Column(name = "replayed_by")
    private UUID replayedBy;

    @Column(name = "replayed_at", nullable = false, updatable = false)
    private Instant replayedAt;

    protected DlqReplayRecord() {
    }

    public DlqReplayRecord(UUID id, UUID organizationId, UUID projectId, String dlqId, UUID replayedBy) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.dlqId = dlqId;
        this.replayedBy = replayedBy;
        this.replayedAt = Instant.now();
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

    public String getDlqId() {
        return dlqId;
    }

    public UUID getReplayedBy() {
        return replayedBy;
    }

    public Instant getReplayedAt() {
        return replayedAt;
    }
}
