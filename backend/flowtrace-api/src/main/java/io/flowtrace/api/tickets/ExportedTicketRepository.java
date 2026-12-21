package io.flowtrace.api.tickets;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ExportedTicketRepository extends JpaRepository<ExportedTicket, UUID> {

    List<ExportedTicket> findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(UUID organizationId, UUID projectId);
}
