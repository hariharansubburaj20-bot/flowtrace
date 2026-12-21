package io.flowtrace.sdk.core;

import java.time.Duration;
import java.util.Set;

public record FlowTraceConfig(
        String ingestionUrl,
        String apiKey,
        String serviceName,
        double sampleRate,
        boolean alwaysSampleErrors,
        int queueCapacity,
        int batchSize,
        Duration flushInterval,
        Duration httpTimeout,
        Set<String> customMaskedKeys,
        String serviceVersion,
        String gitCommitSha,
        boolean jdbcCaptureEnabled,
        boolean includeMaskedJdbcParams
) {
    public FlowTraceConfig(
            String ingestionUrl,
            String apiKey,
            String serviceName,
            double sampleRate,
            boolean alwaysSampleErrors,
            int queueCapacity,
            int batchSize,
            Duration flushInterval,
            Duration httpTimeout,
            Set<String> customMaskedKeys
    ) {
        this(
                ingestionUrl,
                apiKey,
                serviceName,
                sampleRate,
                alwaysSampleErrors,
                queueCapacity,
                batchSize,
                flushInterval,
                httpTimeout,
                customMaskedKeys,
                null,
                null,
                true,
                false
        );
    }

    public FlowTraceConfig {
        if (ingestionUrl == null || ingestionUrl.isBlank()) {
            throw new IllegalArgumentException("ingestionUrl must not be blank");
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey must not be blank");
        }
        if (serviceName == null || serviceName.isBlank()) {
            throw new IllegalArgumentException("serviceName must not be blank");
        }
        if (sampleRate < 0.0 || sampleRate > 1.0) {
            throw new IllegalArgumentException("sampleRate must be between 0.0 and 1.0");
        }
        if (queueCapacity <= 0) {
            queueCapacity = 10_000;
        }
        if (batchSize <= 0 || batchSize > 500) {
            batchSize = 250;
        }
        if (flushInterval == null) {
            flushInterval = Duration.ofMillis(500);
        }
        if (httpTimeout == null) {
            httpTimeout = Duration.ofSeconds(5);
        }
        if (customMaskedKeys == null) {
            customMaskedKeys = Set.of();
        }
        serviceVersion = (serviceVersion != null && !serviceVersion.isBlank()) ? serviceVersion.trim() : null;
        gitCommitSha = (gitCommitSha != null && !gitCommitSha.isBlank()) ? gitCommitSha.trim() : null;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String ingestionUrl = "http://localhost:8081/v1/ingest/events/batch";
        private String apiKey;
        private String serviceName;
        private double sampleRate = 1.0;
        private boolean alwaysSampleErrors = true;
        private int queueCapacity = 10_000;
        private int batchSize = 250;
        private Duration flushInterval = Duration.ofMillis(500);
        private Duration httpTimeout = Duration.ofSeconds(5);
        private Set<String> customMaskedKeys = Set.of();
        private String serviceVersion;
        private String gitCommitSha;
        private boolean jdbcCaptureEnabled = true;
        private boolean includeMaskedJdbcParams = false;

        public Builder ingestionUrl(String ingestionUrl) { this.ingestionUrl = ingestionUrl; return this; }
        public Builder apiKey(String apiKey) { this.apiKey = apiKey; return this; }
        public Builder serviceName(String serviceName) { this.serviceName = serviceName; return this; }
        public Builder sampleRate(double sampleRate) { this.sampleRate = sampleRate; return this; }
        public Builder alwaysSampleErrors(boolean alwaysSampleErrors) { this.alwaysSampleErrors = alwaysSampleErrors; return this; }
        public Builder queueCapacity(int queueCapacity) { this.queueCapacity = queueCapacity; return this; }
        public Builder batchSize(int batchSize) { this.batchSize = batchSize; return this; }
        public Builder flushInterval(Duration flushInterval) { this.flushInterval = flushInterval; return this; }
        public Builder httpTimeout(Duration httpTimeout) { this.httpTimeout = httpTimeout; return this; }
        public Builder customMaskedKeys(Set<String> customMaskedKeys) { this.customMaskedKeys = customMaskedKeys; return this; }
        public Builder serviceVersion(String serviceVersion) { this.serviceVersion = serviceVersion; return this; }
        public Builder gitCommitSha(String gitCommitSha) { this.gitCommitSha = gitCommitSha; return this; }
        public Builder jdbcCaptureEnabled(boolean jdbcCaptureEnabled) { this.jdbcCaptureEnabled = jdbcCaptureEnabled; return this; }
        public Builder includeMaskedJdbcParams(boolean includeMaskedJdbcParams) { this.includeMaskedJdbcParams = includeMaskedJdbcParams; return this; }

        public FlowTraceConfig build() {
            return new FlowTraceConfig(
                    ingestionUrl, apiKey, serviceName, sampleRate, alwaysSampleErrors,
                    queueCapacity, batchSize, flushInterval, httpTimeout, customMaskedKeys,
                    serviceVersion, gitCommitSha, jdbcCaptureEnabled, includeMaskedJdbcParams
            );
        }
    }
}
