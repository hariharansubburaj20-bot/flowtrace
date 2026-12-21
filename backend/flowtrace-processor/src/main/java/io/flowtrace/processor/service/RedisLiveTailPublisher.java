package io.flowtrace.processor.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.IngestedEventEnvelope;
import io.flowtrace.common.event.LiveTailEvent;
import io.flowtrace.processor.consumer.EventStreamConsumer.ProcessedBatchEvent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class RedisLiveTailPublisher {

    private static final Logger log = LoggerFactory.getLogger(RedisLiveTailPublisher.class);
    private static final long WARN_LOG_INTERVAL_MS = 10_000L;

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final long publishTimeoutMs;
    private final int maxEventsPerBatch;
    private final Executor publishExecutor;
    private final boolean ownsExecutor;
    private final AtomicLong lastWarnEpochMs = new AtomicLong(0L);

    @Autowired
    public RedisLiveTailPublisher(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper,
            @Value("${flowtrace.processor.livetail.enabled:true}") boolean enabled,
            @Value("${flowtrace.processor.livetail.publish-timeout-ms:200}") long publishTimeoutMs,
            @Value("${flowtrace.processor.livetail.max-events-per-batch:250}") int maxEventsPerBatch) {
        this(
                redisTemplateProvider,
                objectMapper,
                enabled,
                publishTimeoutMs,
                maxEventsPerBatch,
                createBoundedExecutor(),
                true
        );
    }

    RedisLiveTailPublisher(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper,
            boolean enabled,
            long publishTimeoutMs,
            int maxEventsPerBatch,
            Executor publishExecutor,
            boolean ownsExecutor) {
        this.redisTemplateProvider = redisTemplateProvider;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.publishTimeoutMs = Math.max(25L, publishTimeoutMs);
        this.maxEventsPerBatch = Math.max(1, maxEventsPerBatch);
        this.publishExecutor = publishExecutor;
        this.ownsExecutor = ownsExecutor;
    }

    @EventListener(ProcessedBatchEvent.class)
    public void onProcessedBatch(ProcessedBatchEvent batchEvent) {
        if (!enabled || batchEvent == null || batchEvent.envelopes() == null || batchEvent.envelopes().isEmpty()) {
            return;
        }
        StringRedisTemplate redisTemplate = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        if (redisTemplate == null) {
            return;
        }

        List<IngestedEventEnvelope> envelopes = batchEvent.envelopes();
        int limit = Math.min(envelopes.size(), maxEventsPerBatch);
        List<IngestedEventEnvelope> boundedBatch = envelopes.subList(0, limit);

        try {
            CompletableFuture<Void> future = CompletableFuture.runAsync(
                    () -> publishBatchInternal(redisTemplate, boundedBatch),
                    publishExecutor
            );
            future.get(publishTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            logThrottledWarning("Live Tail Redis publish exceeded {}ms budget; continuing without blocking Kafka ack", publishTimeoutMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            logThrottledWarning("Live Tail Redis publish interrupted");
        } catch (RejectedExecutionException ex) {
            logThrottledWarning("Live Tail Redis publish queue saturated; dropping batch best-effort");
        } catch (Exception ex) {
            logThrottledWarning("Best-effort Live Tail Redis publish failed: {}", ex.getMessage());
        }
    }

    private void publishBatchInternal(StringRedisTemplate redisTemplate, List<IngestedEventEnvelope> batch) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(publishTimeoutMs);
        for (IngestedEventEnvelope env : batch) {
            if (System.nanoTime() > deadlineNanos) {
                logThrottledWarning("Live Tail Redis batch stopped early after {}ms time budget", publishTimeoutMs);
                return;
            }
            if (env == null || env.projectId() == null || env.event() == null) {
                continue;
            }
            try {
                LiveTailEvent tailEvent = LiveTailEvent.from(env.event());
                String payload = objectMapper.writeValueAsString(tailEvent);
                String channel = FlowTraceConstants.liveTailChannel(env.projectId().toString());
                redisTemplate.convertAndSend(channel, payload);
            } catch (Exception ex) {
                logThrottledWarning("Redis Live Tail publish error for project {}: {}", env.projectId(), ex.getMessage());
                return;
            }
        }
    }

    private void logThrottledWarning(String message, Object... args) {
        long now = System.currentTimeMillis();
        long prev = lastWarnEpochMs.get();
        if (now - prev >= WARN_LOG_INTERVAL_MS && lastWarnEpochMs.compareAndSet(prev, now)) {
            log.warn(message, args);
        }
    }

    private static ExecutorService createBoundedExecutor() {
        return new ThreadPoolExecutor(
                1,
                1,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, "flowtrace-livetail-pub");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy()
        );
    }

    @PreDestroy
    public void shutdown() {
        if (ownsExecutor && publishExecutor instanceof ExecutorService service) {
            service.shutdownNow();
        }
    }
}
