package io.flowtrace.api.alerting;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.api.crypto.SecretsEncryptionService;
import io.flowtrace.api.security.OutboundUrlValidator;
import io.flowtrace.api.security.RlsContextHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class AlertWebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(AlertWebhookDispatcher.class);
    public static final String SIGNATURE_HEADER = "X-FlowTrace-Signature-256";

    private final SecretsEncryptionService encryptionService;
    private final AlertDeliveryRepository deliveryRepository;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;
    private final OutboundUrlValidator outboundUrlValidator;
    private final RlsContextHelper rlsContextHelper;
    private final TransactionTemplate writeTransactionTemplate;

    @Autowired
    public AlertWebhookDispatcher(
            SecretsEncryptionService encryptionService,
            AlertDeliveryRepository deliveryRepository,
            ObjectMapper objectMapper,
            OutboundUrlValidator outboundUrlValidator,
            RlsContextHelper rlsContextHelper,
            PlatformTransactionManager transactionManager) {
        this(encryptionService, deliveryRepository, objectMapper, createBoundedRestTemplate(),
                outboundUrlValidator, rlsContextHelper, transactionManager);
    }

    public AlertWebhookDispatcher(
            SecretsEncryptionService encryptionService,
            AlertDeliveryRepository deliveryRepository,
            ObjectMapper objectMapper) {
        this(encryptionService, deliveryRepository, objectMapper, createBoundedRestTemplate(),
                new OutboundUrlValidator(""), null, null);
    }

    public AlertWebhookDispatcher(
            SecretsEncryptionService encryptionService,
            AlertDeliveryRepository deliveryRepository,
            ObjectMapper objectMapper,
            RestTemplate restTemplate) {
        this(encryptionService, deliveryRepository, objectMapper, restTemplate,
                new OutboundUrlValidator(""), null, null);
    }

    public AlertWebhookDispatcher(
            SecretsEncryptionService encryptionService,
            AlertDeliveryRepository deliveryRepository,
            ObjectMapper objectMapper,
            RestTemplate restTemplate,
            OutboundUrlValidator outboundUrlValidator,
            RlsContextHelper rlsContextHelper,
            PlatformTransactionManager transactionManager) {
        this.encryptionService = encryptionService;
        this.deliveryRepository = deliveryRepository;
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
        this.outboundUrlValidator = outboundUrlValidator != null ? outboundUrlValidator : new OutboundUrlValidator("");
        this.rlsContextHelper = rlsContextHelper;
        this.writeTransactionTemplate = transactionManager != null ? new TransactionTemplate(transactionManager) : null;
    }

    public AlertDelivery dispatch(AlertRule rule, double observedValue, String summary) {
        String payloadJson = formatPayload(rule, observedValue, summary);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        if (rule.getWebhookSecretEnc() != null && !rule.getWebhookSecretEnc().isBlank()) {
            String secret = encryptionService.decrypt(rule.getWebhookSecretEnc());
            String signature = computeHmacSha256(secret, payloadJson);
            headers.set(SIGNATURE_HEADER, "sha256=" + signature);
        }

        String status = "FAILED";
        Integer httpStatus = null;
        String errorMessage = null;

        try {
            outboundUrlValidator.validate(rule.getWebhookUrl(), "INVALID_WEBHOOK_URL");
            ResponseEntity<String> response = restTemplate.exchange(
                    rule.getWebhookUrl(),
                    HttpMethod.POST,
                    new HttpEntity<>(payloadJson, headers),
                    String.class
            );
            httpStatus = response.getStatusCode().value();
            if (response.getStatusCode().is2xxSuccessful()) {
                status = "DELIVERED";
            } else {
                errorMessage = "Non-2xx HTTP status: " + httpStatus;
            }
        } catch (HttpStatusCodeException ex) {
            httpStatus = ex.getStatusCode().value();
            errorMessage = truncate(ex.getResponseBodyAsString().isBlank()
                    ? ex.getMessage()
                    : ex.getStatusCode() + ": " + ex.getResponseBodyAsString());
            log.warn("Alert webhook delivery failed for rule {} with status {}", rule.getId(), httpStatus);
        } catch (Exception ex) {
            errorMessage = truncate(ex.getMessage());
            log.warn("Alert webhook delivery failed for rule {}: {}", rule.getId(), errorMessage);
        }

        AlertDelivery delivery = new AlertDelivery(
                UUID.randomUUID(),
                rule.getOrganizationId(),
                rule.getProjectId(),
                rule.getId(),
                status,
                httpStatus,
                payloadJson,
                errorMessage
        );
        if (writeTransactionTemplate != null) {
            AlertDelivery saved = writeTransactionTemplate.execute(txStatus -> {
                if (rlsContextHelper != null) {
                    rlsContextHelper.applyOrgContext(rule.getOrganizationId());
                }
                return deliveryRepository.save(delivery);
            });
            return saved != null ? saved : delivery;
        }
        return deliveryRepository.save(delivery);
    }

    String formatPayload(AlertRule rule, double observedValue, String summary) {
        String format = rule.getWebhookFormat() != null
                ? rule.getWebhookFormat().toUpperCase(Locale.ROOT)
                : "GENERIC";
        Instant now = Instant.now();

        Map<String, Object> body = switch (format) {
            case "SLACK" -> Map.of(
                    "text", "[FlowTrace Alert] %s — %s".formatted(rule.getName(), summary),
                    "blocks", List.of(
                            Map.of(
                                    "type", "section",
                                    "text", Map.of(
                                            "type", "mrkdwn",
                                            "text", "*[FlowTrace Alert]* `%s`\n• Metric: `%s`\n• Observed: `%.2f` (threshold `%.2f`, window %dm)\n• %s"
                                                    .formatted(rule.getName(), rule.getMetricType(), observedValue,
                                                            rule.getThresholdValue(), rule.getWindowMinutes(), summary)
                                    )
                            )
                    )
            );
            case "PAGERDUTY" -> Map.of(
                    "routing_key", "flowtrace",
                    "event_action", "trigger",
                    "dedup_key", "flowtrace-" + rule.getId(),
                    "payload", Map.of(
                            "summary", "[FlowTrace] %s: %s".formatted(rule.getName(), summary),
                            "severity", "error",
                            "source", "flowtrace-alerting",
                            "timestamp", now.toString(),
                            "custom_details", Map.of(
                                    "ruleId", rule.getId().toString(),
                                    "projectId", rule.getProjectId().toString(),
                                    "metricType", rule.getMetricType(),
                                    "observedValue", observedValue,
                                    "thresholdValue", rule.getThresholdValue(),
                                    "windowMinutes", rule.getWindowMinutes()
                            )
                    )
            );
            default -> {
                Map<String, Object> generic = new LinkedHashMap<>();
                generic.put("event", "flowtrace.alert.triggered");
                generic.put("ruleId", rule.getId().toString());
                generic.put("ruleName", rule.getName());
                generic.put("organizationId", rule.getOrganizationId().toString());
                generic.put("projectId", rule.getProjectId().toString());
                generic.put("metricType", rule.getMetricType());
                generic.put("observedValue", observedValue);
                generic.put("thresholdValue", rule.getThresholdValue());
                generic.put("windowMinutes", rule.getWindowMinutes());
                generic.put("summary", summary);
                generic.put("triggeredAt", now.toString());
                yield generic;
            }
        };

        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize alert payload", ex);
        }
    }

    public static String computeHmacSha256(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] rawHmac = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(rawHmac);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to sign alert webhook payload", ex);
        }
    }

    private static RestTemplate createBoundedRestTemplate() {
        return new RestTemplate(OutboundUrlValidator.createNonRedirectingRequestFactory(3_000, 5_000));
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
