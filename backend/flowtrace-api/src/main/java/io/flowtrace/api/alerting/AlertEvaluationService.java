package io.flowtrace.api.alerting;

import io.flowtrace.api.alerting.AlertDtos.*;
import io.flowtrace.api.crypto.SecretsEncryptionService;
import io.flowtrace.api.domain.Organization;
import io.flowtrace.api.exception.ApiException;
import io.flowtrace.api.observability.ClickHouseAnalyticsRepository;
import io.flowtrace.api.observability.ObservabilityDtos.ErrorGroupSummary;
import io.flowtrace.api.observability.ObservabilityDtos.KafkaPartitionLag;
import io.flowtrace.api.observability.ObservabilityDtos.ServiceNodeMetric;
import io.flowtrace.api.repository.OrganizationRepository;
import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.security.OutboundUrlValidator;
import io.flowtrace.api.security.RlsContextHelper;
import io.flowtrace.api.service.AuditLogService;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class AlertEvaluationService {

    private static final Logger log = LoggerFactory.getLogger(AlertEvaluationService.class);

    private final AlertRuleRepository ruleRepository;
    private final AlertDeliveryRepository deliveryRepository;
    private final ProjectRepository projectRepository;
    private final OrganizationRepository organizationRepository;
    private final ClickHouseAnalyticsRepository chRepo;
    private final SecretsEncryptionService encryptionService;
    private final AlertWebhookDispatcher webhookDispatcher;
    private final AuditLogService auditLogService;
    private final OutboundUrlValidator outboundUrlValidator;
    private final RlsContextHelper rlsContextHelper;
    private final TransactionTemplate readTransactionTemplate;
    private final TransactionTemplate writeTransactionTemplate;

    @Autowired
    public AlertEvaluationService(
            AlertRuleRepository ruleRepository,
            AlertDeliveryRepository deliveryRepository,
            ProjectRepository projectRepository,
            OrganizationRepository organizationRepository,
            ClickHouseAnalyticsRepository chRepo,
            SecretsEncryptionService encryptionService,
            AlertWebhookDispatcher webhookDispatcher,
            AuditLogService auditLogService,
            OutboundUrlValidator outboundUrlValidator,
            RlsContextHelper rlsContextHelper,
            PlatformTransactionManager transactionManager) {
        this.ruleRepository = ruleRepository;
        this.deliveryRepository = deliveryRepository;
        this.projectRepository = projectRepository;
        this.organizationRepository = organizationRepository;
        this.chRepo = chRepo;
        this.encryptionService = encryptionService;
        this.webhookDispatcher = webhookDispatcher;
        this.auditLogService = auditLogService;
        this.outboundUrlValidator = outboundUrlValidator;
        this.rlsContextHelper = rlsContextHelper;
        TransactionTemplate readTx = new TransactionTemplate(transactionManager);
        readTx.setReadOnly(true);
        this.readTransactionTemplate = readTx;
        this.writeTransactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public List<AlertRuleResponse> listRules(UUID projectId) {
        UUID orgId = requireProjectAccess(projectId);
        return ruleRepository.findByOrganizationIdAndProjectIdOrderByCreatedAtDesc(orgId, projectId)
                .stream()
                .map(AlertEvaluationService::toRuleResponse)
                .toList();
    }

    @Transactional
    public AlertRuleResponse createRule(UUID projectId, CreateAlertRuleRequest request) {
        TenantPrincipal principal = requireEngineerOrHigher();
        UUID orgId = requireProjectAccess(projectId);
        String webhookUrl = validateWebhookUrl(request.webhookUrl());

        String encryptedSecret = (request.webhookSecret() != null && !request.webhookSecret().isBlank())
                ? encryptionService.encrypt(request.webhookSecret().trim())
                : null;

        int windowMinutes = request.windowMinutes() != null ? request.windowMinutes() : 5;
        String format = request.webhookFormat() != null ? request.webhookFormat().name() : WebhookFormat.GENERIC.name();
        boolean enabled = request.enabled() == null || request.enabled();

        AlertRule saved = ruleRepository.save(new AlertRule(
                UUID.randomUUID(),
                orgId,
                projectId,
                request.name().trim(),
                request.metricType().name(),
                request.thresholdValue(),
                windowMinutes,
                webhookUrl,
                encryptedSecret,
                format,
                enabled
        ));

        auditLogService.record(orgId, principal.userId(), "ALERT_RULE_CREATED", "ALERT_RULE",
                saved.getId().toString(), null);
        return toRuleResponse(saved);
    }

    @Transactional
    public AlertRuleResponse updateRule(UUID projectId, UUID ruleId, UpdateAlertRuleRequest request) {
        TenantPrincipal principal = requireEngineerOrHigher();
        UUID orgId = requireProjectAccess(projectId);

        AlertRule rule = ruleRepository.findByIdAndOrganizationIdAndProjectId(ruleId, orgId, projectId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ALERT_RULE_NOT_FOUND", "Alert rule not found"));

        String webhookUrl = request.webhookUrl() != null ? validateWebhookUrl(request.webhookUrl()) : null;
        String encryptedSecret = (request.webhookSecret() != null && !request.webhookSecret().isBlank())
                ? encryptionService.encrypt(request.webhookSecret().trim())
                : null;

        rule.update(
                request.name() != null ? request.name().trim() : null,
                request.metricType() != null ? request.metricType().name() : null,
                request.thresholdValue(),
                request.windowMinutes(),
                webhookUrl,
                encryptedSecret,
                request.webhookFormat() != null ? request.webhookFormat().name() : null,
                request.enabled()
        );

        AlertRule saved = ruleRepository.save(rule);
        auditLogService.record(orgId, principal.userId(), "ALERT_RULE_UPDATED", "ALERT_RULE",
                saved.getId().toString(), null);
        return toRuleResponse(saved);
    }

    @Transactional
    public void deleteRule(UUID projectId, UUID ruleId) {
        TenantPrincipal principal = requireEngineerOrHigher();
        UUID orgId = requireProjectAccess(projectId);
        AlertRule rule = ruleRepository.findByIdAndOrganizationIdAndProjectId(ruleId, orgId, projectId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        ruleRepository.delete(rule);
        auditLogService.record(orgId, principal.userId(), "ALERT_RULE_DELETED", "ALERT_RULE",
                ruleId.toString(), null);
    }

    @Transactional(readOnly = true)
    public List<AlertDeliveryResponse> listDeliveries(UUID projectId) {
        UUID orgId = requireProjectAccess(projectId);
        return deliveryRepository.findTop100ByOrganizationIdAndProjectIdOrderByDeliveredAtDesc(orgId, projectId)
                .stream()
                .map(AlertEvaluationService::toDeliveryResponse)
                .toList();
    }

    public AlertDeliveryResponse sendTestAlert(UUID projectId, UUID ruleId) {
        TenantPrincipal principal = requireEngineerOrHigher();
        AlertRule rule = readTransactionTemplate.execute(status -> {
            UUID orgId = requireProjectAccess(projectId);
            return ruleRepository.findByIdAndOrganizationIdAndProjectId(ruleId, orgId, projectId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ALERT_RULE_NOT_FOUND", "Alert rule not found"));
        });

        AlertDelivery delivery = webhookDispatcher.dispatch(
                rule,
                rule.getThresholdValue(),
                "Manual test alert triggered for rule '%s'".formatted(rule.getName())
        );
        writeTransactionTemplate.executeWithoutResult(status ->
                auditLogService.record(rule.getOrganizationId(), principal.userId(), "ALERT_RULE_TESTED", "ALERT_RULE",
                        ruleId.toString(), null));
        return toDeliveryResponse(delivery);
    }

    public List<AlertDeliveryResponse> evaluateAllEnabledRules() {
        List<Organization> orgs = readTransactionTemplate.execute(status -> organizationRepository.findAll());
        if (orgs == null || orgs.isEmpty()) {
            return List.of();
        }
        List<AlertRule> enabledRules = new ArrayList<>();
        for (Organization org : orgs) {
            UUID orgId = org.getId();
            List<AlertRule> orgRules = readTransactionTemplate.execute(status -> {
                if (rlsContextHelper != null) {
                    rlsContextHelper.applyOrgContext(orgId);
                }
                return ruleRepository.findByOrganizationIdAndEnabledTrue(orgId);
            });
            if (orgRules != null && !orgRules.isEmpty()) {
                enabledRules.addAll(orgRules);
            }
        }
        if (enabledRules.isEmpty()) {
            return List.of();
        }
        List<AlertDeliveryResponse> deliveries = new ArrayList<>();
        for (AlertRule rule : enabledRules) {
            try {
                evaluateRule(rule, false).ifPresent(d -> deliveries.add(toDeliveryResponse(d)));
            } catch (Exception ex) {
                log.warn("Failed to evaluate alert rule {} for project {}: {}",
                        rule.getId(), rule.getProjectId(), ex.getMessage());
            }
        }
        return deliveries;
    }

    public Optional<AlertDelivery> evaluateRule(AlertRule rule, boolean ignoreCooldown) {
        if (!rule.isEnabled()) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        if (!ignoreCooldown && rule.getLastTriggeredAt() != null
                && rule.getLastTriggeredAt().isAfter(now.minus(rule.getWindowMinutes(), ChronoUnit.MINUTES))) {
            return Optional.empty();
        }

        Instant windowStart = now.minus(Math.max(1, rule.getWindowMinutes()), ChronoUnit.MINUTES);
        MetricReading reading = computeMetricReading(rule, windowStart, now);

        boolean breached = rule.getThresholdValue() <= 0
                ? reading.value() > 0
                : reading.value() >= rule.getThresholdValue();

        if (!breached) {
            return Optional.empty();
        }

        AlertRule updatedRule = writeTransactionTemplate.execute(status -> {
            if (rlsContextHelper != null) {
                rlsContextHelper.applyOrgContext(rule.getOrganizationId());
            }
            AlertRule fresh = ruleRepository.findById(rule.getId()).orElse(rule);
            fresh.markTriggered(now);
            return ruleRepository.save(fresh);
        });
        AlertRule ruleForDispatch = updatedRule != null ? updatedRule : rule;
        return Optional.of(webhookDispatcher.dispatch(ruleForDispatch, reading.value(), reading.summary()));
    }

    private MetricReading computeMetricReading(AlertRule rule, Instant from, Instant to) {
        UUID orgId = rule.getOrganizationId();
        UUID projectId = rule.getProjectId();
        String metricType = rule.getMetricType() != null
                ? rule.getMetricType().toUpperCase(Locale.ROOT)
                : AlertMetricType.ERROR_RATE_PCT.name();

        return switch (metricType) {
            case "ERROR_RATE_PCT" -> {
                List<ServiceNodeMetric> metrics = chRepo.getServiceMetrics(orgId, projectId, from, to);
                long totalReq = metrics.stream().mapToLong(ServiceNodeMetric::requestCount).sum();
                long totalErr = metrics.stream().mapToLong(ServiceNodeMetric::errorCount).sum();
                double rate = totalReq > 0 ? (totalErr * 100.0) / totalReq : 0.0;
                yield new MetricReading(rate,
                        String.format(Locale.ROOT, "Error rate reached %.2f%% (%d/%d errors in last %dm)",
                                rate, totalErr, totalReq, rule.getWindowMinutes()));
            }
            case "P95_LATENCY_MS" -> {
                List<ServiceNodeMetric> metrics = chRepo.getServiceMetrics(orgId, projectId, from, to);
                double maxP95 = metrics.stream().mapToDouble(ServiceNodeMetric::p95LatencyMs).max().orElse(0.0);
                yield new MetricReading(maxP95,
                        String.format(Locale.ROOT, "P95 latency reached %.2f ms in last %dm",
                                maxP95, rule.getWindowMinutes()));
            }
            case "KAFKA_LAG" -> {
                List<KafkaPartitionLag> lags = chRepo.getKafkaBrokerLag(orgId, projectId, null);
                long totalLag = lags.stream().mapToLong(KafkaPartitionLag::lag).sum();
                yield new MetricReading(totalLag,
                        "Kafka consumer lag reached %d messages across %d partition(s)"
                                .formatted(totalLag, lags.size()));
            }
            case "NEW_ERROR_FINGERPRINT" -> {
                List<ErrorGroupSummary> groups = chRepo.getErrorGroups(orgId, projectId, from, to);
                long newCount = groups.stream()
                        .filter(g -> g.firstSeen() != null && !g.firstSeen().isBefore(from))
                        .count();
                yield new MetricReading(newCount,
                        "%d new error fingerprint(s) detected in last %dm".formatted(newCount, rule.getWindowMinutes()));
            }
            default -> new MetricReading(0.0, "Unsupported metric type: " + metricType);
        };
    }

    private String validateWebhookUrl(String rawUrl) {
        outboundUrlValidator.validate(rawUrl, "INVALID_WEBHOOK_URL");
        return rawUrl.trim();
    }

    private static AlertRuleResponse toRuleResponse(AlertRule rule) {
        return new AlertRuleResponse(
                rule.getId(),
                rule.getProjectId(),
                rule.getName(),
                rule.getMetricType(),
                rule.getThresholdValue(),
                rule.getWindowMinutes(),
                rule.getWebhookUrl(),
                rule.getWebhookFormat(),
                rule.isEnabled(),
                rule.getLastTriggeredAt(),
                rule.getCreatedAt()
        );
    }

    private static AlertDeliveryResponse toDeliveryResponse(AlertDelivery delivery) {
        return new AlertDeliveryResponse(
                delivery.getId(),
                delivery.getRuleId(),
                delivery.getStatus(),
                delivery.getHttpStatus(),
                delivery.getPayloadJson(),
                delivery.getErrorMessage(),
                delivery.getDeliveredAt()
        );
    }

    private TenantPrincipal requireEngineerOrHigher() {
        TenantPrincipal principal = TenantContext.get();
        if (principal == null || !principal.role().canConfigureSdk()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient permissions to manage alerts");
        }
        return principal;
    }

    private UUID requireProjectAccess(UUID projectId) {
        UUID orgId = TenantContext.requireOrganizationId();
        projectRepository.findByIdAndOrganizationId(projectId, orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "Project not found"));
        return orgId;
    }

    private record MetricReading(double value, String summary) {
    }
}
