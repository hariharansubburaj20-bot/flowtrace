package io.flowtrace.api.livetail;

import io.flowtrace.api.repository.ProjectRepository;
import io.flowtrace.api.security.JwtService;
import io.flowtrace.common.security.TenantContext;
import io.flowtrace.common.security.TenantContext.TenantPrincipal;
import io.jsonwebtoken.JwtException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.MultiValueMap;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Configuration
@EnableWebSocket
public class LiveTailWebSocketConfig implements WebSocketConfigurer {

    private static final Pattern WS_PROJECT_PATH = Pattern.compile("^/ws/projects/([^/]+)/live-tail/?$");

    private final LiveTailWebSocketHandler webSocketHandler;
    private final JwtService jwtService;
    private final ProjectRepository projectRepository;
    private final String[] allowedOrigins;
    private final TransactionTemplate readOnlyTx;

    @Autowired
    public LiveTailWebSocketConfig(
            LiveTailWebSocketHandler webSocketHandler,
            JwtService jwtService,
            ProjectRepository projectRepository,
            PlatformTransactionManager transactionManager,
            @Value("${flowtrace.security.allowed-origins:http://localhost:5173,http://localhost:80,https://localhost,https://localhost:443}") String allowedOriginsRaw) {
        this.webSocketHandler = webSocketHandler;
        this.jwtService = jwtService;
        this.projectRepository = projectRepository;
        this.allowedOrigins = Arrays.stream(allowedOriginsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
        if (transactionManager != null) {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setReadOnly(true);
            this.readOnlyTx = tx;
        } else {
            this.readOnlyTx = null;
        }
    }

    public LiveTailWebSocketConfig(
            LiveTailWebSocketHandler webSocketHandler,
            JwtService jwtService,
            ProjectRepository projectRepository,
            String allowedOriginsRaw) {
        this(webSocketHandler, jwtService, projectRepository, null, allowedOriginsRaw);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(webSocketHandler, "/ws/projects/*/live-tail")
                .addInterceptors(new LiveTailHandshakeInterceptor())
                .setAllowedOrigins(allowedOrigins);
    }

    private class LiveTailHandshakeInterceptor implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(
                ServerHttpRequest request,
                ServerHttpResponse response,
                WebSocketHandler wsHandler,
                Map<String, Object> attributes) {

            MultiValueMap<String, String> queryParams = UriComponentsBuilder.fromUri(request.getURI())
                    .build()
                    .getQueryParams();

            TenantPrincipal principal = resolvePrincipal(request, queryParams);
            if (principal == null || principal.organizationId() == null) {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }

            UUID projectId = extractProjectId(request.getURI().getPath());
            if (projectId == null) {
                response.setStatusCode(HttpStatus.BAD_REQUEST);
                return false;
            }

            TenantPrincipal prev = TenantContext.get();
            boolean ownedByOrg;
            try {
                TenantContext.set(principal);
                if (readOnlyTx != null) {
                    ownedByOrg = Boolean.TRUE.equals(readOnlyTx.execute(status -> projectRepository
                            .findByIdAndOrganizationId(projectId, principal.organizationId())
                            .isPresent()));
                } else {
                    ownedByOrg = projectRepository
                            .findByIdAndOrganizationId(projectId, principal.organizationId())
                            .isPresent();
                }
            } finally {
                if (prev != null) {
                    TenantContext.set(prev);
                } else {
                    TenantContext.clear();
                }
            }
            if (!ownedByOrg) {
                response.setStatusCode(HttpStatus.NOT_FOUND);
                return false;
            }

            LiveTailFilter filter = new LiveTailFilter(
                    queryParams.getFirst("service"),
                    queryParams.getFirst("status"),
                    queryParams.getFirst("transactionId")
            );

            attributes.put(LiveTailWebSocketHandler.ATTR_PROJECT_ID, projectId);
            attributes.put(LiveTailWebSocketHandler.ATTR_PRINCIPAL, principal);
            attributes.put(LiveTailWebSocketHandler.ATTR_FILTER, filter);
            return true;
        }

        @Override
        public void afterHandshake(
                ServerHttpRequest request,
                ServerHttpResponse response,
                WebSocketHandler wsHandler,
                Exception exception) {
        }

        private TenantPrincipal resolvePrincipal(ServerHttpRequest request, MultiValueMap<String, String> queryParams) {
            TenantPrincipal fromContext = TenantContext.get();
            if (fromContext != null) {
                return fromContext;
            }
            String token = null;
            String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                token = authHeader.substring(7).trim();
            }
            if ((token == null || token.isBlank()) && queryParams != null) {
                token = queryParams.getFirst("token");
            }
            if (token == null || token.isBlank()) {
                return null;
            }
            try {
                return jwtService.parseToken(token.trim());
            } catch (JwtException | IllegalArgumentException ex) {
                return null;
            }
        }

        private UUID extractProjectId(String path) {
            if (path == null) {
                return null;
            }
            Matcher matcher = WS_PROJECT_PATH.matcher(path);
            if (!matcher.matches()) {
                return null;
            }
            try {
                return UUID.fromString(matcher.group(1));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
    }
}
