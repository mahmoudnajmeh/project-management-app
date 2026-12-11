package com.example.project_management_app.config;

import com.example.project_management_app.dto.ChatMessage;
import com.example.project_management_app.entity.Message;
import com.example.project_management_app.entity.Notification;
import com.example.project_management_app.repository.MessageRepository;
import com.example.project_management_app.repository.NotificationRepository;
import com.example.project_management_app.repository.UserRepository;
import com.example.project_management_app.service.ChatService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.lang.reflect.Type;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:chat_read_status;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.kafka.listener.auto-startup=false"
})
@ActiveProfiles("test")
class ChatReadStatusIntegrationTest {
    @Autowired private TestRestTemplate http;
    @Autowired private MessageRepository messages;
    @Autowired private NotificationRepository notifications;
    @Autowired private UserRepository users;
    @Autowired private ChatService chatService;
    @Autowired private PlatformTransactionManager transactionManager;
    @LocalServerPort private int port;

    private WebSocketStompClient client;
    private final List<StompSession> sessions = new ArrayList<>();
    private Account sender;
    private Account recipient;
    private Account other;

    private record Account(long id, String token) {}
    private record Events(BlockingQueue<JsonNode> queue, List<JsonNode> history) {}
    private record Connection(StompSession session, Events messages, Events notifications, Events reads, Events presence) {}

