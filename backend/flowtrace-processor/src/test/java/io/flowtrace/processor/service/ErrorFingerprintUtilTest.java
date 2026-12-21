package io.flowtrace.processor.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorFingerprintUtilTest {

    @Test
    void shouldProduceDeterministicFingerprintForSameStack() {
        String stack = """
                java.sql.SQLTimeoutException: Connection timed out
                    at io.fintech.trade.TradeRepo.save(TradeRepo.java:42)
                    at io.fintech.trade.TradeService.execute(TradeService.java:88)
                    at io.fintech.trade.TradeController.create(TradeController.java:31)
                """;
        String fp1 = ErrorFingerprintUtil.compute("trade-service", "java.sql.SQLTimeoutException", stack);
        String fp2 = ErrorFingerprintUtil.compute("trade-service", "java.sql.SQLTimeoutException", stack);
        String fpOther = ErrorFingerprintUtil.compute("settlement-service", "java.sql.SQLTimeoutException", stack);

        assertThat(fp1).isNotBlank().hasSize(32).isEqualTo(fp2);
        assertThat(fp1).isNotEqualTo(fpOther);
    }
}
