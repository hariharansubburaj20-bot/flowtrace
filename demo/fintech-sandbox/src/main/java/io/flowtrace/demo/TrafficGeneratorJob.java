package io.flowtrace.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.concurrent.atomic.AtomicInteger;

@Component
public class TrafficGeneratorJob {

    private static final Logger log = LoggerFactory.getLogger(TrafficGeneratorJob.class);

    private final RestClient localClient = RestClient.create("http://127.0.0.1:8090");
    private final boolean enabled;
    private final AtomicInteger counter = new AtomicInteger(0);

    public TrafficGeneratorJob(@Value("${demo.traffic.enabled:true}") boolean enabled) {
        this.enabled = enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedInitialTraffic() {
        if (!enabled) {
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(2000L);
                for (int i = 0; i < 3; i++) {
                    postIgnoreError("/demo/trigger/checkout");
                }
                postIgnoreError("/demo/trigger/slow-db");
                postIgnoreError("/demo/trigger/fraud-error");
                log.info("Seeded initial FinTech sandbox traces (checkout, slow-db, fraud-error)");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
    }

    @Scheduled(fixedDelayString = "${demo.traffic.interval-ms:15000}", initialDelay = 15000)
    public void generateBackgroundTraffic() {
        if (!enabled) {
            return;
        }
        int step = counter.incrementAndGet();
        if (step % 7 == 0) {
            postIgnoreError("/demo/trigger/fraud-error");
        } else if (step % 5 == 0) {
            postIgnoreError("/demo/trigger/slow-db");
        } else {
            postIgnoreError("/demo/trigger/checkout");
        }
    }

    private void postIgnoreError(String path) {
        try {
            localClient.post().uri(path).retrieve().toBodilessEntity();
        } catch (Exception ex) {
            log.debug("Triggered {} completed with response: {}", path, ex.getMessage());
        }
    }
}
