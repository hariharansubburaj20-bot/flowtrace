package io.flowtrace.api.observability;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class ObservabilityDtos {

    private ObservabilityDtos() {
    }

    public record TransactionSummary(
            String traceId,
            String transactionId,
            String correlationId,
            String rootService,
            String rootOperation,
            String status,
            Instant startTime,
            long totalDurationMicros,
            int spanCount,
            int errorCount
    ) {
    }

    public record SpanDetail(
            String eventId,
            String traceId,
            String spanId,
            String parentSpanId,
            String transactionId,
            String correlationId,
            String serviceName,
            String operationName,
            String spanKind,
            String eventType,
            String status,
            Instant startTime,
            Instant endTime,
            long durationMicros,
            long offsetFromTraceStartMicros,
            int depth,
            String kafkaTopic,
            Integer kafkaPartition,
            Long kafkaOffset,
            String kafkaConsumerGroup,
            int kafkaRetryCount,
            String errorClass,
            String errorMessage,
            String errorStackTrace,
            String errorFingerprint,
            Map<String, String> attributes
    ) {
    }

    public record GraphNode(String id, String label, String eventType, String status, long durationMicros) {
    }

    public record GraphEdge(String id, String source, String target, String label, boolean error) {
    }

    public record TransactionTraceDetail(
            String traceId,
            String transactionId,
            String correlationId,
            String status,
            Instant startTime,
            long totalDurationMicros,
            List<SpanDetail> spans,
            List<GraphNode> nodes,
            List<GraphEdge> edges
    ) {
    }

    public record ServiceNodeMetric(
            String serviceName,
            long requestCount,
            long errorCount,
            double errorRatePercent,
            double avgLatencyMs,
            double p95LatencyMs,
            double p99LatencyMs
    ) {
    }

    public record ServiceEdgeMetric(
            String sourceService,
            String targetService,
            long callCount,
            long errorCount,
            double errorRatePercent,
            double avgLatencyMs,
            double p95LatencyMs
    ) {
    }

    public record ServiceMapResponse(
            List<ServiceNodeMetric> nodes,
            List<ServiceEdgeMetric> edges
    ) {
    }

    public record KafkaTopicMessageMetric(
            String topic,
            long producedCount,
            long consumedCount,
            long failedCount,
            long retryCount,
            long duplicateCount,
            double avgProcessingMs
    ) {
    }

    public record KafkaPartitionLag(
            String topic,
            int partition,
            String consumerGroup,
            long currentOffset,
            long endOffset,
            long lag,
            Instant recordedAt
    ) {
    }

    public record KafkaOverviewResponse(
            List<KafkaTopicMessageMetric> messageInstrumentation,
            List<KafkaPartitionLag> brokerConsumerLag
    ) {
    }

    public record KafkaTopicPartitionMetric(
            String topic,
            int partition,
            long producedCount,
            long consumedCount,
            long failedCount,
            long retryCount,
            double avgProcessingMs,
            String consumerGroup,
            Long currentOffset,
            Long endOffset,
            Long lag,
            Instant lagRecordedAt
    ) {
    }

    public record KafkaTopicPartitionsResponse(
            String topic,
            List<KafkaTopicPartitionMetric> partitions
    ) {
    }

    public record ErrorGroupSummary(
            String fingerprint,
            String serviceName,
            String exceptionClass,
            String sampleMessage,
            long occurrenceCount,
            Instant firstSeen,
            Instant lastSeen,
            String latestTraceId
    ) {
    }

    public record ErrorGroupDetail(
            ErrorGroupSummary summary,
            String sampleStackTrace,
            List<String> affectedTraceIds
    ) {
    }

    public record TimeSeriesPoint(
            String bucket,
            long requestCount,
            long errorCount,
            double avgLatencyMs,
            double p95LatencyMs,
            double p99LatencyMs
    ) {
    }

    public record PerformanceSummaryResponse(
            long totalRequests,
            double errorRatePercent,
            double avgLatencyMs,
            double p50LatencyMs,
            double p95LatencyMs,
            double p99LatencyMs,
            List<TimeSeriesPoint> timeSeries,
            List<ServiceNodeMetric> slowestServices,
            List<TransactionSummary> slowestTransactions
    ) {
    }

    public record QaSpanDiff(
            String serviceName,
            String operationName,
            String baselineStatus,
            String targetStatus,
            long baselineDurationMicros,
            long targetDurationMicros,
            long deltaDurationMicros,
            String targetErrorMessage,
            String diffType
    ) {
    }

    public record QaTraceComparison(
            String baselineTraceId,
            String targetTraceId,
            String baselineStatus,
            String targetStatus,
            long baselineTotalMicros,
            long targetTotalMicros,
            List<QaSpanDiff> diffs
    ) {
    }
}
