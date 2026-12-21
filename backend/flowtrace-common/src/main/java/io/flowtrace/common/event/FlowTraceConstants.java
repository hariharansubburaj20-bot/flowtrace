package io.flowtrace.common.event;

public final class FlowTraceConstants {

    private FlowTraceConstants() {
    }

    public static final String SCHEMA_VERSION_1_0 = "1.0";

    // Kafka topics
    public static final String RAW_EVENTS_TOPIC = "flowtrace.events.raw";
    public static final String DLQ_EVENTS_TOPIC = "flowtrace.events.dlq";

    // Redis channels & keys
    public static final String LIVE_TAIL_CHANNEL_PREFIX = "flowtrace:live-tail:";

    public static String liveTailChannel(String projectId) {
        return LIVE_TAIL_CHANNEL_PREFIX + projectId;
    }

    // Event types
    public static final String EVENT_TYPE_HTTP = "HTTP";
    public static final String EVENT_TYPE_KAFKA = "KAFKA";
    public static final String EVENT_TYPE_DB = "DB";
    public static final String EVENT_TYPE_INTERNAL = "INTERNAL";

    // Span kinds
    public static final String SPAN_KIND_SERVER = "SERVER";
    public static final String SPAN_KIND_CLIENT = "CLIENT";
    public static final String SPAN_KIND_PRODUCER = "PRODUCER";
    public static final String SPAN_KIND_CONSUMER = "CONSUMER";
    public static final String SPAN_KIND_INTERNAL = "INTERNAL";

    // Status values
    public static final String STATUS_OK = "OK";
    public static final String STATUS_ERROR = "ERROR";

    // Standard additive attribute keys
    public static final String ATTR_DB_SYSTEM = "db.system";
    public static final String ATTR_DB_STATEMENT = "db.statement";
    public static final String ATTR_DB_OPERATION = "db.operation";
    public static final String ATTR_DB_SQL_TABLE = "db.sql.table";
    public static final String ATTR_SERVICE_VERSION = "service.version";
    public static final String ATTR_GIT_COMMIT_SHA = "git.commit.sha";
    public static final String ATTR_TELEMETRY_SDK_NAME = "telemetry.sdk.name";
    public static final String ATTR_CODE_FILEPATH = "code.filepath";
    public static final String ATTR_CODE_LINENO = "code.lineno";
}