    @BeforeEach
    void startClients() {
        http.getRestTemplate().setRequestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory());
        sender = register();
        recipient = register();
        other = register();
        client = new WebSocketStompClient(new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient()))));
        client.setMessageConverter(new MappingJackson2MessageConverter());
        client.start();
    }

    @AfterEach
    void stopClients() {
        for (StompSession session : sessions) {
            if (session.isConnected()) session.disconnect();
        }
        client.stop();
    }

    @ParameterizedTest
    @ValueSource(strings = {"closed", "other-conversation", "background"})
    void messagesRemainUnreadAndNotifyWhenTheSenderConversationIsNotForeground(String state) throws Exception {
        Connection sending = connect(sender);
        Connection receiving = connect(recipient);
        if (state.equals("other-conversation")) {
            view(receiving, other.id(), true);
        } else if (state.equals("background")) {
            view(receiving, sender.id(), true);
            receiving.session().send("/app/chat.view", Map.of("receiverId", sender.id(), "active", false));
            barrier(receiving);
        }
        send(sending, "Unread " + state);
        JsonNode delivered = next(receiving.messages(), "CHAT");
        assertFalse(delivered.path("read").asBoolean());
        assertFalse(messages.findById(delivered.path("id").asLong()).orElseThrow().isRead());
        JsonNode alert = next(receiving.notifications(), "NOTIFICATION");
        assertEquals(sender.id(), alert.path("senderId").asLong());
        assertEquals(recipient.id(), alert.path("receiverId").asLong());
        assertEquals(delivered.path("id"), alert.path("id"));
        assertEquals(1, next(receiving.notifications(), "UNREAD_COUNT").path("count").asLong());
        assertEquals(1L, messages.countByReceiver_IdAndReadFalse(recipient.id()));
        assertEquals(state.equals("background") ? 1 : 0, sending.reads().history().size());
    }

    @Test
    void openingConversationClearsAlertsAndIncomingForegroundMessagesArePersistedReadWithoutNewAlerts() throws Exception {
        Connection sending = connect(sender);
        Connection receiving = connect(recipient);
        send(sending, "Before opening");
        JsonNode unread = next(receiving.messages(), "CHAT");
        next(receiving.notifications(), "NOTIFICATION");
        next(receiving.notifications(), "UNREAD_COUNT");
        Notification related = notification(recipient, sender, "MESSAGE");

        view(receiving, sender.id(), true);
        assertEquals(0, next(receiving.notifications(), "UNREAD_COUNT").path("count").asLong());
        assertTrue(next(sending.reads(), "READ_RECEIPT").path("read").asBoolean());
        assertTrue(messages.findById(unread.path("id").asLong()).orElseThrow().isRead());
        assertTrue(notifications.findById(related.getId()).orElseThrow().isRead());
        assertEquals(0, next(receiving.notifications(), "UNREAD_COUNT_UPDATE").path("unreadCount").asLong());

        Thread.sleep(1100);
        send(sending, "Visible conversation");
        JsonNode delivered = next(receiving.messages(), "CHAT");
        assertTrue(delivered.path("read").asBoolean());
        assertTrue(messages.findById(delivered.path("id").asLong()).orElseThrow().isRead());
        JsonNode receipt = next(sending.reads(), "READ_RECEIPT");
        assertEquals(recipient.id(), receipt.path("senderId").asLong());
        assertEquals(sender.id(), receipt.path("receiverId").asLong());
        assertEquals(0, next(receiving.notifications(), "UNREAD_COUNT").path("count").asLong());
        assertEquals(1, receiving.notifications().history().stream()
                .filter(event -> event.path("type").asText().equals("NOTIFICATION")).count());
        assertEquals(0L, messages.countByReceiver_IdAndReadFalse(recipient.id()));
        var refreshed = request(HttpMethod.GET, "/api/chat/conversation/" + recipient.id() + "/" + sender.id(), recipient.token());
        assertEquals(HttpStatus.OK, refreshed.getStatusCode());
        assertEquals(2, refreshed.getBody().size());
        refreshed.getBody().forEach(message -> assertTrue(message.path("read").asBoolean()));
    }

    @Test
    void restReadAcknowledgmentClearsOnlyOwnedConversationMessagesAndNotifications() {
        Message matching = message(sender, recipient);
        Message otherConversation = message(other, recipient);
        Message reverseDirection = message(recipient, sender);
        Notification related = notification(recipient, sender, "MESSAGE");
        Notification unrelated = notification(recipient, sender, "PROJECT");
        Notification otherSender = notification(recipient, other, "MESSAGE");
        Notification otherOwner = notification(other, sender, "MESSAGE");
        String path = "/api/chat/read/" + recipient.id() + "/" + sender.id();
        assertEquals(HttpStatus.UNAUTHORIZED, request(HttpMethod.POST, path, null).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, request(HttpMethod.POST, path, other.token()).getStatusCode());
        assertFalse(messages.findById(matching.getId()).orElseThrow().isRead());
        assertEquals(HttpStatus.FORBIDDEN, request(HttpMethod.GET,
                "/api/chat/conversation/" + sender.id() + "/" + recipient.id(), other.token()).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, request(HttpMethod.GET,
                "/api/chat/unread/" + recipient.id(), other.token()).getStatusCode());
        assertEquals(HttpStatus.OK, request(HttpMethod.POST, path, recipient.token()).getStatusCode());
        assertTrue(messages.findById(matching.getId()).orElseThrow().isRead());
        assertFalse(messages.findById(otherConversation.getId()).orElseThrow().isRead());
        assertFalse(messages.findById(reverseDirection.getId()).orElseThrow().isRead());
        assertTrue(notifications.findById(related.getId()).orElseThrow().isRead());
        for (Notification retained : List.of(unrelated, otherSender, otherOwner)) {
            assertFalse(notifications.findById(retained.getId()).orElseThrow().isRead());
        }
        assertEquals(1L, messages.countByReceiver_IdAndReadFalse(recipient.id()));
    }

    @Test
    void rolledBackMessagesDoNotGenerateNotificationsOrUnreadBadges() throws Exception {
        Connection receiving = connect(recipient);
        ChatMessage message = new ChatMessage(ChatMessage.MessageType.CHAT, "Rolled back", sender.id(), "Sender");
        message.setReceiverId(recipient.id());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            chatService.saveMessage(message);
            status.setRollbackOnly();
        });
        barrier(receiving);
        assertEquals(0L, messages.countByReceiver_IdAndReadFalse(recipient.id()));
        assertTrue(receiving.notifications().history().isEmpty());
    }

    private Message message(Account from, Account to) {
        return messages.saveAndFlush(new Message("Message", users.findById(from.id()).orElseThrow(),
                users.findById(to.id()).orElseThrow(), Message.MessageType.CHAT));
    }

    private Notification notification(Account owner, Account from, String entityType) {
        return notifications.saveAndFlush(new Notification(users.findById(owner.id()).orElseThrow(), "Notification",
                "NOTIFICATION", 1L, entityType, from.id(), "Sender"));
    }

    private void send(Connection sending, String content) {
        sending.session().send("/app/chat.send", Map.of("type", "CHAT", "content", content,
                "senderId", other.id(), "receiverId", recipient.id(), "read", true));
    }

    private void view(Connection receiving, long peerId, boolean active) throws Exception {
        receiving.session().send("/app/chat.view", Map.of("receiverId", peerId, "active", active));
        JsonNode cleared = next(receiving.notifications(), "CONVERSATION_READ");
        assertEquals(peerId, cleared.path("senderId").asLong());
        assertEquals(recipient.id(), cleared.path("receiverId").asLong());
    }

    private Connection connect(Account account) throws Exception {
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + account.token());
        WebSocketHttpHeaders handshake = new WebSocketHttpHeaders();
        handshake.setOrigin("http://localhost:3000");
        StompSession session = client.connectAsync("http://localhost:" + port + "/ws", handshake, headers,
                new StompSessionHandlerAdapter() {}).get(5, TimeUnit.SECONDS);
        sessions.add(session);
        Connection connection = new Connection(session, subscribe(session, "messages"), subscribe(session, "notifications"),
                subscribe(session, "read"), subscribe(session, "presence"));
        barrier(connection);
        return connection;
    }

    private void barrier(Connection connection) throws Exception {
        connection.session().send("/app/presence.snapshot", Map.of());
        next(connection.presence(), "SNAPSHOT");
    }

    private Events subscribe(StompSession session, String queue) {
        Events events = new Events(new LinkedBlockingQueue<>(), new CopyOnWriteArrayList<>());
        session.subscribe("/user/queue/" + queue, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) { return JsonNode.class; }
            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                JsonNode event = (JsonNode) payload;
                events.history().add(event);
                events.queue().add(event);
            }
        });
        return events;
    }

    private JsonNode next(Events events, String type) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            JsonNode event = events.queue().poll(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (event == null) break;
            if (type.equals(event.path("type").asText())) return event;
        }
        fail("Expected " + type + "; received " + events.history());
        return null;
    }

    private Account register() {
        String username = "chat-" + UUID.randomUUID();
        var registration = http.postForEntity("/api/auth/register", Map.of("username", username,
                "email", username + "@example.test", "password", "ChatTestPass1!", "firstName", "Chat", "lastName", "Test"), JsonNode.class);
        assertEquals(HttpStatus.OK, registration.getStatusCode());
        var login = http.postForEntity("/api/auth/login", Map.of("username", username, "password", "ChatTestPass1!"), JsonNode.class);
        assertEquals(HttpStatus.OK, login.getStatusCode());
        return new Account(registration.getBody().path("id").asLong(), login.getBody().path("token").asText());
    }

    private ResponseEntity<JsonNode> request(HttpMethod method, String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) headers.setBearerAuth(token);
        return http.exchange(path, method, new HttpEntity<>(headers), JsonNode.class);
    }
}
