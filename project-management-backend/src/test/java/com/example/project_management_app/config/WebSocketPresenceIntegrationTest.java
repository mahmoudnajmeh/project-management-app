package com.example.project_management_app.config;

import com.example.project_management_app.security.WebSocketConfig;
import com.example.project_management_app.security.WebSocketAuthInterceptor;
import com.example.project_management_app.security.SecurityConfig;
import com.example.project_management_app.security.OAuth2AuthenticationSuccessHandler;
import com.example.project_management_app.controller.AIChatHistoryController;
import com.example.project_management_app.controller.WebSocketController;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.UserRepository;
import com.example.project_management_app.service.AIChatHistoryService;
import com.example.project_management_app.service.PresenceService;
import com.example.project_management_app.service.UserService;
import com.example.project_management_app.util.JwtUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.converter.ByteArrayMessageConverter;
import org.springframework.messaging.converter.CompositeMessageConverter;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.lang.reflect.Type;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = WebSocketPresenceIntegrationTest.TestApplication.class,
        properties = {
                "spring.config.location=optional:classpath:/presence-integration.properties",
                "jwt.secret=presence-test-secret-presence-test-secret-presence-test-secret-1234",
                "jwt.expiration=3600000",
                "spring.security.oauth2.client.registration.google.client-id=test",
                "spring.security.oauth2.client.registration.google.client-secret=test"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class WebSocketPresenceIntegrationTest {

    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            JpaRepositoriesAutoConfiguration.class})
    @Import({WebSocketConfig.class, WebSocketAuthInterceptor.class, WebSocketController.class, PresenceService.class,
            SecurityConfig.class, JwtUtil.class, AIChatHistoryController.class})
    static class TestApplication {}

    @LocalServerPort
    private int port;
    @Autowired
    private JwtUtil jwtUtil;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private SimpMessagingTemplate messagingTemplate;
    @MockBean
    private UserRepository userRepository;
    @MockBean
    private UserService userService;
    @MockBean
    private OAuth2AuthenticationSuccessHandler oauthHandler;
    @MockBean
    private AIChatHistoryService historyService;

    private WebSocketStompClient client;
    private final List<StompSession> sessions = new ArrayList<>();
    private User alice;
    private User bob;
    private User outsider;

    @BeforeEach
    void setUp() {
        alice = user(1L, "alice");
        bob = user(2L, "bob");
        outsider = user(3L, "outsider");
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(userRepository.findByUsername("bob")).thenReturn(Optional.of(bob));
        when(userRepository.findByUsername("outsider")).thenReturn(Optional.of(outsider));
        when(userService.getUsersInSameTeam(alice)).thenReturn(List.of(alice, bob));
        when(userService.getUsersInSameTeam(bob)).thenReturn(List.of(alice, bob));
        when(userService.getUsersInSameTeam(outsider)).thenReturn(List.of(outsider));
        client = new WebSocketStompClient(new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient()))));
        client.setMessageConverter(new CompositeMessageConverter(List.of(
                new ByteArrayMessageConverter(), new MappingJackson2MessageConverter())));
        client.start();
    }

    @AfterEach
    void tearDown() {
        for (StompSession session : sessions) {
            if (session.isConnected()) {
                try {
                    session.disconnect();
                } catch (MessageDeliveryException ignored) {
                }
            }
        }
        if (client != null) {
            client.stop();
        }
    }

    @Test
    void deliversScopedJsonSnapshotActivityAndOfflineUpdatesOverSockJs() throws Exception {
        StompSession observer = connect("bob");
        BlockingQueue<JsonNode> bobEvents = subscribe(observer, "/user/queue/presence");
        observer.send("/app/presence.snapshot", Map.of());
        JsonNode initial = next(bobEvents, "SNAPSHOT");
        assertEquals(1, initial.get("users").size());
        assertEquals(1L, initial.get("users").get(0).get("userId").asLong());
        assertFalse(initial.get("users").get(0).get("isOnline").asBoolean());

        StompSession stranger = connect("outsider");
        BlockingQueue<JsonNode> strangerEvents = subscribe(stranger, "/user/queue/presence");
        stranger.send("/app/presence.snapshot", Map.of());
        assertTrue(next(strangerEvents, "SNAPSHOT").get("users").isEmpty());

        StompSession actor = connect("alice");
        JsonNode online = next(bobEvents, "UPDATE");
        assertTrue(online.get("users").get(0).get("isOnline").asBoolean());
        assertNotNull(Instant.parse(online.get("users").get(0).get("lastActivity").asText()));
        actor.send("/app/heartbeat", Map.of("userId", 999, "timestamp", "forged"));
        JsonNode activity = next(bobEvents, "UPDATE");
        assertEquals(1L, activity.get("users").get(0).get("userId").asLong());
        assertTrue(activity.get("revision").asLong() > online.get("revision").asLong());
        verify(userService, timeout(3000).atLeastOnce()).updateLastActivity(eq(1L), any());
        verify(userService, never()).updateLastActivity(eq(999L), any());

        actor.disconnect();
        JsonNode offline = next(bobEvents, "UPDATE");
        assertFalse(offline.get("users").get(0).get("isOnline").asBoolean());
        assertNull(strangerEvents.poll(300, TimeUnit.MILLISECONDS));
    }

    @Test
    void multipleTabsAndReconnectionReceiveFreshSessionScopedSnapshots() throws Exception {
        StompSession observer = connect("bob");
        BlockingQueue<JsonNode> events = subscribe(observer, "/user/queue/presence");
        observer.send("/app/presence.snapshot", Map.of());
        next(events, "SNAPSHOT");
        StompSession first = connect("alice");
        next(events, "UPDATE");
        StompSession second = connect("alice");
        next(events, "UPDATE");

        first.disconnect();
        assertNull(events.poll(300, TimeUnit.MILLISECONDS));
        observer.send("/app/presence.snapshot", Map.of());
        assertTrue(next(events, "SNAPSHOT").get("users").get(0).get("isOnline").asBoolean());
        second.disconnect();
        assertFalse(next(events, "UPDATE").get("users").get(0).get("isOnline").asBoolean());

        StompSession reconnected = connect("alice");
        assertTrue(next(events, "UPDATE").get("users").get(0).get("isOnline").asBoolean());
        BlockingQueue<JsonNode> newEvents = subscribe(reconnected, "/user/queue/presence");
        reconnected.send("/app/presence.snapshot", Map.of());
        JsonNode snapshot = next(newEvents, "SNAPSHOT");
        assertEquals(2L, snapshot.get("users").get(0).get("userId").asLong());
        assertNull(events.poll(300, TimeUnit.MILLISECONDS));
    }

    @Test
    void transportLossWithoutStompDisconnectMarksUserOffline() throws Exception {
        StompSession observer = connect("bob");
        BlockingQueue<JsonNode> events = subscribe(observer, "/user/queue/presence");
        observer.send("/app/presence.snapshot", Map.of());
        next(events, "SNAPSHOT");
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        SockJsClient rawClient = new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient())));
        rawClient.start();
        try {
            WebSocketSession transport = rawClient.execute(new TextWebSocketHandler() {
                @Override
                protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                    frames.add(message.getPayload());
                }
            }, handshake(), URI.create(url())).get(5, TimeUnit.SECONDS);
            transport.sendMessage(new TextMessage("CONNECT\naccept-version:1.2\nAuthorization:Bearer "
                    + jwtUtil.generateToken("alice") + "\n\n\u0000"));
            String connected = frames.poll(5, TimeUnit.SECONDS);
            assertNotNull(connected);
            assertTrue(connected.startsWith("CONNECTED\n"));
            assertTrue(connected.contains("heart-beat:10000,10000"));
            assertTrue(next(events, "UPDATE").get("users").get(0).get("isOnline").asBoolean());
            transport.close(CloseStatus.NORMAL);
            JsonNode offline = events.poll(10, TimeUnit.SECONDS);
            assertNotNull(offline);
            assertFalse(offline.get("users").get(0).get("isOnline").asBoolean());
        } finally {
            rawClient.stop();
        }
    }

    @Test
    void preservesLegacyChatAndNotificationUserDestinations() throws Exception {
        StompSession bobSession = connect("bob");
        BlockingQueue<JsonNode> chat = subscribe(bobSession, "/user/2/queue/messages");
        BlockingQueue<JsonNode> notifications = subscribe(bobSession, "/user/2/queue/notifications");
        BlockingQueue<JsonNode> presence = subscribe(bobSession, "/user/queue/presence");
        bobSession.send("/app/presence.snapshot", Map.of());
        next(presence, "SNAPSHOT");
        messagingTemplate.convertAndSendToUser("2", "/queue/messages", Map.of("content", "chat preserved"));
        messagingTemplate.convertAndSendToUser("2", "/queue/notifications", Map.of("type", "UNREAD_COUNT", "count", 2));
        assertEquals("chat preserved", chat.poll(5, TimeUnit.SECONDS).get("content").asText());
        assertEquals(2, notifications.poll(5, TimeUnit.SECONDS).get("count").asInt());
    }

    @Test
    void rejectsMissingAndInvalidConnectTokens() throws InterruptedException {
        for (String token : new String[]{null, "invalid"}) {
            StompHeaders headers = new StompHeaders();
            if (token != null) {
                headers.add("Authorization", "Bearer " + token);
            }
            ErrorHandler handler = new ErrorHandler();
            CompletableFuture<StompSession> connection = client.connectAsync(url(), handshake(), headers, handler);
            StompHeaders error = handler.errors.poll(5, TimeUnit.SECONDS);
            assertNotNull(error, "Unauthenticated CONNECT must receive a STOMP ERROR: " + handler.failures);
            assertNotNull(error.getFirst("message"));
            assertFalse(connection.isDone() && !connection.isCompletedExceptionally());
            connection.cancel(true);
        }
        verifyNoInteractions(userService);
    }

    @Test
    void rejectsUnauthorizedSubscriptionsAndDirectBrokerSendsOverSockJs() throws Exception {
        for (String destination : new String[]{"/user/2/queue/presence", "/queue/**", "/queue/presence"}) {
            ErrorHandler handler = new ErrorHandler();
            StompSession session = connect("alice", handler);
            if (destination.equals("/queue/presence")) {
                session.send(destination, Map.of("userId", 2, "isOnline", true));
            } else {
                subscribe(session, destination);
            }
            assertNotNull(handler.errors.poll(5, TimeUnit.SECONDS), destination + ": " + handler.failures);
        }
    }

    @Test
    void retainsHttpJwtOAuthAiHistoryAndSockJsSecurityRules() {
        assertEquals(HttpStatus.OK, rest.getForEntity("/ws/info", String.class).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, rest.getForEntity("/api/ai/conversations", String.class).getStatusCode());
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwtUtil.generateToken("alice"));
        assertEquals(HttpStatus.OK, rest.exchange("/api/ai/conversations", HttpMethod.GET,
                new HttpEntity<>(headers), String.class).getStatusCode());
        assertNotEquals(HttpStatus.OK, rest.getForEntity("/socket.io/?EIO=4&transport=polling", String.class).getStatusCode());
        ResponseEntity<String> oauth = rest.getForEntity("/oauth2/authorization/google", String.class);
        assertEquals(HttpStatus.FOUND, oauth.getStatusCode());
        assertTrue(oauth.getHeaders().getLocation().toString().startsWith("https://accounts.google.com/"));
    }

    private StompSession connect(String username) throws Exception {
        return connect(username, new StompSessionHandlerAdapter() {});
    }

    private StompSession connect(String username, StompSessionHandler handler) throws Exception {
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + jwtUtil.generateToken(username));
        StompSession session = client.connectAsync(url(), handshake(), headers, handler)
                .get(5, TimeUnit.SECONDS);
        sessions.add(session);
        return session;
    }

    private BlockingQueue<JsonNode> subscribe(StompSession session, String destination) {
        BlockingQueue<JsonNode> events = new LinkedBlockingQueue<>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return JsonNode.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                events.add((JsonNode) payload);
            }
        });
        return events;
    }

    private JsonNode next(BlockingQueue<JsonNode> events, String type) throws InterruptedException {
        JsonNode event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(event, "Expected " + type);
        assertEquals(type, event.get("type").asText());
        assertTrue(event.has("revision"));
        return event;
    }

    private String url() {
        return "http://localhost:" + port + "/ws";
    }

    private WebSocketHttpHeaders handshake() {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("http://localhost:3000");
        return headers;
    }

    private User user(Long id, String username) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setRole(User.Role.ROLE_USER);
        return user;
    }

    private static class ErrorHandler extends StompSessionHandlerAdapter {
        private final BlockingQueue<StompHeaders> errors = new LinkedBlockingQueue<>();
        private final BlockingQueue<Throwable> failures = new LinkedBlockingQueue<>();

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            errors.add(headers);
        }

        @Override
        public void handleException(StompSession session, StompCommand command, StompHeaders headers,
                                    byte[] payload, Throwable exception) {
            failures.add(exception);
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            failures.add(exception);
        }
    }
}
