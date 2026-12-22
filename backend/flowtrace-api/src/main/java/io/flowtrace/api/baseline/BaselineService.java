package io.flowtrace.api.baseline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.baseline.BaselineDtos.*;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.SpanDetail;
import io.flowtrace.api.observability.ObservabilityDtos.TransactionSummary;
import io.flowtrace.api.observability.ObservabilityDtos.TransactionTraceDetail;
import io.flowtrace.api.observability.ObservabilityService;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.security.ApiKeyOrJwtAuthHelper.AuthScope;
import io.flowtrace.api.security.RlsContextHelper;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

@Service
public class BaselineService {

    private static final TypeReference<List<QaAssertionRule>> ASSERTION_LIST_TYPE = new TypeReference<>() {};

    private final GoldenBaselineRepository baselineRepository;
    private final ProjectRepository projectRepository;
    private final ClickHouseAnalyticsRepository chRepo;
    private final ObservabilityService observabilityService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final RlsContextHelper rlsContextHelper;

    @Autowired
    public BaselineService(
            GoldenBaselineRepository baselineRepository,
            ProjectRepository projectRepository,
            ClickHouseAnalyticsRepository chRepo,
            ObservabilityService observabilityService,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            RlsContextHelper rlsContextHelper) {
        this.baselineRepository = baselineRepository;
        this.projectRepository = projectRepository;
        this.chRepo = chRepo;
        this.observabilityService = observabilityService;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.rlsContextHelper = rlsContextHelper;
    }

    public BaselineService(
            GoldenBaselineRepository baselineRepository,
            ProjectRepository projectRepository,
            ClickHouseAnalyticsRepository chRepo,
            ObservabilityService observabilityService,
            AuditLogService auditLogService,
            ObjectMapper objectMapper) {
        this(baselineRepository, projectRepository, chRepo, observabilityService,
                auditLogService, objectMapper, null);
    }

    @Transactional(readOnly = true)
    public List<GoldenBaselineResponse> listBaselines(UUID projectId) {
        UUID orgId = requireProjectAccess(projectId);
        return baselineRepository.findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(orgId, projectId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public GoldenBaselineResponse createBaseline(UUID projectId, CreateBaselineRequest request) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions to create baselines");
        }
        UUID orgId = requireProjectAccess(projectId);
        String trimmedName = request.name().trim();
        if (baselineRepository.existsByProjectIdAndName(projectId, trimmedName)) {
            throw new ApiException(HttpStatus.CONFLICT, "BASELINE_EXISTS", "A baseline with this name already exists");
        }

        List<QaAssertionRule> assertions = request.assertions() != null ? request.assertions() : List.of();
        validateAssertions(assertions);

        String assertionsJson = serializeAssertions(assertions);
        GoldenBaseline saved = baselineRepository.save(new GoldenBaseline(
                UUID.randomUUID(),
                orgId,
                projectId,
                trimmedName,
                request.serviceName().trim(),
                request.operationName().trim(),
                request.baselineTraceId().trim(),
                request.maxDurationMicros(),
                request.p95ThresholdMs(),
                assertionsJson,
                principal.userId()
        ));

        auditLogService.record(orgId, principal.userId(), "GOLDEN_BASELINE_CREATED", "GOLDEN_BASELINE",
                saved.getId().toString(), null);
        return toResponse(saved);
    }

    @Transactional
    public void deleteBaseline(UUID projectId, UUID baselineId) {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions to delete baselines");
        }
        UUID orgId = requireProjectAccess(projectId);
        GoldenBaseline baseline = baselineRepository.findByIdAndOrganizationIdAndProjectId(baselineId, orgId, projectId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BASELINE_NOT_FOUND", "Golden baseline not found"));
        baselineRepository.delete(baseline);
        auditLogService.record(orgId, principal.userId(), "GOLDEN_BASELINE_DELETED", "GOLDEN_BASELINE",
                baselineId.toString(), null);
    }

    @Transactional(readOnly = true)
    public RegressionGateResult runRegressionGate(AuthScope scope, RegressionGateRequest request) {
        if (rlsContextHelper != null) {
            rlsContextHelper.applyOrgContext(scope.organizationId());
        }
        GoldenBaseline baseline = resolveBaseline(scope, request);
        String targetTraceId = resolveTargetTraceId(scope, baseline, request);

        List<SpanDetail> targetSpans = chRepo.findSpansByTraceId(scope.organizationId(), scope.projectId(), targetTraceId);
        if (targetSpans.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRACE_NOT_FOUND", "Target trace not found: " + targetTraceId);
        }

        TransactionTraceDetail targetTrace = observabilityService.assembleTrace(targetTraceId, targetSpans);
        return evaluateTraceAgainstBaseline(baseline, targetTrace);
    }

