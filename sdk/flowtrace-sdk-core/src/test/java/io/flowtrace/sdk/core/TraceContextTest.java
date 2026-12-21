package io.flowtrace.sdk.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TraceContextTest {

    @AfterEach
    void tearDown() {
        TraceContext.clear();
    }

    @Test
    void shouldParseW3CTraceparentAndPropagateTransactionIds() {
        String incoming = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        TraceContext.SpanContext ctx = TraceContext.fromIncomingHeaders(incoming, "TXN-1001", "CORR-99");

        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", ctx.traceId());
        assertEquals("00f067aa0ba902b7", ctx.parentSpanId());
        assertNotEquals("00f067aa0ba902b7", ctx.spanId());
        assertEquals("TXN-1001", ctx.transactionId());
        assertEquals("CORR-99", ctx.correlationId());
        assertTrue(TraceContext.toTraceparent(ctx).startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-"));
    }
}
