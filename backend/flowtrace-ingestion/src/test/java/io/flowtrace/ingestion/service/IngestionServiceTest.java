package io.flowtrace.ingestion.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.flowtrace.common.event.FlowTraceEvent;
import io.flowtrace.ingestion.service.ApiKeyAuthService.TenantKeyContext;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class IngestionServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldRouteValidEventsToRawAndInvalidToDlq() {
        KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        IngestionService service = new IngestionService(kafkaTemplate, mapper, "flowtrace.events.raw", "flowtrace.events.dlq");

        TenantKeyContext tenant = new TenantKeyContext(UUID.randomUUID(), UUID.randomUUID());

        FlowTraceEvent valid = new FlowTraceEvent(
                "1.0", "evt-1", "trace-1", "span-1", null, "TXN-1", "CORR-1",
                "trade-service", "POST /trades", "SERVER", "HTTP", "OK",
                1000L, 2000L, 1000L, null, null, Map.of()
        );
        FlowTraceEvent invalid = new FlowTraceEvent(
                "2.0", "", "trace-1", "span-2", null, null, null,
                "trade-service", "POST /trades", "SERVER", "HTTP", "OK",
                2000L, 1000L, 0L, null, null, Map.of()
        );

        IngestionService.IngestionSummary summary = service.ingestBatch(tenant, List.of(valid, invalid));

        assertThat(summary.accepted()).isEqualTo(1);
        assertThat(summary.rejected()).isEqualTo(1);
        verify(kafkaTemplate, times(1)).send(eq("flowtrace.events.raw"), eq(tenant.projectId() + ":trace-1"), anyString());
        verify(kafkaTemplate, times(1)).send(eq("flowtrace.events.dlq"), eq(tenant.projectId().toString()), anyString());
    }
}
