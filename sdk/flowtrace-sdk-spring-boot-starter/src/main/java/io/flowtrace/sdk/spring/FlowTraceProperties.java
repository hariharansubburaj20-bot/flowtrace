package io.flowtrace.sdk.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Set;

@ConfigurationProperties(prefix = "flowtrace")
public class FlowTraceProperties {

    private boolean enabled = true;
    private String ingestionUrl = "http://localhost:8081/v1/ingest/events/batch";
    private String apiKey;
    private String serviceName = "unknown-service";
    private String serviceVersion;
    private String gitCommitSha;
    private double sampleRate = 1.0;
    private boolean alwaysSampleErrors = true;
    private int queueCapacity = 10_000;
    private int batchSize = 250;
    private Duration flushInterval = Duration.ofMillis(500);
    private Set<String> customMaskedKeys = Set.of();
    private JdbcProperties jdbc = new JdbcProperties();

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getIngestionUrl() { return ingestionUrl; }
    public void setIngestionUrl(String ingestionUrl) { this.ingestionUrl = ingestionUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getServiceName() { return serviceName; }
    public void setServiceName(String serviceName) { this.serviceName = serviceName; }
    public String getServiceVersion() { return serviceVersion; }
    public void setServiceVersion(String serviceVersion) { this.serviceVersion = serviceVersion; }
    public String getGitCommitSha() { return gitCommitSha; }
    public void setGitCommitSha(String gitCommitSha) { this.gitCommitSha = gitCommitSha; }
    public double getSampleRate() { return sampleRate; }
    public void setSampleRate(double sampleRate) { this.sampleRate = sampleRate; }
    public boolean isAlwaysSampleErrors() { return alwaysSampleErrors; }
    public void setAlwaysSampleErrors(boolean alwaysSampleErrors) { this.alwaysSampleErrors = alwaysSampleErrors; }
    public int getQueueCapacity() { return queueCapacity; }
    public void setQueueCapacity(int queueCapacity) { this.queueCapacity = queueCapacity; }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public Duration getFlushInterval() { return flushInterval; }
    public void setFlushInterval(Duration flushInterval) { this.flushInterval = flushInterval; }
    public Set<String> getCustomMaskedKeys() { return customMaskedKeys; }
    public void setCustomMaskedKeys(Set<String> customMaskedKeys) { this.customMaskedKeys = customMaskedKeys; }
    public JdbcProperties getJdbc() { return jdbc; }
    public void setJdbc(JdbcProperties jdbc) { this.jdbc = jdbc != null ? jdbc : new JdbcProperties(); }

    public static class JdbcProperties {
        private boolean enabled = true;
        private boolean includeMaskedParams = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isIncludeMaskedParams() { return includeMaskedParams; }
        public void setIncludeMaskedParams(boolean includeMaskedParams) { this.includeMaskedParams = includeMaskedParams; }
    }
}
