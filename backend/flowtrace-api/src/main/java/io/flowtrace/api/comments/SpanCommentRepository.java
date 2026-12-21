package io.flowtrace.api.comments;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SpanCommentRepository extends JpaRepository<SpanComment, UUID> {

    List<SpanComment> findByOrganizationIdAndProjectIdAndTraceIdOrderByCreatedAtAsc(
            UUID organizationId,
            UUID projectId,
            String traceId);

    Optional<SpanComment> findByIdAndOrganizationIdAndProjectIdAndTraceId(
            UUID id,
            UUID organizationId,
            UUID projectId,
            String traceId);
}
