package io.flowtrace.api.observability;

import io.flowtrace.api.observability.ObservabilityDtos.*;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/projects/{projectId}")
public class ObservabilityController {

    private final ObservabilityService observabilityService;

    public ObservabilityController(ObservabilityService observabilityService) {
        this.observabilityService = observabilityService;
    }

    @GetMapping("/transactions")
    public ResponseEntity<List<TransactionSummary>> searchTransactions(
            @PathVariable UUID projectId,
            @RequestParam(required = false) String transactionId,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String correlationId,
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(24, ChronoUnit.HOURS);
        return ResponseEntity.ok(observabilityService.searchTransactions(
                projectId, transactionId, traceId, correlationId, service, status, start, end, page, size));
    }

    @GetMapping("/transactions/{traceId}")
    public ResponseEntity<TransactionTraceDetail> getTrace(
            @PathVariable UUID projectId,
            @PathVariable String traceId) {
        return ResponseEntity.ok(observabilityService.getTransactionTrace(projectId, traceId));
    }

    @GetMapping("/service-map")
    public ResponseEntity<ServiceMapResponse> getServiceMap(
            @PathVariable UUID projectId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(24, ChronoUnit.HOURS);
        return ResponseEntity.ok(observabilityService.getServiceMap(projectId, start, end));
    }

    @GetMapping("/kafka/overview")
    public ResponseEntity<KafkaOverviewResponse> getKafkaOverview(
            @PathVariable UUID projectId,
            @RequestParam(required = false) String topic,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(24, ChronoUnit.HOURS);
        return ResponseEntity.ok(observabilityService.getKafkaOverview(projectId, topic, start, end));
    }

    @GetMapping("/kafka/topics/{topic}/partitions")
    public ResponseEntity<KafkaTopicPartitionsResponse> getKafkaTopicPartitions(
            @PathVariable UUID projectId,
            @PathVariable String topic,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(24, ChronoUnit.HOURS);
        return ResponseEntity.ok(observabilityService.getKafkaTopicPartitions(projectId, topic, start, end));
    }

    @GetMapping("/errors")
    public ResponseEntity<List<ErrorGroupSummary>> getErrors(
            @PathVariable UUID projectId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(24, ChronoUnit.HOURS);
        return ResponseEntity.ok(observabilityService.getErrorGroups(projectId, start, end));
    }

    @GetMapping("/errors/{fingerprint}")
    public ResponseEntity<ErrorGroupDetail> getErrorDetail(
            @PathVariable UUID projectId,
            @PathVariable String fingerprint,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(30, ChronoUnit.DAYS);
        return ResponseEntity.ok(observabilityService.getErrorGroupDetail(projectId, fingerprint, start, end));
    }

    @GetMapping("/performance/summary")
    public ResponseEntity<PerformanceSummaryResponse> getPerformanceSummary(
            @PathVariable UUID projectId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        Instant end = to != null ? to : Instant.now();
        Instant start = from != null ? from : end.minus(24, ChronoUnit.HOURS);
        return ResponseEntity.ok(observabilityService.getPerformanceSummary(projectId, start, end));
    }

    @GetMapping("/qa/compare")
    public ResponseEntity<QaTraceComparison> compareTraces(
            @PathVariable UUID projectId,
            @RequestParam String baselineTraceId,
            @RequestParam String targetTraceId) {
        return ResponseEntity.ok(observabilityService.compareTraces(projectId, baselineTraceId, targetTraceId));
    }

    @GetMapping("/qa/export")
    public ResponseEntity<?> exportTrace(
            @PathVariable UUID projectId,
            @RequestParam String traceId,
            @RequestParam(defaultValue = "json") String format) {
        TransactionTraceDetail trace = observabilityService.getTransactionTrace(projectId, traceId);
        if ("csv".equalsIgnoreCase(format)) {
            String csv = observabilityService.exportTraceAsCsv(trace);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"trace-" + traceId + ".csv\"")
                    .contentType(MediaType.parseMediaType("text/csv"))
                    .body(csv);
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"trace-" + traceId + ".json\"")
                .body(trace);
    }
}
