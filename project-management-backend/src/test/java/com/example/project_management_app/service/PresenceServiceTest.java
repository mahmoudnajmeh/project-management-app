package com.example.project_management_app.service;

import com.example.project_management_app.dto.PresenceMessage;
import com.example.project_management_app.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.security.Principal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PresenceServiceTest {

    @Mock
    private UserService userService;
    @Mock
    private SimpMessagingTemplate messagingTemplate;
    @InjectMocks
    private PresenceService presenceService;

    private User alice;
    private User bob;
    private Principal alicePrincipal;
    private Principal bobPrincipal;

    @BeforeEach
    void setUp() {
        alice = user(1L, "alice");
        bob = user(2L, "bob");
        alicePrincipal = new UsernamePasswordAuthenticationToken(alice, null, List.of());
        bobPrincipal = new UsernamePasswordAuthenticationToken(bob, null, List.of());
    }

    @Test
    void broadcastsOnlyToCurrentTeammatesAndPersistsServerActivity() {
        when(userService.getUsersInSameTeam(alice)).thenReturn(List.of(alice, bob));
        presenceService.connected("alice-1", alicePrincipal);
        ArgumentCaptor<PresenceMessage> payload = ArgumentCaptor.forClass(PresenceMessage.class);
        verify(messagingTemplate).convertAndSendToUser(eq("2"), eq("/queue/presence"), payload.capture());
        verifyNoMoreInteractions(messagingTemplate);
        PresenceMessage update = payload.getValue();
        assertEquals("UPDATE", update.type());
        assertEquals(1L, update.users().getFirst().userId());
        assertTrue(update.users().getFirst().isOnline());
        assertNotNull(Instant.parse(update.users().getFirst().lastActivity()));
        verify(userService).updateLastActivity(eq(1L), any(LocalDateTime.class));
    }

    @Test
    void staysOnlineUntilFinalSessionDisconnectAndIgnoresDuplicateEvents() {
        when(userService.getUsersInSameTeam(alice)).thenReturn(List.of(bob));
        when(userService.getUsersInSameTeam(bob)).thenReturn(List.of(alice));
        presenceService.connected("tab-1", alicePrincipal);
        presenceService.connected("tab-1", alicePrincipal);
        presenceService.connected("tab-2", alicePrincipal);
        clearInvocations(messagingTemplate, userService);

        presenceService.disconnected("tab-1");
        presenceService.disconnected("tab-1");
        assertTrue(presenceService.snapshot(bobPrincipal).users().getFirst().isOnline());
        verifyNoInteractions(messagingTemplate);
        verify(userService, never()).updateLastActivity(anyLong(), any(LocalDateTime.class));

        presenceService.disconnected("tab-2");
        presenceService.disconnected("tab-2");
        ArgumentCaptor<PresenceMessage> payload = ArgumentCaptor.forClass(PresenceMessage.class);
        verify(messagingTemplate).convertAndSendToUser(eq("2"), eq("/queue/presence"), payload.capture());
        assertFalse(payload.getValue().users().getFirst().isOnline());
        assertFalse(presenceService.snapshot(bobPrincipal).users().getFirst().isOnline());
        verify(userService, times(1)).updateLastActivity(eq(1L), any(LocalDateTime.class));
    }

    @Test
    void reconnectsWithoutAnOldDisconnectTakingNewSessionOffline() {
        when(userService.getUsersInSameTeam(alice)).thenReturn(List.of(bob));
        when(userService.getUsersInSameTeam(bob)).thenReturn(List.of(alice));
        presenceService.connected("old", alicePrincipal);
        presenceService.disconnected("old");
        long offlineRevision = presenceService.snapshot(bobPrincipal).revision();
        presenceService.connected("new", alicePrincipal);
        presenceService.disconnected("old");
        PresenceMessage snapshot = presenceService.snapshot(bobPrincipal);
        assertTrue(snapshot.users().getFirst().isOnline());
        assertTrue(snapshot.revision() > offlineRevision);
    }

    @Test
    void snapshotContainsOnlyTeammatesWithOnlineAndOfflineStatuses() {
        User offlinePeer = user(3L, "offline");
        offlinePeer.setLastActivity(null);
        when(userService.getUsersInSameTeam(alice)).thenReturn(List.of(alice, bob, offlinePeer));
        when(userService.getUsersInSameTeam(bob)).thenReturn(List.of(alice));
        presenceService.connected("bob-1", bobPrincipal);
        PresenceMessage snapshot = presenceService.snapshot(alicePrincipal);
        assertEquals("SNAPSHOT", snapshot.type());
        assertEquals(List.of(2L, 3L), snapshot.users().stream().map(PresenceMessage.UserPresence::userId).toList());
        assertTrue(snapshot.users().getFirst().isOnline());
        assertFalse(snapshot.users().getLast().isOnline());
        assertNull(snapshot.users().getLast().lastActivity());
    }

    @Test
    void heartbeatUpdatesOnlyAuthenticatedConnectedUserAndRechecksMembership() {
        when(userService.getUsersInSameTeam(alice)).thenReturn(List.of(bob), List.of());
        presenceService.connected("alice", alicePrincipal);
        clearInvocations(messagingTemplate, userService);
        presenceService.activity(alicePrincipal);
        verify(userService).updateLastActivity(eq(1L), any(LocalDateTime.class));
        verifyNoInteractions(messagingTemplate);
        presenceService.activity(bobPrincipal);
        verify(userService, times(1)).updateLastActivity(eq(1L), any(LocalDateTime.class));
        verify(userService, never()).updateLastActivity(eq(2L), any(LocalDateTime.class));
    }

    @Test
    void rejectsUnauthenticatedPresenceOperations() {
        assertThrows(AccessDeniedException.class, () -> presenceService.connected("bad", null));
        assertThrows(AccessDeniedException.class, () -> presenceService.snapshot(null));
        assertThrows(AccessDeniedException.class, () -> presenceService.activity(null));
        assertThrows(AccessDeniedException.class, () -> presenceService.snapshot(
                new UsernamePasswordAuthenticationToken(alice, null)));
        verifyNoInteractions(userService, messagingTemplate);
    }

    private User user(Long id, String username) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setRole(User.Role.ROLE_USER);
        user.setLastActivity(LocalDateTime.of(2026, 11, 18, 9, 0));
        return user;
    }

    @Test
    void foregroundConversationIsSessionScopedAndBackgroundOrSwitchRestoresNotifications() {
        presenceService.connected("tab", bobPrincipal);
        assertTrue(presenceService.viewConversation("tab", bobPrincipal, alice.getId(), true));
        assertTrue(presenceService.isViewingConversation(bob.getId(), alice.getId()));
        assertFalse(presenceService.isViewingConversation(alice.getId(), bob.getId()));
        assertFalse(presenceService.viewConversation("tab", bobPrincipal, alice.getId(), true));
        assertTrue(presenceService.viewConversation("tab", bobPrincipal, 3L, true));
        assertFalse(presenceService.isViewingConversation(bob.getId(), alice.getId()));
        presenceService.viewConversation("tab", bobPrincipal, null, false);
        assertFalse(presenceService.isViewingConversation(bob.getId(), 3L));
    }

    @Test
    void activeConversationSurvivesAnotherTabClosingButNotItsOwnDisconnect() {
        presenceService.connected("foreground", bobPrincipal);
        presenceService.connected("other-tab", bobPrincipal);
        presenceService.viewConversation("foreground", bobPrincipal, alice.getId(), true);
        presenceService.viewConversation("other-tab", bobPrincipal, 3L, true);
        presenceService.disconnected("other-tab");
        assertTrue(presenceService.isViewingConversation(bob.getId(), alice.getId()));
        presenceService.disconnected("foreground");
        assertFalse(presenceService.isViewingConversation(bob.getId(), alice.getId()));
        presenceService.connected("reconnected", bobPrincipal);
        assertFalse(presenceService.isViewingConversation(bob.getId(), alice.getId()));
    }

    @Test
    void conversationLeaseExpiresAndGenericHeartbeatsDoNotRenewIt() {
        Instant start = Instant.parse("2026-12-10T12:00:00Z");
        org.springframework.test.util.ReflectionTestUtils.setField(presenceService, "clock",
                java.time.Clock.fixed(start, java.time.ZoneOffset.UTC));
        presenceService.connected("tab", bobPrincipal);
        presenceService.viewConversation("tab", bobPrincipal, alice.getId(), true);
        org.springframework.test.util.ReflectionTestUtils.setField(presenceService, "clock",
                java.time.Clock.fixed(start.plusSeconds(45), java.time.ZoneOffset.UTC));
        presenceService.activity(bobPrincipal);
        assertFalse(presenceService.isViewingConversation(bob.getId(), alice.getId()));
        assertTrue(presenceService.viewConversation("tab", bobPrincipal, alice.getId(), true));
        assertTrue(presenceService.isViewingConversation(bob.getId(), alice.getId()));
    }

    @Test
    void conversationStateCannotBeSetWithoutAuthenticationOrUsingAnotherUsersSession() {
        presenceService.connected("bob-tab", bobPrincipal);
        assertThrows(AccessDeniedException.class,
                () -> presenceService.viewConversation("bob-tab", alicePrincipal, bob.getId(), true));
        assertThrows(AccessDeniedException.class,
                () -> presenceService.viewConversation("bob-tab", null, alice.getId(), true));
        assertThrows(AccessDeniedException.class,
                () -> presenceService.viewConversation("unknown", bobPrincipal, alice.getId(), true));
        assertThrows(IllegalArgumentException.class,
                () -> presenceService.viewConversation("bob-tab", bobPrincipal, null, true));
        assertFalse(presenceService.isViewingConversation(bob.getId(), alice.getId()));
    }
}
