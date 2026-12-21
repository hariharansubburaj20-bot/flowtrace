package io.flowtrace.api.dlq;

import io.flowtrace.api.dlq.DlqDtos.DlqRecordDto;
import io.flowtrace.api.dlq.DlqDtos.DlqReplayRequest;
import io.flowtrace.api.dlq.DlqDtos.DlqReplayResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/kafka/dlq")
public class DlqController {

    private final DlqService dlqService;

    public DlqController(DlqService dlqService) {
        this.dlqService = dlqService;
    }

    @GetMapping
    public ResponseEntity<List<DlqRecordDto>> listDlq(@PathVariable UUID projectId) {
        return ResponseEntity.ok(dlqService.listDlqRecords(projectId));
    }

    @PostMapping("/replay")
    public ResponseEntity<DlqReplayResponse> replayDlq(
            @PathVariable UUID projectId,
            @RequestBody(required = false) DlqReplayRequest request) {
        List<String> dlqIds = request != null ? request.dlqIds() : List.of();
        return ResponseEntity.ok(dlqService.replayDlqRecords(projectId, dlqIds));
    }
}
