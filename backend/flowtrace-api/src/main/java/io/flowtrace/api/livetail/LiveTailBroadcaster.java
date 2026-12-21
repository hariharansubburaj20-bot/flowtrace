package io.flowtrace.api.livetail;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowtrace.common.event.LiveTailEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

@Component
public class LiveTailBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(LiveTailBroadcaster.class);

    private final ObjectMapper objectMapper;
    private final long sseTimeoutMs;
    private final Map<UUID, Set<SseSubscription>> sseSubscribers = new ConcurrentHashMap<>();
    private final Map<UUID, Set<WsSubscription>> wsSubscribers = new ConcurrentHashMap<>();

    public LiveTailBroadcaster(
            ObjectMapper objectMapper,
            @Value("${flowtrace.livetail.sse-timeout-ms:1800000}") long sseTimeoutMs) {
        this.objectMapper = objectMapper;
        this.sseTimeoutMs = sseTimeoutMs;
    }

    public SseEmitter subscribeSse(UUID projectId, LiveTailFilter filter) {
        SseEmitter emitter = new SseEmitter(sseTimeoutMs);
        SseSubscription sub = new SseSubscription(emitter, filter != null ? filter : new LiveTailFilter(null, null, null));
        sseSubscribers.computeIfAbsent(projectId, k -> new CopyOnWriteArraySet<>()).add(sub);

        Runnable cleanup = () -> removeSseSubscriber(projectId, sub);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            emitter.complete();
        });
        emitter.onError(ex -> cleanup.run());

        try {
            emitter.send(SseEmitter.event().comment("connected"));
        } catch (IOException | IllegalStateException ex) {
            cleanup.run();
            emitter.complete();
        }
        return emitter;
    }

    public void registerWebSocket(UUID projectId, WebSocketSession session, LiveTailFilter filter) {
        WsSubscription sub = new WsSubscription(session, filter != null ? filter : new LiveTailFilter(null, null, null));
        wsSubscribers.computeIfAbsent(projectId, k -> new CopyOnWriteArraySet<>()).add(sub);
    }

    public void unregisterWebSocket(UUID projectId, WebSocketSession session) {
        if (projectId == null || session == null) {
            return;
        }
        Set<WsSubscription> subs = wsSubscribers.get(projectId);
        if (subs == null) {
            return;
        }
        subs.removeIf(sub -> sub.session().getId().equals(session.getId()));
        if (subs.isEmpty()) {
            wsSubscribers.remove(projectId, subs);
        }
    }

    public void broadcast(UUID projectId, LiveTailEvent event) {
        if (projectId == null || event == null) {
            return;
        }
        Set<SseSubscription> sseSubs = sseSubscribers.get(projectId);
        Set<WsSubscription> wsSubs = wsSubscribers.get(projectId);
        if ((sseSubs == null || sseSubs.isEmpty()) && (wsSubs == null || wsSubs.isEmpty())) {
            return;
        }

        String json;
        try {
            json = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize LiveTailEvent: {}", ex.getMessage());
            return;
        }

        if (sseSubs != null) {
            for (SseSubscription sub : sseSubs) {
                if (!sub.filter().matches(event)) {
                    continue;
                }
                try {
                    sub.emitter().send(SseEmitter.event().data(json, MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException ex) {
                    removeSseSubscriber(projectId, sub);
                    try {
                        sub.emitter().complete();
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        if (wsSubs != null) {
            TextMessage textMessage = new TextMessage(json);
            for (WsSubscription sub : wsSubs) {
                if (!sub.filter().matches(event)) {
                    continue;
                }
                WebSocketSession session = sub.session();
                if (!session.isOpen()) {
                    unregisterWebSocket(projectId, session);
                    continue;
                }
                try {
                    synchronized (session) {
                        if (session.isOpen()) {
                            session.sendMessage(textMessage);
                        }
                    }
                } catch (IOException | IllegalStateException ex) {
                    unregisterWebSocket(projectId, session);
                }
            }
        }
    }

    public int activeSubscriberCount(UUID projectId) {
        int sseCount = sseSubscribers.getOrDefault(projectId, Set.of()).size();
        int wsCount = wsSubscribers.getOrDefault(projectId, Set.of()).size();
        return sseCount + wsCount;
    }

    private void removeSseSubscriber(UUID projectId, SseSubscription sub) {
        Set<SseSubscription> subs = sseSubscribers.get(projectId);
        if (subs != null) {
            subs.remove(sub);
            if (subs.isEmpty()) {
                sseSubscribers.remove(projectId, subs);
            }
        }
    }

    private record SseSubscription(SseEmitter emitter, LiveTailFilter filter) {
    }

    private record WsSubscription(WebSocketSession session, LiveTailFilter filter) {
    }
}
