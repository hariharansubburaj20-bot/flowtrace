package io.flowtrace.sdk.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

public class AsyncEventDispatcher implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AsyncEventDispatcher.class);

    private final FlowTraceConfig config;
    private final BlockingQueue<SdkEvent> queue;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService scheduler;
    private final AtomicLong droppedCount = new AtomicLong(0);
    private final AtomicLong sentCount = new AtomicLong(0);

    public AsyncEventDispatcher(FlowTraceConfig config) {
        this.config = config;
        this.queue = new ArrayBlockingQueue<>(config.queueCapacity());
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(config.httpTimeout())
                .build();
        this.objectMapper = new ObjectMapper();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = Thread.ofPlatform().daemon(true).name("flowtrace-sdk-flusher").unstarted(r);
            return t;
        });
        long intervalMs = Math.max(100L, config.flushInterval().toMillis());
        this.scheduler.scheduleWithFixedDelay(this::flushQuietly, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    public boolean enqueue(SdkEvent event) {
        if (event == null) {
            return false;
        }
        boolean accepted = queue.offer(event);
        if (!accepted) {
            long dropped = droppedCount.incrementAndGet();
            if (dropped % 1000 == 1) {
                log.warn("FlowTrace SDK queue full ({}); dropped {} events total", config.queueCapacity(), dropped);
            }
        }
        return accepted;
    }

    public long getDroppedCount() {
        return droppedCount.get();
    }

    public long getSentCount() {
        return sentCount.get();
    }

    public int getQueueSize() {
        return queue.size();
    }

    public void flushQuietly() {
        try {
            flush();
        } catch (Exception ex) {
            log.debug("FlowTrace SDK flush failed: {}", ex.getMessage());
        }
    }

    public void flush() {
        List<SdkEvent> batch = new ArrayList<>(config.batchSize());
        while (queue.drainTo(batch, config.batchSize()) > 0) {
            sendWithRetry(batch);
            batch.clear();
        }
    }

    private void sendWithRetry(List<SdkEvent> batch) {
        byte[] gzippedPayload;
        try {
            byte[] json = objectMapper.writeValueAsBytes(Map.of("events", batch));
            gzippedPayload = gzip(json);
        } catch (IOException ex) {
            log.warn("Failed to serialize FlowTrace event batch: {}", ex.getMessage());
            return;
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(config.ingestionUrl()))
                .timeout(config.httpTimeout())
                .header("Content-Type", "application/json")
                .header("Content-Encoding", "gzip")
                .header("X-FlowTrace-Key", config.apiKey())
                .POST(HttpRequest.BodyPublishers.ofByteArray(gzippedPayload))
                .build();

        long backoffMs = 200L;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    sentCount.addAndGet(batch.size());
                    return;
                }
                if (status == 400 || status == 401 || status == 403) {
                    log.warn("FlowTrace ingestion rejected batch with HTTP {}; dropping {} events", status, batch.size());
                    droppedCount.addAndGet(batch.size());
                    return;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException ex) {
                log.debug("FlowTrace ingestion attempt {} failed: {}", attempt, ex.getMessage());
            }

            if (attempt < 3) {
                try {
                    Thread.sleep(backoffMs);
                    backoffMs *= 2;
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        droppedCount.addAndGet(batch.size());
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(raw.length / 2);
        try (GZIPOutputStream gzos = new GZIPOutputStream(baos)) {
            gzos.write(raw);
        }
        return baos.toByteArray();
    }

    @Override
    public void close() {
        scheduler.shutdown();
        flushQuietly();
    }
}
