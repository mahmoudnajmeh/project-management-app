package com.example.project_management_app.config;

import com.example.project_management_app.security.WebSocketAuthInterceptor;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.UserRepository;
import com.example.project_management_app.util.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WebSocketAuthInterceptorTest {

    @Mock
    private UserRepository userRepository;

    @InjectMocks
    private WebSocketAuthInterceptor interceptor;

    private JwtUtil jwtUtil;
    private User user;

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secret", "presence-test-secret-presence-test-secret-presence-test-secret-1234");
        ReflectionTestUtils.setField(jwtUtil, "expiration", 3600000L);
        ReflectionTestUtils.setField(interceptor, "jwtUtil", jwtUtil);
        user = new User();
        user.setId(7L);
        user.setUsername("alice");
        user.setRole(User.Role.ROLE_USER);
    }

    @Test
    void authenticatesJwtWithStableUserDestinationNameWithoutLeakingSecurityContext() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        Authentication previous = SecurityContextHolder.getContext().getAuthentication();
        StompHeaderAccessor headers = connect("Bearer " + jwtUtil.generateToken("alice"));
        headers.setNativeHeader("userId", "999");
        interceptor.preSend(message(headers), null);

        Authentication principal = (Authentication) headers.getUser();
        assertNotNull(principal);
        assertSame(user, principal.getPrincipal());
        assertEquals("7", principal.getName());
        assertTrue(principal.isAuthenticated());
        assertSame(previous, SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void rejectsMissingMalformedAndExpiredJwt() {
        String valid = jwtUtil.generateToken("alice");
        ReflectionTestUtils.setField(jwtUtil, "expiration", -1000L);
        String expired = jwtUtil.generateToken("alice");
        for (String token : new String[]{null, "Basic " + valid, "Bearer invalid", "Bearer " + expired}) {
            assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message(connect(token)), null));
        }
        verifyNoInteractions(userRepository);
    }

    @Test
    void rejectsJwtForDeletedUser() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.empty());
        assertThrows(AccessDeniedException.class, () -> interceptor.preSend(
                message(connect("Bearer " + jwtUtil.generateToken("alice"))), null));
    }

    @Test
    void requiresAuthenticationForSubscribeAndSend() {
        for (StompCommand command : new StompCommand[]{StompCommand.SUBSCRIBE, StompCommand.SEND}) {
            StompHeaderAccessor headers = StompHeaderAccessor.create(command);
            headers.setDestination(command == StompCommand.SEND ? "/app/heartbeat" : "/user/queue/presence");
            assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message(headers), null));
        }
    }

    @Test
    void rejectsOtherUsersWildcardAndPhysicalQueueSubscriptions() {
        Authentication principal = authenticated();
        for (String destination : new String[]{"/user/8/queue/presence", "/queue/presence", "/queue/**",
                "/queue/presence-usersecret", "/user/**", "/user/queue/*", "/topic/presence"}) {
            StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            headers.setUser(principal);
            headers.setDestination(destination);
            assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message(headers), null), destination);
        }
    }

    @Test
    void preservesPrivateChatNotificationsAndOwnLegacySubscriptions() {
        Authentication principal = authenticated();
        for (String queue : new String[]{"messages", "typing", "read", "notifications", "errors", "presence"}) {
            for (String prefix : new String[]{"/user/queue/", "/user/7/queue/"}) {
                StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
                headers.setUser(principal);
                headers.setDestination(prefix + queue);
                assertNotNull(interceptor.preSend(message(headers), null));
                assertEquals("/user/queue/" + queue, headers.getDestination());
            }
        }
    }

    @Test
    void preventsBrokerMessageForgeryAndPreservesApplicationSends() {
        Authentication principal = authenticated();
        for (String destination : new String[]{"/queue/presence", "/user/8/queue/presence", "/topic/presence"}) {
            StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SEND);
            headers.setUser(principal);
            headers.setDestination(destination);
            assertThrows(AccessDeniedException.class, () -> interceptor.preSend(message(headers), null));
        }
        for (String destination : new String[]{"/app/chat.send", "/app/chat.typing", "/app/chat.read",
                "/app/heartbeat", "/app/ping", "/app/presence.snapshot"}) {
            StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.SEND);
            headers.setUser(principal);
            headers.setDestination(destination);
            assertNotNull(interceptor.preSend(message(headers), null));
        }
    }

    private Authentication authenticated() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        StompHeaderAccessor headers = connect("Bearer " + jwtUtil.generateToken("alice"));
        interceptor.preSend(message(headers), null);
        return (Authentication) headers.getUser();
    }

    private StompHeaderAccessor connect(String authorization) {
        StompHeaderAccessor headers = StompHeaderAccessor.create(StompCommand.CONNECT);
        if (authorization != null) {
            headers.setNativeHeader("Authorization", authorization);
        }
        return headers;
    }

    private Message<byte[]> message(StompHeaderAccessor headers) {
        headers.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }
}
