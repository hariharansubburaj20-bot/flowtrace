package io.flowtrace.api.story;

import io.flowtrace.api.story.TransactionStoryDtos.TransactionStoryResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/transactions")
public class TransactionStoryController {

    private final TransactionStoryService storyService;

    public TransactionStoryController(TransactionStoryService storyService) {
        this.storyService = storyService;
    }

    @GetMapping("/{traceId}/story")
    public ResponseEntity<TransactionStoryResponse> getTransactionStory(
            @PathVariable UUID projectId,
            @PathVariable String traceId) {
        return ResponseEntity.ok(storyService.getTransactionStory(projectId, traceId));
    }
}
