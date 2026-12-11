package com.example.project_management_app.service;

import com.example.project_management_app.dto.PresenceMessage;
import com.example.project_management_app.entity.User;

import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class PresenceService {

    private final UserService userService;
    private final SimpMessagingTemplate messagingTemplate;
    private final Map<String, User> sessions = new HashMap<>();
    private final Map<Long, Set<String>> userSessions = new HashMap<>();
    private final Map<String, ConversationView> conversationViews = new HashMap<>();
    private Clock clock = Clock.systemUTC();
    private long revision;

    private record ConversationView(Long peerId, Instant expiresAt) {}

    public PresenceService(UserService userService, SimpMessagingTemplate messagingTemplate) {
        this.userService = userService;
        this.messagingTemplate = messagingTemplate;
    }

    @EventListener
    public void onConnected(SessionConnectedEvent event) {
        connected(SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders()), event.getUser());
    }

    @EventListener
    public void onDisconnected(SessionDisconnectEvent event) {
        disconnected(event.getSessionId());
    }

    public synchronized void connected(String sessionId, Principal principal) {
        User user = authenticatedUser(principal);
        if (sessionId == null || sessions.containsKey(sessionId)) {
            return;
        }
        sessions.put(sessionId, user);
        userSessions.computeIfAbsent(user.getId(), ignored -> new HashSet<>()).add(sessionId);
        publishActivity(user, true);
    }

    public synchronized void disconnected(String sessionId) {
        conversationViews.remove(sessionId);
        User user = sessions.remove(sessionId);
        if (user == null) {
            return;
        }
        Set<String> remainingSessions = userSessions.get(user.getId());
        remainingSessions.remove(sessionId);
        if (remainingSessions.isEmpty()) {
            userSessions.remove(user.getId());
            publishActivity(user, false);
        }
    }

    public synchronized boolean viewConversation(String sessionId, Principal principal, Long peerId, boolean active) {
        User user = authenticatedUser(principal);
        User sessionUser = sessions.get(sessionId);
        if (sessionUser == null || !sessionUser.getId().equals(user.getId())) {
            throw new AccessDeniedException("Conversation view requires the authenticated WebSocket session");
        }
        if (!active) {
            conversationViews.remove(sessionId);
            return false;
        }
        if (peerId == null || peerId <= 0) {
            throw new IllegalArgumentException("Conversation receiver is required");
        }
        Instant now = clock.instant();
        ConversationView previous = conversationViews.put(sessionId, new ConversationView(peerId, now.plusSeconds(45)));
        return previous == null || !previous.peerId().equals(peerId) || !previous.expiresAt().isAfter(now);
    }

    public synchronized boolean isViewingConversation(Long userId, Long peerId) {
        Instant now = clock.instant();
        conversationViews.values().removeIf(view -> !view.expiresAt().isAfter(now));
        return userSessions.getOrDefault(userId, Set.of()).stream()
                .map(conversationViews::get)
                .anyMatch(view -> view != null && view.peerId().equals(peerId));
    }

    public synchronized void activity(Principal principal) {
        User user = authenticatedUser(principal);
        if (userSessions.containsKey(user.getId())) {
            publishActivity(user, true);
        }
    }

    public synchronized PresenceMessage snapshot(Principal principal) {
        User user = authenticatedUser(principal);
        List<PresenceMessage.UserPresence> peers = userService.getUsersInSameTeam(user).stream()
                .filter(peer -> !peer.getId().equals(user.getId()))
                .map(peer -> presence(peer, userSessions.containsKey(peer.getId()), peer.getLastActivity()))
                .toList();
        return new PresenceMessage("SNAPSHOT", revision, peers);
    }

    private void publishActivity(User user, boolean online) {
        LocalDateTime now = LocalDateTime.now();
        userService.updateLastActivity(user.getId(), now);
        PresenceMessage message = new PresenceMessage("UPDATE", ++revision, List.of(presence(user, online, now)));
        userService.getUsersInSameTeam(user).stream()
                .filter(peer -> !peer.getId().equals(user.getId()))
                .forEach(peer -> messagingTemplate.convertAndSendToUser(peer.getId().toString(), "/queue/presence", message));
    }

    private PresenceMessage.UserPresence presence(User user, boolean online, LocalDateTime lastActivity) {
        return new PresenceMessage.UserPresence(user.getId(), online,
                lastActivity == null ? null : lastActivity.atZone(ZoneId.systemDefault()).toInstant().toString());
    }

    private User authenticatedUser(Principal principal) {
        if (principal instanceof Authentication authentication && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof User user) {
            return user;
        }
        throw new AccessDeniedException("WebSocket authentication required");
    }
}