    public RegressionGateResult evaluateTraceAgainstBaseline(GoldenBaseline baseline, TransactionTraceDetail targetTrace) {
        List<String> violations = new ArrayList<>();

        if ("ERROR".equalsIgnoreCase(targetTrace.status())) {
            violations.add("Target trace status is ERROR");
        }

        if (baseline.getMaxDurationMicros() != null
                && targetTrace.totalDurationMicros() > baseline.getMaxDurationMicros()) {
            violations.add("Trace duration %d us exceeded baseline maxDurationMicros (%d us)"
                    .formatted(targetTrace.totalDurationMicros(), baseline.getMaxDurationMicros()));
        }

        double targetMs = targetTrace.totalDurationMicros() / 1000.0;
        if (baseline.getP95ThresholdMs() != null && targetMs > baseline.getP95ThresholdMs()) {
            violations.add(String.format(Locale.ROOT,
                    "Trace duration %.2f ms exceeded baseline p95ThresholdMs (%.2f ms)",
                    targetMs, baseline.getP95ThresholdMs()));
        }

        List<QaAssertionRule> rules = deserializeAssertions(baseline.getAssertionsJson());
        List<AssertionEvaluationResult> assertionResults = new ArrayList<>(rules.size());

        for (QaAssertionRule rule : rules) {
            AssertionEvaluationResult result = evaluateAssertion(rule, targetTrace);
            assertionResults.add(result);
            if (!result.passed()) {
                violations.add(result.message());
            }
        }

        return new RegressionGateResult(
                violations.isEmpty(),
                baseline.getId(),
                targetTrace.traceId(),
                violations,
                assertionResults
        );
    }

