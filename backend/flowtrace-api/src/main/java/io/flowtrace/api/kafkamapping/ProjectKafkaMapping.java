package io.flowtrace.api.kafkamapping;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "project_kafka_mappings",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_kafka_mapping_group_topic",
                columnNames = {"consumer_group", "topic_pattern"}
        )
)
public class ProjectKafkaMapping {

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "consumer_group", nullable = false, length = 180)
    private String consumerGroup;

    @Column(name = "topic_pattern", nullable = false, length = 180)
    private String topicPattern;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ProjectKafkaMapping() {
    }

    public ProjectKafkaMapping(
            UUID id,
            UUID organizationId,
            UUID projectId,
            String consumerGroup,
            String topicPattern) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.consumerGroup = consumerGroup;
        this.topicPattern = topicPattern;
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

    public String getConsumerGroup() {
        return consumerGroup;
    }

    public String getTopicPattern() {
        return topicPattern;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
