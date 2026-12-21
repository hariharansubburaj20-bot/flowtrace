package io.flowtrace.api.baseline;

import io.flowtrace.api.baseline.BaselineDtos.CreateBaselineRequest;
import io.flowtrace.api.baseline.BaselineDtos.GoldenBaselineResponse;
import io.flowtrace.api.baseline.BaselineDtos.RegressionGateRequest;
import io.flowtrace.api.baseline.BaselineDtos.RegressionGateResult;
import io.flowtrace.api.security.ApiKeyOrJwtAuthHelper;
import io.flowtrace.api.security.ApiKeyOrJwtAuthHelper.AuthScope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}")
public class BaselineController {

    private final BaselineService baselineService;
    private final ApiKeyOrJwtAuthHelper authHelper;

    public BaselineController(BaselineService baselineService, ApiKeyOrJwtAuthHelper authHelper) {
        this.baselineService = baselineService;
        this.authHelper = authHelper;
    }

    @GetMapping("/baselines")
    public ResponseEntity<List<GoldenBaselineResponse>> listBaselines(@PathVariable UUID projectId) {
        return ResponseEntity.ok(baselineService.listBaselines(projectId));
    }

    @PostMapping("/baselines")
    public ResponseEntity<GoldenBaselineResponse> createBaseline(
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateBaselineRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(baselineService.createBaseline(projectId, request));
    }

    @DeleteMapping("/baselines/{baselineId}")
    public ResponseEntity<Void> deleteBaseline(
            @PathVariable UUID projectId,
            @PathVariable UUID baselineId) {
        baselineService.deleteBaseline(projectId, baselineId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/ci/regression-gate")
    public ResponseEntity<RegressionGateResult> runRegressionGate(
            @PathVariable UUID projectId,
            @RequestBody RegressionGateRequest request,
            HttpServletRequest httpRequest) {
        AuthScope scope = authHelper.requireProjectAccess(httpRequest, projectId);
        RegressionGateResult result = baselineService.runRegressionGate(scope, request);
        boolean failOnRegression = request.failOnRegression() == null || request.failOnRegression();
        if (!result.passed() && failOnRegression) {
            return ResponseEntity.unprocessableEntity().body(result);
        }
        return ResponseEntity.ok(result);
    }
}
