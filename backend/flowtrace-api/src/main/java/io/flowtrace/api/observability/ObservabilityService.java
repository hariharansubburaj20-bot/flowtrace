package io.flowtrace.api.observability;

import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.observability.ObservabilityDtos.*;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.common.security.TenantContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ObservabilityService {

    private final ProjectRepository projectRepository;
    private final ClickHouseAnalyticsRepository chRepo;
    private final TransactionTemplate readOnlyTx;

    @Autowired
    public ObservabilityService(
            ProjectRepository projectRepository,
            ClickHouseAnalyticsRepository chRepo,
            PlatformTransactionManager transactionManager) {
        this.projectRepository = projectRepository;
        this.chRepo = chRepo;
        if (transactionManager != null) {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setReadOnly(true);
            this.readOnlyTx = tx;
        } else {
            this.readOnlyTx = null;
        }
    }

    public ObservabilityService(ProjectRepository projectRepository, ClickHouseAnalyticsRepository chRepo) {
        this(projectRepository, chRepo, null);
    }

    public List<TransactionSummary> searchTransactions(
            UUID projectId, String transactionId, String traceId, String correlationId,
            String serviceName, String status, Instant from, Instant to, int page, int size) {
        UUID orgId = requireProjectAccess(projectId);
        int boundedSize = Math.min(Math.max(size, 1), 100);
        int offset = Math.max(page, 0) * boundedSize;
        return chRepo.searchTransactions(orgId, projectId, transactionId, traceId, correlationId,
                serviceName, status, from, to, boundedSize, offset);
    }

    public TransactionTraceDetail getTransactionTrace(UUID projectId, String traceId) {
        UUID orgId = requireProjectAccess(projectId);
        List<SpanDetail> rawSpans = chRepo.findSpansByTraceId(orgId, projectId, traceId);
        if (rawSpans.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRACE_NOT_FOUND", "Trace not found");
        }
        return assembleTrace(traceId, rawSpans);
    }

    public TransactionTraceDetail assembleTrace(String traceId, List<SpanDetail> rawSpans) {
        // Deduplicate by spanId keeping latest/most complete span, then sort chronologically
        Map<String, SpanDetail> uniqueBySpanId = new LinkedHashMap<>();
        for (SpanDetail s : rawSpans) {
            uniqueBySpanId.putIfAbsent(s.spanId(), s);
        }
        List<SpanDetail> sorted = uniqueBySpanId.values().stream()
                .sorted(Comparator.comparing(SpanDetail::startTime))
                .toList();

        Instant traceStart = sorted.getFirst().startTime();
        Instant traceEnd = sorted.stream()
                .map(SpanDetail::endTime)
                .max(Comparator.naturalOrder())
                .orElse(traceStart);
        long totalMicros = Math.max(0L, Duration.between(traceStart, traceEnd).toNanos() / 1_000L);

        Map<String, SpanDetail> spanLookup = sorted.stream()
                .collect(Collectors.toMap(SpanDetail::spanId, Function.identity(), (a, b) -> a));

        List<SpanDetail> enrichedSpans = new ArrayList<>(sorted.size());
        List<GraphNode> nodes = new ArrayList<>(sorted.size());
        List<GraphEdge> edges = new ArrayList<>();

        String transactionId = null;
        String correlationId = null;
        boolean hasError = false;

        for (SpanDetail s : sorted) {
            if (transactionId == null && s.transactionId() != null) transactionId = s.transactionId();
            if (correlationId == null && s.correlationId() != null) correlationId = s.correlationId();
            if ("ERROR".equalsIgnoreCase(s.status())) hasError = true;

            int depth = computeDepth(s, spanLookup);
            long offsetMicros = Math.max(0L, Duration.between(traceStart, s.startTime()).toNanos() / 1_000L);

            enrichedSpans.add(new SpanDetail(
                    s.eventId(), s.traceId(), s.spanId(), s.parentSpanId(), s.transactionId(), s.correlationId(),
                    s.serviceName(), s.operationName(), s.spanKind(), s.eventType(), s.status(),
                    s.startTime(), s.endTime(), s.durationMicros(), offsetMicros, depth,
                    s.kafkaTopic(), s.kafkaPartition(), s.kafkaOffset(), s.kafkaConsumerGroup(), s.kafkaRetryCount(),
                    s.errorClass(), s.errorMessage(), s.errorStackTrace(), s.errorFingerprint(), s.attributes()
            ));

            nodes.add(new GraphNode(
                    s.spanId(),
                    s.serviceName() + " · " + s.operationName(),
                    s.eventType(),
                    s.status(),
                    s.durationMicros()
            ));

            if (s.parentSpanId() != null && spanLookup.containsKey(s.parentSpanId())) {
                String edgeLabel = s.kafkaTopic() != null ? "Kafka: " + s.kafkaTopic() : s.eventType();
                edges.add(new GraphEdge(
                        s.parentSpanId() + "->" + s.spanId(),
                        s.parentSpanId(),
                        s.spanId(),
                        edgeLabel,
                        "ERROR".equalsIgnoreCase(s.status())
                ));
            }
        }

        return new TransactionTraceDetail(
                traceId, transactionId, correlationId, hasError ? "ERROR" : "OK",
                traceStart, totalMicros, enrichedSpans, nodes, edges
        );
    }

    public ServiceMapResponse getServiceMap(UUID projectId, Instant from, Instant to) {
        UUID orgId = requireProjectAccess(projectId);
        return new ServiceMapResponse(
                chRepo.getServiceMetrics(orgId, projectId, from, to),
                chRepo.getServiceEdges(orgId, projectId, from, to)
        );
    }

    public KafkaOverviewResponse getKafkaOverview(UUID projectId, String topic, Instant from, Instant to) {
        UUID orgId = requireProjectAccess(projectId);
        return new KafkaOverviewResponse(
                chRepo.getKafkaMessageMetrics(orgId, projectId, from, to),
                chRepo.getKafkaBrokerLag(orgId, projectId, topic)
        );
    }

    public KafkaTopicPartitionsResponse getKafkaTopicPartitions(UUID projectId, String topic, Instant from, Instant to) {
        UUID orgId = requireProjectAccess(projectId);
        return new KafkaTopicPartitionsResponse(
                topic,
                chRepo.getKafkaTopicPartitions(orgId, projectId, topic, from, to)
        );
    }

    public List<ErrorGroupSummary> getErrorGroups(UUID projectId, Instant from, Instant to) {
        UUID orgId = requireProjectAccess(projectId);
        return chRepo.getErrorGroups(orgId, projectId, from, to);
    }

    public ErrorGroupDetail getErrorGroupDetail(UUID projectId, String fingerprint, Instant from, Instant to) {
        UUID orgId = requireProjectAccess(projectId);
        return chRepo.getErrorGroupDetail(orgId, projectId, fingerprint, from, to)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ERROR_GROUP_NOT_FOUND", "Error group not found"));
    }

    public PerformanceSummaryResponse getPerformanceSummary(UUID projectId, Instant from, Instant to) {
        UUID orgId = requireProjectAccess(projectId);
        List<ServiceNodeMetric> services = chRepo.getServiceMetrics(orgId, projectId, from, to);
        List<TimeSeriesPoint> series = chRepo.getPerformanceTimeSeries(orgId, projectId, from, to);
        List<TransactionSummary> slowestTxns = chRepo.searchTransactions(
                orgId, projectId, null, null, null, null, null, from, to, 10, 0
        ).stream().sorted(Comparator.comparingLong(TransactionSummary::totalDurationMicros).reversed()).toList();

        long totalReqs = services.stream().mapToLong(ServiceNodeMetric::requestCount).sum();
        long totalErrs = services.stream().mapToLong(ServiceNodeMetric::errorCount).sum();
        double errPct = totalReqs > 0 ? (totalErrs * 100.0) / totalReqs : 0.0;
        double avgMs = services.stream().mapToDouble(ServiceNodeMetric::avgLatencyMs).average().orElse(0.0);
        double p95Ms = services.stream().mapToDouble(ServiceNodeMetric::p95LatencyMs).max().orElse(0.0);
        double p99Ms = services.stream().mapToDouble(ServiceNodeMetric::p99LatencyMs).max().orElse(0.0);

        return new PerformanceSummaryResponse(
                totalReqs, errPct, avgMs, avgMs * 0.85, p95Ms, p99Ms, series, services, slowestTxns
        );
    }

    public QaTraceComparison compareTraces(UUID projectId, String baselineTraceId, String targetTraceId) {
        TransactionTraceDetail baseline = getTransactionTrace(projectId, baselineTraceId);
        TransactionTraceDetail target = getTransactionTrace(projectId, targetTraceId);
        return buildQaComparison(baseline, target);
    }

    public QaTraceComparison buildQaComparison(TransactionTraceDetail baseline, TransactionTraceDetail target) {
        Map<String, SpanDetail> baseMap = baseline.spans().stream()
                .collect(Collectors.toMap(s -> s.serviceName() + "::" + s.operationName(), Function.identity(), (a, b) -> a));
        Map<String, SpanDetail> targetMap = target.spans().stream()
                .collect(Collectors.toMap(s -> s.serviceName() + "::" + s.operationName(), Function.identity(), (a, b) -> a));

        Set<String> allKeys = new LinkedHashSet<>();
        allKeys.addAll(baseMap.keySet());
        allKeys.addAll(targetMap.keySet());

        List<QaSpanDiff> diffs = new ArrayList<>();
        for (String key : allKeys) {
            SpanDetail b = baseMap.get(key);
            SpanDetail t = targetMap.get(key);
            if (b != null && t != null) {
                String diffType = !Objects.equals(b.status(), t.status())
                        ? "STATUS_CHANGED"
                        : (t.durationMicros() > b.durationMicros() * 1.5 ? "SLOWER" : "MATCHED");
                diffs.add(new QaSpanDiff(
                        b.serviceName(), b.operationName(), b.status(), t.status(),
                        b.durationMicros(), t.durationMicros(), t.durationMicros() - b.durationMicros(),
                        t.errorMessage(), diffType
                ));
            } else if (b != null) {
                diffs.add(new QaSpanDiff(
                        b.serviceName(), b.operationName(), b.status(), "MISSING",
                        b.durationMicros(), 0L, -b.durationMicros(), null, "MISSING_IN_TARGET"
                ));
            } else if (t != null) {
                diffs.add(new QaSpanDiff(
                        t.serviceName(), t.operationName(), "MISSING", t.status(),
                        0L, t.durationMicros(), t.durationMicros(), t.errorMessage(), "EXTRA_IN_TARGET"
                ));
            }
        }

        return new QaTraceComparison(
                baseline.traceId(), target.traceId(),
                baseline.status(), target.status(),
                baseline.totalDurationMicros(), target.totalDurationMicros(),
                diffs
        );
    }

    public String exportTraceAsCsv(TransactionTraceDetail trace) {
        StringBuilder sb = new StringBuilder();
        sb.append("traceId,spanId,parentSpanId,serviceName,operationName,eventType,status,startTime,durationMicros,kafkaTopic,errorClass,errorMessage\n");
        for (SpanDetail s : trace.spans()) {
            sb.append(csv(s.traceId())).append(',')
              .append(csv(s.spanId())).append(',')
              .append(csv(s.parentSpanId())).append(',')
              .append(csv(s.serviceName())).append(',')
              .append(csv(s.operationName())).append(',')
              .append(csv(s.eventType())).append(',')
              .append(csv(s.status())).append(',')
              .append(csv(s.startTime().toString())).append(',')
              .append(s.durationMicros()).append(',')
              .append(csv(s.kafkaTopic())).append(',')
              .append(csv(s.errorClass())).append(',')
              .append(csv(s.errorMessage())).append('\n');
        }
        return sb.toString();
    }

    private static String csv(String val) {
        if (val == null) return "";
        String escaped = val.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private static int computeDepth(SpanDetail span, Map<String, SpanDetail> lookup) {
        int depth = 0;
        Set<String> visited = new HashSet<>();
        String currentParent = span.parentSpanId();
        while (currentParent != null && lookup.containsKey(currentParent) && visited.add(currentParent) && depth < 32) {
            depth++;
            currentParent = lookup.get(currentParent).parentSpanId();
        }
        return depth;
    }

    private UUID requireProjectAccess(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        boolean exists = readOnlyTx != null
                ? Boolean.TRUE.equals(readOnlyTx.execute(status -> projectRepository.findByIdAndOrganizationId(projectId, orgId).isPresent()))
                : projectRepository.findByIdAndOrganizationId(projectId, orgId).isPresent();
        if (!exists) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found");
        }
        return orgId;
    }
}
