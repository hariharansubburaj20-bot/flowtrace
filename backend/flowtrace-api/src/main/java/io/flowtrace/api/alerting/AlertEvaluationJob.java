package io.flowtrace.api.alerting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "flowtrace.alerting.enabled", havingValue = "true")
public class AlertEvaluationJob {

    private static final Logger log = LoggerFactory.getLogger(AlertEvaluationJob.class);

    private final AlertEvaluationService evaluationService;

    public AlertEvaluationJob(AlertEvaluationService evaluationService) {
        this.evaluationService = evaluationService;
    }

    @Scheduled(fixedDelayString = "${flowtrace.alerting.evaluation-interval-ms:60000}")
    public void runEvaluationCycle() {
        try {
            int triggered = evaluationService.evaluateAllEnabledRules().size();
            if (triggered > 0) {
                log.info("Alert evaluation cycle dispatched {} alert webhook(s)", triggered);
            }
        } catch (Exception ex) {
            log.warn("Alert evaluation cycle failed: {}", ex.getMessage());
        }
    }
}
