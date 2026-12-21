package io.flowtrace.api.dlq;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

public interface DlqReplayRepository extends JpaRepository<DlqReplayRecord, UUID> {

    boolean existsByProjectIdAndDlqId(UUID projectId, String dlqId);

    @Query("SELECT r.dlqId FROM DlqReplayRecord r WHERE r.projectId = :projectId AND r.dlqId IN :dlqIds")
    Set<String> findReplayedDlqIds(@Param("projectId") UUID projectId, @Param("dlqIds") Collection<String> dlqIds);
}
