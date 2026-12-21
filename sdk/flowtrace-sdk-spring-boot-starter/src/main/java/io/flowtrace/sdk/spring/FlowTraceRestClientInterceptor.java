package io.flowtrace.sdk.spring;

import io.flowtrace.sdk.core.FlowTraceClient;
import io.flowtrace.sdk.core.TraceContext;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;
import java.util.Map;

public class FlowTraceRestClientInterceptor implements ClientHttpRequestInterceptor {

    private final FlowTraceClient client;

    public FlowTraceRestClientInterceptor(FlowTraceClient client) {
        this.client = client;
    }

    @Override
    public ClientHttpResponse intercept(
            HttpRequest request,
            byte[] body,
            ClientHttpRequestExecution execution) throws IOException {

        TraceContext.SpanContext parent = TraceContext.current();
        TraceContext.SpanContext child = TraceContext.startChild();
        request.getHeaders().set(TraceContext.HEADER_TRACEPARENT, TraceContext.toTraceparent(child));
        if (child.transactionId() != null) {
            request.getHeaders().set(TraceContext.HEADER_TRANSACTION_ID, child.transactionId());
        }
        if (child.correlationId() != null) {
            request.getHeaders().set(TraceContext.HEADER_CORRELATION_ID, child.correlationId());
        }

        long startMicros = FlowTraceClient.nowMicros();
        Throwable failure = null;
        int statusCode = 0;
        try {
            ClientHttpResponse response = execution.execute(request, body);
            statusCode = response.getStatusCode().value();
            return response;
        } catch (IOException | RuntimeException ex) {
            failure = ex;
            throw ex;
        } finally {
            long endMicros = FlowTraceClient.nowMicros();
            String status = (failure != null || statusCode >= 500) ? "ERROR" : "OK";
            client.recordEvent(
                    child,
                    request.getMethod() + " " + request.getURI().getHost() + request.getURI().getPath(),
                    "CLIENT",
                    "HTTP",
                    status,
                    startMicros,
                    endMicros,
                    null,
                    failure,
                    Map.of(
                            "http.method", request.getMethod().name(),
                            "http.url", request.getURI().getHost() + request.getURI().getPath(),
                            "http.status_code", String.valueOf(statusCode)
                    )
            );
            if (parent != null) {
                TraceContext.set(parent);
            } else {
                TraceContext.clear();
            }
        }
    }
}
