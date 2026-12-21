package io.flowtrace.api.tickets;

import io.flowtrace.api.tickets.TicketDtos.ExportTicketRequest;
import io.flowtrace.api.tickets.TicketDtos.ExportedTicketResponse;
import io.flowtrace.api.tickets.TicketDtos.IssueTrackerConfigResponse;
import io.flowtrace.api.tickets.TicketDtos.UpsertIssueTrackerRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    @GetMapping("/integrations/issue-trackers")
    public ResponseEntity<List<IssueTrackerConfigResponse>> listIssueTrackers(@PathVariable UUID projectId) {
        return ResponseEntity.ok(ticketService.listIssueTrackers(projectId));
    }

    @PutMapping("/integrations/issue-trackers")
    public ResponseEntity<IssueTrackerConfigResponse> upsertIssueTracker(
            @PathVariable UUID projectId,
            @Valid @RequestBody UpsertIssueTrackerRequest request) {
        return ResponseEntity.ok(ticketService.upsertIssueTracker(projectId, request));
    }

    @DeleteMapping("/integrations/issue-trackers/{provider}")
    public ResponseEntity<Void> deleteIssueTracker(
            @PathVariable UUID projectId,
            @PathVariable IssueTrackerProvider provider) {
        ticketService.deleteIssueTracker(projectId, provider);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/tickets")
    public ResponseEntity<ExportedTicketResponse> exportTicket(
            @PathVariable UUID projectId,
            @Valid @RequestBody ExportTicketRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ticketService.exportTicket(projectId, request));
    }

    @GetMapping("/tickets")
    public ResponseEntity<List<ExportedTicketResponse>> listExportedTickets(@PathVariable UUID projectId) {
        return ResponseEntity.ok(ticketService.listExportedTickets(projectId));
    }
}
