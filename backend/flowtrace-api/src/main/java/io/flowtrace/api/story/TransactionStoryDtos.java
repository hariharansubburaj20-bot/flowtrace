package io.flowtrace.api.story;

import java.util.List;

public final class TransactionStoryDtos {

    private TransactionStoryDtos() {
    }

    public record TransactionStoryStep(
            int stepNumber,
            String spanId,
            String serviceName,
            String operationName,
            String eventType,
            String status,
            double durationMs,
            boolean bottleneck,
            String narrative,
            String errorHint
    ) {
    }

    public record TransactionStoryResponse(
            String traceId,
            String transactionId,
            String status,
            double totalDurationMs,
            String summary,
            List<TransactionStoryStep> steps
    ) {
    }
}
