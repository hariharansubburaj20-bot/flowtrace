package io.flowtrace.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class PaymentSettlementConsumer {

    private static final Logger log = LoggerFactory.getLogger(PaymentSettlementConsumer.class);

    private final LedgerRepository ledgerRepository;
    private final ObjectMapper objectMapper;

    public PaymentSettlementConsumer(LedgerRepository ledgerRepository, ObjectMapper objectMapper) {
        this.ledgerRepository = ledgerRepository;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = SandboxConfig.PAYMENTS_TOPIC, groupId = "fintech-payment-processor")
    public void handlePaymentEvent(String message) {
        try {
            JsonNode json = objectMapper.readTree(message);
            String transactionId = json.path("transactionId").asText();
            if (transactionId != null && !transactionId.isBlank()) {
                ledgerRepository.markSettled(transactionId);
                log.debug("Settled payment transaction {}", transactionId);
            }
        } catch (Exception ex) {
            log.warn("Failed to settle payment payload: {}", ex.getMessage());
        }
    }
}