    private AssertionEvaluationResult evaluateAssertion(QaAssertionRule rule, TransactionTraceDetail trace) {
        if (rule == null || rule.type() == null) {
            return new AssertionEvaluationResult(rule, false, "Invalid assertion rule: missing type");
        }

        if (SensitiveAttributeGuard.isUnsafeSensitiveRule(rule)) {
            return new AssertionEvaluationResult(
                    rule,
                    false,
                    "Refused unsafe assertion on sensitive attribute '%s': only ATTR_EXISTS or '[MASKED]' placeholder assertions are permitted"
                            .formatted(rule.attributeKey())
            );
        }

        List<SpanDetail> matchingSpans = filterMatchingSpans(trace.spans(), rule);

        return switch (rule.type()) {
            case SPAN_EXISTS -> {
                if (matchingSpans.isEmpty()) {
                    yield new AssertionEvaluationResult(rule, false,
                            "Expected span not found for service='%s', operation='%s'"
                                    .formatted(rule.serviceName(), rule.operationName()));
                }
                yield new AssertionEvaluationResult(rule, true,
                        "Matched %d span(s)".formatted(matchingSpans.size()));
            }
            case STATUS_EQUALS -> {
                String expected = rule.expected() != null ? rule.expected().trim() : "OK";
                if (rule.serviceName() == null && rule.operationName() == null) {
                    boolean ok = expected.equalsIgnoreCase(trace.status());
                    yield new AssertionEvaluationResult(rule, ok,
                            ok ? "Trace status matched " + expected
                                    : "Expected trace status '%s' but was '%s'".formatted(expected, trace.status()));
                }
                if (matchingSpans.isEmpty()) {
                    yield new AssertionEvaluationResult(rule, false, "No matching spans found for STATUS_EQUALS");
                }
                List<SpanDetail> mismatched = matchingSpans.stream()
                        .filter(s -> !expected.equalsIgnoreCase(s.status()))
                        .toList();
                if (!mismatched.isEmpty()) {
                    yield new AssertionEvaluationResult(rule, false,
                            "Expected span status '%s' but found '%s' on %s"
                                    .formatted(expected, mismatched.getFirst().status(), mismatched.getFirst().operationName()));
                }
                yield new AssertionEvaluationResult(rule, true, "All matching spans have status " + expected);
            }
            case MAX_DURATION_MS -> {
                Double limitMs = rule.maxDurationMs();
                if (limitMs == null && rule.expected() != null) {
                    try {
                        limitMs = Double.parseDouble(rule.expected().trim());
                    } catch (NumberFormatException ignored) {
                        limitMs = null;
                    }
                }
                if (limitMs == null) {
                    yield new AssertionEvaluationResult(rule, false, "MAX_DURATION_MS rule missing maxDurationMs");
                }
                if (rule.serviceName() == null && rule.operationName() == null) {
                    double actualMs = trace.totalDurationMicros() / 1000.0;
                    boolean ok = actualMs <= limitMs;
                    yield new AssertionEvaluationResult(rule, ok,
                            ok ? String.format(Locale.ROOT, "Trace duration %.2f ms <= %.2f ms", actualMs, limitMs)
                                    : String.format(Locale.ROOT, "Trace duration %.2f ms exceeded %.2f ms", actualMs, limitMs));
                }
                if (matchingSpans.isEmpty()) {
                    yield new AssertionEvaluationResult(rule, false, "No matching spans found for MAX_DURATION_MS");
                }
                double maxActualMs = matchingSpans.stream()
                        .mapToDouble(s -> s.durationMicros() / 1000.0)
                        .max()
                        .orElse(0.0);
                boolean ok = maxActualMs <= limitMs;
                yield new AssertionEvaluationResult(rule, ok,
                        ok ? String.format(Locale.ROOT, "Span max duration %.2f ms <= %.2f ms", maxActualMs, limitMs)
                                : String.format(Locale.ROOT, "Span duration %.2f ms exceeded %.2f ms", maxActualMs, limitMs));
            }
            case ATTR_EXISTS -> {
                if (rule.attributeKey() == null || rule.attributeKey().isBlank()) {
                    yield new AssertionEvaluationResult(rule, false, "ATTR_EXISTS missing attributeKey");
                }
                if (matchingSpans.isEmpty()) {
                    yield new AssertionEvaluationResult(rule, false, "No matching spans found for ATTR_EXISTS");
                }
                String key = rule.attributeKey().trim();
                boolean found = matchingSpans.stream()
                        .anyMatch(s -> {
                            Map<String, String> masked = SensitiveAttributeGuard.maskAttributes(s.attributes());
                            return masked.containsKey(key) && masked.get(key) != null;
                        });
                yield new AssertionEvaluationResult(rule, found,
                        found ? "Attribute '%s' exists".formatted(key)
                                : "Attribute '%s' missing on matching spans".formatted(key));
            }
            case ATTR_EQUALS -> {
                if (rule.attributeKey() == null || rule.attributeKey().isBlank()) {
                    yield new AssertionEvaluationResult(rule, false, "ATTR_EQUALS missing attributeKey");
                }
                if (matchingSpans.isEmpty()) {
                    yield new AssertionEvaluationResult(rule, false, "No matching spans found for ATTR_EQUALS");
                }
                String key = rule.attributeKey().trim();
                String expected = rule.expected() != null ? rule.expected() : "";
                boolean matched = matchingSpans.stream()
                        .anyMatch(s -> {
                            Map<String, String> masked = SensitiveAttributeGuard.maskAttributes(s.attributes());
                            return masked.containsKey(key) && Objects.equals(masked.get(key), expected);
                        });
                yield new AssertionEvaluationResult(rule, matched,
                        matched ? "Attribute '%s' matched expected value".formatted(key)
                                : "Attribute '%s' did not match expected value".formatted(key));
            }
            case ATTR_REGEX -> {
                if (rule.attributeKey() == null || rule.attributeKey().isBlank() || rule.expected() == null) {
                    yield new AssertionEvaluationResult(rule, false, "ATTR_REGEX missing attributeKey or expected pattern");
                }
                if (matchingSpans.isEmpty()) {
                    yield new AssertionEvaluationResult(rule, false, "No matching spans found for ATTR_REGEX");
                }
                Pattern pattern;
                try {
                    pattern = Pattern.compile(rule.expected());
                } catch (PatternSyntaxException ex) {
                    yield new AssertionEvaluationResult(rule, false, "Invalid regex pattern: " + ex.getDescription());
                }
                String key = rule.attributeKey().trim();
                boolean matched = matchingSpans.stream()
                        .anyMatch(s -> {
                            Map<String, String> masked = SensitiveAttributeGuard.maskAttributes(s.attributes());
                            String val = masked.get(key);
                            return val != null && pattern.matcher(val).find();
                        });
                yield new AssertionEvaluationResult(rule, matched,
                        matched ? "Attribute '%s' matched regex".formatted(key)
                                : "Attribute '%s' did not match regex".formatted(key));
            }
        };
    }

