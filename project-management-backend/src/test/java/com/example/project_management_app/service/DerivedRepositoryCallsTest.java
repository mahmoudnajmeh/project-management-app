package com.example.project_management_app.service;

import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.CalendarEventRepository;
import com.example.project_management_app.repository.MessageRepository;
import com.example.project_management_app.repository.TeamRepository;
import com.example.project_management_app.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies that services repeat the same participants and creator bounds in the
 * independent OR branches required by derived repository query methods.
 */
@ExtendWith(MockitoExtension.class)
class DerivedRepositoryCallsTest {

    @Mock private AccountService accountService;
    @Mock private CalendarEventRepository calendarEventRepository;
    @Mock private TeamRepository teamRepository;
    @Mock private ProjectRepository projectRepository;
    @Mock private ProjectAssigneeService projectAssigneeService;
    @Mock private MessageRepository messageRepository;
    @InjectMocks private CalendarEventServiceImpl calendarService;
    @InjectMocks private ChatService chatService;

    private User user;

    @BeforeEach
    void createUser() {
        user = new User();
        user.setId(7L);
    }

    @Test
    void calendarRangePassesTheSameCreatorAndBoundsToBothBranches() {
        when(accountService.getCurrentUser()).thenReturn(user);
        LocalDateTime start = LocalDateTime.of(2026, 11, 19, 10, 0);
        LocalDateTime end = start.plusHours(2);
        calendarService.getEventsBetween(start, end);
        verify(calendarEventRepository)
                .findByCreator_IdAndCreatorIsNotNullAndEventDateBetweenOrCreator_IdAndCreatorIsNotNullAndEndDateBetween(
                        user.getId(), start, end, user.getId(), start, end);
    }

    @Test
    void projectLookupChecksMembershipBeforeLoadingSharedEvents() {
        calendarService.getProjectEvents(11L);
        verify(projectAssigneeService).getEligibleUsers(11L);
        verify(calendarEventRepository).findByProjectIdAndProjectIdIsNotNull(11L);
    }

    @Test
    void chatLookupPassesBothDirectionsInTheSameOrderedQuery() {
        chatService.getConversation(7L, 11L);
        verify(messageRepository).findBySender_IdAndReceiver_IdOrSender_IdAndReceiver_IdOrderByTimestampAsc(7L, 11L, 11L, 7L);
    }

    @Test
    void unreadCountsKeepReceiverAndSenderArgumentOrder() {
        chatService.getUnreadCount(7L);
        chatService.getUnreadCountFromUser(7L, 11L);
        verify(messageRepository).countByReceiver_IdAndReadFalse(7L);
        verify(messageRepository).countByReceiver_IdAndSender_IdAndReadFalse(7L, 11L);
    }
}
