package io.flowtrace.api.livetail;

import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.common.security.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/live-tail")
@Transactional(readOnly = true)
public class LiveTailSseController {

    private final ProjectRepository projectRepository;
    private final LiveTailBroadcaster broadcaster;

    public LiveTailSseController(ProjectRepository projectRepository, LiveTailBroadcaster broadcaster) {
        this.projectRepository = projectRepository;
        this.broadcaster = broadcaster;
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @PathVariable UUID projectId,
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String transactionId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));

        return broadcaster.subscribeSse(projectId, new LiveTailFilter(service, status, transactionId));
    }
}
