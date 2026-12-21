package io.flowtrace.sdk.spring;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.TraceContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public class FlowTraceServletFilter extends OncePerRequestFilter {

    private final FlowTraceClient client;

    public FlowTraceServletFilter(FlowTraceClient client) {
        this.client = client;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String traceparent = request.getHeader(TraceContext.HEADER_TRACEPARENT);
        String transactionId = request.getHeader(TraceContext.HEADER_TRANSACTION_ID);
        String correlationId = request.getHeader(TraceContext.HEADER_CORRELATION_ID);

        TraceContext.SpanContext ctx = TraceContext.fromIncomingHeaders(traceparent, transactionId, correlationId);
        response.setHeader(TraceContext.HEADER_TRACEPARENT, TraceContext.toTraceparent(ctx));

        long startMicros = FlowTraceClient.nowMicros();
        Throwable failure = null;
        try {
            filterChain.doFilter(request, response);
        } catch (Throwable ex) {
            failure = ex;
            throw ex;
        } finally {
            long endMicros = FlowTraceClient.nowMicros();
            int httpStatus = response.getStatus();
            String status = (failure != null || httpStatus >= 500) ? "ERROR" : "OK";

            Map<String, String> attrs = new HashMap<>();
            attrs.put("http.method", request.getMethod());
            attrs.put("http.path", request.getRequestURI());
            attrs.put("http.status_code", String.valueOf(httpStatus));

            client.recordEvent(
                    ctx,
                    request.getMethod() + " " + request.getRequestURI(),
                    "SERVER",
                    "HTTP",
                    status,
                    startMicros,
                    endMicros,
                    null,
                    failure,
                    attrs
            );
            TraceContext.clear();
        }
    }
}
