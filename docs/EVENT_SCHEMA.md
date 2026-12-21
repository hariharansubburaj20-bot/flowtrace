# FlowTrace Event Schema (`v1.0`)

## Versioning & Compatibility Rules
- Every event carries `schemaVersion` (currently `"1.0"`).
- Backward compatibility within `1.x`: only additive optional fields are permitted; existing field names and types never change.
- Consumers ignore unknown fields (`@JsonIgnoreProperties(ignoreUnknown = true)`).

## Payload Structure
```json
{
  "schemaVersion": "1.0",
  "eventId": "0193f1a2-7c4b-7000-8000-000000000001",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "spanId": "00f067aa0ba902b7",
  "parentSpanId": "b7ad6b7169203331",
  "transactionId": "TXN-2026-998123",
  "correlationId": "CORR-88412",
  "serviceName": "trade-execution-service",
  "operationName": "POST /api/v1/trades",
  "spanKind": "SERVER",
  "eventType": "HTTP",
  "status": "ERROR",
  "startTimeMicros": 1797165845123000,
  "endTimeMicros": 1797165845248000,
  "durationMicros": 125000,
  "kafkaMetadata": {
    "topic": "trades.executed",
    "partition": 3,
    "offset": 491022,
    "consumerGroup": "settlement-consumer",
    "retryCount": 1
  },
  "error": {
    "exceptionClass": "java.sql.SQLTimeoutException",
    "message": "Connection pool exhausted after 5000ms",
    "stackTrace": "...",
    "fingerprint": "a3f9c2..."
  },
  "attributes": {
    "http.method": "POST",
    "http.status_code": "500"
  }
}
```
