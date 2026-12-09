package com.example.project_management_app.security;

import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.UserRepository;
import com.example.project_management_app.util.JwtUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Authenticates STOMP connections using bearer tokens and the persisted user
 * role. Restricts subscriptions to supported private queues and client sends
 * to application destinations while retaining legacy user-queue URL support.
 */
@Component
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    /**
     * Records STOMP authentication successes and rejected connection attempts.
     */
    private static final Logger logger = LoggerFactory.getLogger(WebSocketAuthInterceptor.class);

    /**
     * Names of private queues to which an authenticated user may subscribe.
     */
    private static final Set<String> USER_QUEUES = Set.of("messages", "typing", "read", "notifications", "errors", "presence");

    /**
     * Validates connection tokens and extracts their subject usernames.
     */
    @Autowired
    private JwtUtil jwtUtil;

    /**
     * Resolves authenticated usernames to persisted users, identifiers, and roles.
     */
    @Autowired
    private UserRepository userRepository;

    /**
     * Authenticates CONNECT frames and validates SEND and SUBSCRIBE destinations.
     * Normalizes legacy private queue destinations for the authenticated user.
     * Messages without STOMP headers pass through unchanged.
     *
     * @param message the inbound message to authenticate or authorize
     * @param channel the channel receiving the message
     * @return the original message with any authentication or destination header updates
     * @throws AccessDeniedException if authentication or destination access is rejected
     */
    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        if (accessor == null) {
            return message;
        }

        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            String token = extractToken(accessor);

            if (token != null && jwtUtil.validateToken(token)) {
                try {
                    String username = jwtUtil.extractUsername(token);
                    User user = userRepository.findByUsername(username)
                            .orElseThrow(() -> new RuntimeException("User not found"));

                    UsernamePasswordAuthenticationToken authentication =
                            new UsernamePasswordAuthenticationToken(
                                    user,
                                    null,
                                    Collections.singletonList(new SimpleGrantedAuthority(user.getRole().name()))
                            ) {
                                /**
                                 * Uses the persisted user identifier as the STOMP principal name so user
                                 * destinations resolve by account ID.
                                 *
                                 * @return the authenticated user identifier as a string
                                 */
                                @Override
                                public String getName() {
                                    return user.getId().toString();
                                }
                            };

                    accessor.setUser(authentication);
                    logger.debug("WebSocket authentication successful for user: {}", username);

                } catch (Exception e) {
                    logger.error("WebSocket authentication failed: {}", e.getMessage());
                    throw new AccessDeniedException("WebSocket authentication failed", e);
                }
            } else {
                logger.warn("WebSocket connection rejected: invalid or missing token");
                throw new AccessDeniedException("Invalid or missing WebSocket token");
            }
        }

        if (StompCommand.SUBSCRIBE.equals(accessor.getCommand()) || StompCommand.SEND.equals(accessor.getCommand())) {
            if (!(accessor.getUser() instanceof Authentication authentication)
                    || !authentication.isAuthenticated() || !(authentication.getPrincipal() instanceof User user)) {
                throw new AccessDeniedException("WebSocket authentication required");
            }

            String destination = accessor.getDestination();
            if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
                String legacyPrefix = "/user/" + user.getId() + "/queue/";
                if (destination != null && destination.startsWith(legacyPrefix)) {
                    destination = "/user/queue/" + destination.substring(legacyPrefix.length());
                    accessor.setDestination(destination);
                }
                if (destination == null || !destination.startsWith("/user/queue/")
                        || !USER_QUEUES.contains(destination.substring("/user/queue/".length()))) {
                    throw new AccessDeniedException("Subscription not allowed");
                }
            } else if (destination == null || !destination.startsWith("/app/")) {
                throw new AccessDeniedException("Client messages must use application destinations");
            }
        }
        return message;
    }

    /**
     * Extracts a token from the first native STOMP Authorization header.
     *
     * @param accessor the STOMP headers to inspect
     * @return the bearer token, or {@code null} when the header is missing or unsupported
     */
    private String extractToken(StompHeaderAccessor accessor) {
        List<String> authHeaders = accessor.getNativeHeader("Authorization");
        if (authHeaders != null && !authHeaders.isEmpty()) {
            String authHeader = authHeaders.get(0);
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                return authHeader.substring(7);
            }
        }
        return null;
    }
}
