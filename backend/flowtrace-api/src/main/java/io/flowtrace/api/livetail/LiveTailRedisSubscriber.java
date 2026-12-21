package io.flowtrace.api.livetail;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.common.event.FlowTraceConstants;
import io.flowtrace.common.event.LiveTailEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "flowtrace.livetail.enabled", havingValue = "true", matchIfMissing = true)
public class LiveTailRedisSubscriber implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(LiveTailRedisSubscriber.class);

    private final LiveTailBroadcaster broadcaster;
    private final ObjectMapper objectMapper;

    public LiveTailRedisSubscriber(LiveTailBroadcaster broadcaster, ObjectMapper objectMapper) {
        this.broadcaster = broadcaster;
        this.objectMapper = objectMapper;
    }

    @Bean
    public RedisMessageListenerContainer liveTailRedisListenerContainer(RedisConnectionFactory connectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(this, new PatternTopic(FlowTraceConstants.LIVE_TAIL_CHANNEL_PREFIX + "*"));
        return container;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getChannel() == null || message.getBody() == null) {
            return;
        }
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        if (!channel.startsWith(FlowTraceConstants.LIVE_TAIL_CHANNEL_PREFIX)) {
            return;
        }
        String projectIdStr = channel.substring(FlowTraceConstants.LIVE_TAIL_CHANNEL_PREFIX.length());
        UUID projectId;
        try {
            projectId = UUID.fromString(projectIdStr);
        } catch (IllegalArgumentException ex) {
            log.debug("Ignoring live-tail Redis message on invalid channel: {}", channel);
            return;
        }

        try {
            LiveTailEvent event = objectMapper.readValue(message.getBody(), LiveTailEvent.class);
            broadcaster.broadcast(projectId, event);
        } catch (Exception ex) {
            log.warn("Failed to deserialize LiveTailEvent from channel {}: {}", channel, ex.getMessage());
        }
    }
}
