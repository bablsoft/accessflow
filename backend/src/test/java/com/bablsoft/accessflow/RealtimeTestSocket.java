package com.bablsoft.accessflow;

import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;

/**
 * One user's connection to {@code /ws} for a delivery test: it keeps every envelope the server
 * pushes, so a test can wait for the ones a real consumer sends. Needs a context started with
 * {@code webEnvironment = RANDOM_PORT}.
 */
public final class RealtimeTestSocket implements AutoCloseable {

    private final List<JsonNode> envelopes = new CopyOnWriteArrayList<>();
    private final ObjectMapper objectMapper;
    private WebSocketSession session;

    private RealtimeTestSocket(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** Connects as {@code user} and returns once the server has registered the session. */
    public static RealtimeTestSocket open(int port, UserEntity user, JwtService jwtService,
                                          SessionRegistry sessionRegistry,
                                          ObjectMapper objectMapper) throws Exception {
        var socket = new RealtimeTestSocket(objectMapper);
        var before = sessionRegistry.sessionCount(user.getId());
        socket.session = new StandardWebSocketClient()
                .execute(socket.new Collector(), "ws://localhost:" + port + "/ws?token="
                        + jwtService.generateAccessToken(toUserView(user)))
                .get(5, TimeUnit.SECONDS);
        try {
            await().atMost(Duration.ofSeconds(5))
                    .until(() -> sessionRegistry.sessionCount(user.getId()) == before + 1);
        } catch (RuntimeException ex) {
            socket.close();
            throw ex;
        }
        return socket;
    }

    /** The {@code data} of every envelope named {@code eventName} received so far, in order. */
    public List<JsonNode> data(String eventName) {
        return envelopes.stream()
                .filter(envelope -> eventName.equals(envelope.get("event").asString()))
                .map(envelope -> envelope.get("data"))
                .toList();
    }

    @Override
    public void close() throws Exception {
        if (session != null && session.isOpen()) {
            session.close(CloseStatus.NORMAL);
        }
    }

    private static UserView toUserView(UserEntity user) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                user.getOrganization().getId(), user.isActive(), user.getAuthProvider(),
                user.getPasswordHash(), null, user.getPreferredLanguage(), user.isTotpEnabled(),
                Instant.now());
    }

    private final class Collector extends AbstractWebSocketHandler {
        @Override
        protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
            envelopes.add(objectMapper.readTree(message.getPayload()));
        }
    }
}
