package io.flowtrace.api.savedview;

import io.flowtrace.api.savedview.SavedViewDtos.CreateSavedViewRequest;
import io.flowtrace.api.savedview.SavedViewDtos.SavedViewResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/saved-views")
public class SavedViewController {

    private final SavedViewService savedViewService;

    public SavedViewController(SavedViewService savedViewService) {
        this.savedViewService = savedViewService;
    }

    @GetMapping
    public ResponseEntity<List<SavedViewResponse>> listSavedViews(@PathVariable UUID projectId) {
        return ResponseEntity.ok(savedViewService.listSavedViews(projectId));
    }

    @PostMapping
    public ResponseEntity<SavedViewResponse> createSavedView(
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateSavedViewRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(savedViewService.createSavedView(projectId, request));
    }

    @DeleteMapping("/{viewId}")
    public ResponseEntity<Void> deleteSavedView(
            @PathVariable UUID projectId,
            @PathVariable UUID viewId) {
        savedViewService.deleteSavedView(projectId, viewId);
        return ResponseEntity.noContent().build();
    }
}
