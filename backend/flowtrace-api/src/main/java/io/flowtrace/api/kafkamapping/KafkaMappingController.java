package io.flowtrace.api.kafkamapping;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/kafka/mappings")
public class KafkaMappingController {

    private final ProjectKafkaMappingRepository mappingRepository;
    private final ProjectRepository projectRepository;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;

    public KafkaMappingController(
            ProjectKafkaMappingRepository mappingRepository,
            ProjectRepository projectRepository,
            AuditLogService auditLogService,
            ObjectMapper objectMapper) {
        this.mappingRepository = mappingRepository;
        this.projectRepository = projectRepository;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public ResponseEntity<List<KafkaMappingResponse>> listMappings(@PathVariable UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        requireProjectAccess(projectId, orgId);

        List<KafkaMappingResponse> mappings = mappingRepository
                .findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(orgId, projectId)
                .stream()
                .map(KafkaMappingResponse::from)
                .toList();
        return ResponseEntity.ok(mappings);
    }

    @PostMapping
    @Transactional
    public ResponseEntity<KafkaMappingResponse> createMapping(
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateKafkaMappingRequest request) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions to configure Kafka mappings");
        }

        UUID orgId = principal.organizationId();
        requireProjectAccess(projectId, orgId);

        String consumerGroup = request.consumerGroup().trim();
        String topicPattern = request.topicPattern().trim();

        if (mappingRepository.existsByConsumerGroupAndTopicPattern(consumerGroup, topicPattern)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "KAFKA_MAPPING_EXISTS",
                    "A mapping for this consumer group and topic pattern already exists"
            );
        }

        ProjectKafkaMapping saved = mappingRepository.save(new ProjectKafkaMapping(
                UUID.randomUUID(),
                orgId,
                projectId,
                consumerGroup,
                topicPattern
        ));

        auditLogService.record(
                orgId,
                principal.userId(),
                "KAFKA_MAPPING_CREATED",
                "KAFKA_MAPPING",
                saved.getId().toString(),
                toMetadataJson(Map.of(
                        "projectId", projectId.toString(),
                        "consumerGroup", consumerGroup,
                        "topicPattern", topicPattern
                ))
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(KafkaMappingResponse.from(saved));
    }

    @DeleteMapping("/{mappingId}")
    @Transactional
    public ResponseEntity<Void> deleteMapping(
            @PathVariable UUID projectId,
            @PathVariable UUID mappingId) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions to delete Kafka mappings");
        }

        UUID orgId = principal.organizationId();
        requireProjectAccess(projectId, orgId);

        ProjectKafkaMapping mapping = mappingRepository
                .findByIdAndOrganizationIdAndProjectId(mappingId, orgId, projectId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "KAFKA_MAPPING_NOT_FOUND", "Kafka mapping not found"));

        mappingRepository.delete(mapping);
        auditLogService.record(
                orgId,
                principal.userId(),
                "KAFKA_MAPPING_DELETED",
                "KAFKA_MAPPING",
                mappingId.toString(),
                toMetadataJson(Map.of(
                        "projectId", projectId.toString(),
                        "consumerGroup", mapping.getConsumerGroup(),
                        "topicPattern", mapping.getTopicPattern()
                ))
        );
        return ResponseEntity.noContent().build();
    }

    private void requireProjectAccess(UUID projectId, UUID orgId) {
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
    }

    private String toMetadataJson(Map<String, String> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    public record CreateKafkaMappingRequest(
            @NotBlank @Size(max = 180) String consumerGroup,
            @NotBlank @Size(max = 180) String topicPattern
    ) {
    }

    public record KafkaMappingResponse(
            UUID id,
            UUID projectId,
            String consumerGroup,
            String topicPattern,
            String createdAt
    ) {
        static KafkaMappingResponse from(ProjectKafkaMapping entity) {
            return new KafkaMappingResponse(
                    entity.getId(),
                    entity.getProjectId(),
                    entity.getConsumerGroup(),
                    entity.getTopicPattern(),
                    entity.getCreatedAt().toString()
            );
        }
    }
}
