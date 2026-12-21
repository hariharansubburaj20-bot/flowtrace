package io.flowtrace.api.comments;

import io.flowtrace.api.comments.SpanCommentDtos.CreateSpanCommentRequest;
import io.flowtrace.api.comments.SpanCommentDtos.SpanCommentResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/traces/{traceId}/comments")
public class SpanCommentController {

    private final SpanCommentService commentService;

    public SpanCommentController(SpanCommentService commentService) {
        this.commentService = commentService;
    }

    @GetMapping
    public ResponseEntity<List<SpanCommentResponse>> listComments(
            @PathVariable UUID projectId,
            @PathVariable String traceId) {
        return ResponseEntity.ok(commentService.listComments(projectId, traceId));
    }

    @PostMapping
    public ResponseEntity<SpanCommentResponse> createComment(
            @PathVariable UUID projectId,
            @PathVariable String traceId,
            @Valid @RequestBody CreateSpanCommentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(commentService.createComment(projectId, traceId, request));
    }

    @DeleteMapping("/{commentId}")
    public ResponseEntity<Void> deleteComment(
            @PathVariable UUID projectId,
            @PathVariable String traceId,
            @PathVariable UUID commentId) {
        commentService.deleteComment(projectId, traceId, commentId);
        return ResponseEntity.noContent().build();
    }
}