    private static List<SpanDetail> filterMatchingSpans(List<SpanDetail> spans, QaAssertionRule rule) {
        return spans.stream()
                .filter(s -> rule.serviceName() == null || rule.serviceName().isBlank()
                        || rule.serviceName().equalsIgnoreCase(s.serviceName()))
                .filter(s -> rule.operationName() == null || rule.operationName().isBlank()
                        || rule.operationName().equalsIgnoreCase(s.operationName()))
                .toList();
    }

    private GoldenBaseline resolveBaseline(AuthScope scope, RegressionGateRequest request) {
        if (request.baselineId() != null) {
            return baselineRepository.findByIdAndOrganizationIdAndProjectId(
                            request.baselineId(), scope.organizationId(), scope.projectId())
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BASELINE_NOT_FOUND", "Golden baseline not found"));
        }
        if (request.serviceName() != null && !request.serviceName().isBlank()
                && request.operationName() != null && !request.operationName().isBlank()) {
            return baselineRepository
                    .findFirstByOrganizationIdAndProjectIdAndServiceNameAndOperationNameOrderByCreatedAtDesc(
                            scope.organizationId(), scope.projectId(),
                            request.serviceName().trim(), request.operationName().trim())
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BASELINE_NOT_FOUND",
                            "Golden baseline not found for service/operation"));
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "BASELINE_REQUIRED",
                "Either baselineId or serviceName + operationName is required");
    }

    private String resolveTargetTraceId(AuthScope scope, GoldenBaseline baseline, RegressionGateRequest request) {
        if (request.targetTraceId() != null && !request.targetTraceId().isBlank()) {
            return request.targetTraceId().trim();
        }
        String svc = (request.serviceName() != null && !request.serviceName().isBlank())
                ? request.serviceName().trim() : baseline.getServiceName();
        String op = (request.operationName() != null && !request.operationName().isBlank())
                ? request.operationName().trim() : baseline.getOperationName();

        Instant now = Instant.now();
        List<TransactionSummary> candidates = chRepo.searchTransactions(
                scope.organizationId(), scope.projectId(),
                null, null, null, svc, null,
                now.minus(7, ChronoUnit.DAYS), now, 25, 0);

        if (candidates.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRACE_NOT_FOUND",
                    "No recent traces found for service " + svc);
        }

        return candidates.stream()
                .filter(t -> op.equalsIgnoreCase(t.rootOperation()))
                .findFirst()
                .orElse(candidates.getFirst())
                .traceId();
    }

    private void validateAssertions(List<QaAssertionRule> assertions) {
        for (QaAssertionRule rule : assertions) {
            if (rule == null || rule.type() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ASSERTION", "Assertion rule type is required");
            }
            if (SensitiveAttributeGuard.isUnsafeSensitiveRule(rule)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "UNSAFE_ASSERTION",
                        "Assertions on sensitive key '%s' cannot match raw secret literals; use ATTR_EXISTS or '[MASKED]' placeholder"
                                .formatted(rule.attributeKey()));
            }
            if (rule.type() == AssertionType.ATTR_REGEX && rule.expected() != null) {
                try {
                    Pattern.compile(rule.expected());
                } catch (PatternSyntaxException ex) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REGEX",
                            "Invalid regex in assertion: " + ex.getDescription());
                }
            }
        }
    }

    private String serializeAssertions(List<QaAssertionRule> assertions) {
        try {
            return objectMapper.writeValueAsString(assertions != null ? assertions : List.of());
        } catch (JsonProcessingException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ASSERTIONS", "Unable to serialize assertions");
        }
    }

    private List<QaAssertionRule> deserializeAssertions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, ASSERTION_LIST_TYPE);
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    private GoldenBaselineResponse toResponse(GoldenBaseline entity) {
        return new GoldenBaselineResponse(
                entity.getId(),
                entity.getProjectId(),
                entity.getName(),
                entity.getServiceName(),
                entity.getOperationName(),
                entity.getBaselineTraceId(),
                entity.getMaxDurationMicros(),
                entity.getP95ThresholdMs(),
                deserializeAssertions(entity.getAssertionsJson()),
                entity.getCreatedAt()
        );
    }

    private UUID requireProjectAccess(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
        return orgId;
    }
}
