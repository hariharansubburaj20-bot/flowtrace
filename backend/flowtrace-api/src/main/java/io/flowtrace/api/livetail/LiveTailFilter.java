package io.flowtrace.api.livetail;

import io.flowtrace.common.event.LiveTailEvent;

public record LiveTailFilter(
        String service,
        String status,
        String transactionId
) {
    public boolean matches(LiveTailEvent event) {
        if (event == null) {
            return false;
        }
        if (service != null && !service.isBlank()) {
            if (event.serviceName() == null || !event.serviceName().equalsIgnoreCase(service.trim())) {
                return false;
            }
        }
        if (status != null && !status.isBlank()) {
            if (event.status() == null || !event.status().equalsIgnoreCase(status.trim())) {
                return false;
            }
        }
        if (transactionId != null && !transactionId.isBlank()) {
            if (event.transactionId() == null || !event.transactionId().equals(transactionId.trim())) {
                return false;
            }
        }
        return true;
    }
}
