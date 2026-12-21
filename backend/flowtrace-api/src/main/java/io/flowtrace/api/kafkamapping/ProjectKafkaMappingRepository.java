package io.flowtrace.api.kafkamapping;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectKafkaMappingRepository extends JpaRepository<ProjectKafkaMapping, UUID> {

    List<ProjectKafkaMapping> findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(UUID organizationId, UUID projectId);

    Optional<ProjectKafkaMapping> findByIdAndOrganizationIdAndProjectId(UUID id, UUID organizationId, UUID projectId);

    boolean existsByConsumerGroupAndTopicPattern(String consumerGroup, String topicPattern);
}
