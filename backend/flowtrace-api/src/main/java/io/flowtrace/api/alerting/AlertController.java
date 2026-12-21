package io.flowtrace.api.alerting;

import io.flowtrace.api.alerting.AlertDtos.AlertDeliveryResponse;
import io.flowtrace.api.alerting.AlertDtos.AlertRuleResponse;
import io.flowtrace.api.alerting.AlertDtos.CreateAlertRuleRequest;
import io.flowtrace.api.alerting.AlertDtos.UpdateAlertRuleRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}/alerts")
public class AlertController {

    private final AlertEvaluationService alertService;

    public AlertController(AlertEvaluationService alertService) {
        this.alertService = alertService;
    }

    @GetMapping
    public ResponseEntity<List<AlertRuleResponse>> listRules(@PathVariable UUID projectId) {
        return ResponseEntity.ok(alertService.listRules(projectId));
    }

    @PostMapping
    public ResponseEntity<AlertRuleResponse> createRule(
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateAlertRuleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(alertService.createRule(projectId, request));
    }

    @PatchMapping("/{ruleId}")
    public ResponseEntity<AlertRuleResponse> updateRule(
            @PathVariable UUID projectId,
            @PathVariable UUID ruleId,
            @Valid @RequestBody UpdateAlertRuleRequest request) {
        return ResponseEntity.ok(alertService.updateRule(projectId, ruleId, request));
    }

    @DeleteMapping("/{ruleId}")
    public ResponseEntity<Void> deleteRule(
            @PathVariable UUID projectId,
            @PathVariable UUID ruleId) {
        alertService.deleteRule(projectId, ruleId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/deliveries")
    public ResponseEntity<List<AlertDeliveryResponse>> listDeliveries(@PathVariable UUID projectId) {
        return ResponseEntity.ok(alertService.listDeliveries(projectId));
    }

    @PostMapping("/{ruleId}/test")
    public ResponseEntity<AlertDeliveryResponse> sendTestAlert(
            @PathVariable UUID projectId,
            @PathVariable UUID ruleId) {
        return ResponseEntity.ok(alertService.sendTestAlert(projectId, ruleId));
    }
}
