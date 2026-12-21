package io.flowtrace.api.livetail;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.UUID;

@Component
public class LiveTailWebSocketHandler extends TextWebSocketHandler {

    static final String ATTR_PROJECT_ID = "flowtrace.livetail.projectId";
    static final String ATTR_PRINCIPAL = "flowtrace.livetail.principal";
    static final String ATTR_FILTER = "flowtrace.livetail.filter";

    private final LiveTailBroadcaster broadcaster;

    public LiveTailWebSocketHandler(LiveTailBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Object projectObj = session.getAttributes().get(ATTR_PROJECT_ID);
        Object principalObj = session.getAttributes().get(ATTR_PRINCIPAL);
        if (!(projectObj instanceof UUID projectId) || principalObj == null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        LiveTailFilter filter = session.getAttributes().get(ATTR_FILTER) instanceof LiveTailFilter f
                ? f
                : new LiveTailFilter(null, null, null);
        broadcaster.registerWebSocket(projectId, session, filter);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        cleanup(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        cleanup(session);
    }

    private void cleanup(WebSocketSession session) {
        Object projectObj = session.getAttributes().get(ATTR_PROJECT_ID);
        if (projectObj instanceof UUID projectId) {
            broadcaster.unregisterWebSocket(projectId, session);
        }
    }
}
