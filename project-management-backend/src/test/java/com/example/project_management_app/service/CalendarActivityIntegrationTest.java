package com.example.project_management_app.service;

import com.example.project_management_app.controller.ActivityController;
import com.example.project_management_app.dto.ActivityResponseDto;
import com.example.project_management_app.dto.CalendarEventDto;
import com.example.project_management_app.entity.*;
import com.example.project_management_app.repository.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@ContextConfiguration(classes = CalendarActivityIntegrationTest.JpaConfiguration.class)
@Import({CalendarEventServiceImpl.class, NotificationService.class, UserService.class, ActivityController.class,
        ProjectAssigneeService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CalendarActivityIntegrationTest {
    @Configuration
    @EntityScan(basePackageClasses = User.class)
    @EnableJpaRepositories(basePackageClasses = UserRepository.class)
    static class JpaConfiguration {}

    @Autowired private CalendarEventService calendarService;
    @Autowired private CalendarActivityRepository activities;
    @Autowired private CalendarEventRepository events;
    @Autowired private NotificationRepository notifications;
    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private ActivityController controller;
    @Autowired private NotificationService notificationService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EntityManager entityManager;
    @MockBean private AccountService accountService;
    @MockBean private EmailService emailService;
    @MockBean private ProjectService projectService;
    @MockBean private TaskService taskService;
    @MockBean private SimpMessagingTemplate messagingTemplate;

    private User actor;
    private TransactionTemplate transaction;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            notifications.deleteAll();
            activities.deleteAll();
            events.deleteAll();
            teams.deleteAll();
            users.deleteAll();
        });
        actor = user("actor", "Ada", "Lovelace");
        when(accountService.getCurrentUser()).thenReturn(actor);
        when(projectService.getProjectsByUser()).thenReturn(List.of());
        when(taskService.getTasksByUser()).thenReturn(List.of());
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"meeting", "custom"})
    void soloHistorySurvivesRefreshAndDeletionWithMutationSnapshots(String type) throws Exception {
        LocalDateTime scheduled = LocalDateTime.now().plusMonths(2);
        CalendarEventDto input = input(type, "Original title");
        input.setEventDate(scheduled.toString());
        LocalDateTime before = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        CalendarEvent created = calendarService.createEvent(input);
        calendarService.updateEvent(created.getId(), input(type, "Revised title"));
        calendarService.deleteEvent(created.getId());
        LocalDateTime after = LocalDateTime.now().plusNanos(1000).truncatedTo(java.time.temporal.ChronoUnit.MICROS);

        transaction.executeWithoutResult(status -> entityManager.clear());
        assertFalse(events.existsById(created.getId()));
        List<CalendarActivity> history = activities.findByActorIdOrderByCreatedAtDesc(actor.getId());
        assertEquals(3, history.size());
        assertEquals(List.of(CalendarActivity.Operation.DELETED, CalendarActivity.Operation.UPDATED,
                CalendarActivity.Operation.CREATED), history.stream().map(CalendarActivity::getOperation).toList());
        assertEquals(List.of("Revised title", "Revised title", "Original title"),
                history.stream().map(CalendarActivity::getTitle).toList());
        for (CalendarActivity row : history) {
            assertEquals(actor.getId(), row.getActorId());
            assertEquals("Ada", row.getActorFirstName());
            assertEquals("Lovelace", row.getActorLastName());
            assertEquals(created.getId(), row.getCalendarEventId());
            assertEquals(type, row.getEventType());
            assertFalse(row.getCreatedAt().isBefore(before));
            assertFalse(row.getCreatedAt().isAfter(after));
            assertNotEquals(scheduled, row.getCreatedAt());
            ActivityResponseDto fallback = new ActivityResponseDto(row, null);
            assertEquals("Ada Lovelace", fallback.getUser().getName());
            assertEquals(actor.getId(), fallback.getUser().getId());
            assertEquals(row.getCreatedAt(), fallback.getCreatedAt());
            assertEquals(created.getId(), fallback.getEntity().getId());
            assertEquals("CALENDAR_EVENT", fallback.getEntity().getType());
        }
        assertEquals(0, notifications.count());
        verifyNoInteractions(messagingTemplate);
        String prefix = prefix(type);
        for (int refresh = 0; refresh < 2; refresh++) {
            mvc.perform(get("/api/activity/recent"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(3))
                    .andExpect(jsonPath("$[0].type").value(prefix + "DELETED"))
                    .andExpect(jsonPath("$[0].content").value("Revised title"))
                    .andExpect(jsonPath("$[1].type").value(prefix + "UPDATED"))
                    .andExpect(jsonPath("$[2].type").value(prefix + "CREATED"))
                    .andExpect(jsonPath("$[2].user.name").value("Ada Lovelace"));
        }
        mvc.perform(get("/api/activity/recent/limit/2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        User outsider = user("outsider", "Other", "Actor");
        when(accountService.getCurrentUser()).thenReturn(outsider);
        mvc.perform(get("/api/activity/recent"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"meeting", "custom"})
    void recipientsKeepNotificationsAndGetOneSnapshotPerMutation(String type) throws Exception {
        User recipient = user("recipient", "Grace", "Hopper");
        User secondRecipient = user("second", "Katherine", "Johnson");
        User outsider = user("outsider", "Other", "User");
        team("First", actor, recipient);
        team("Second", actor, recipient, secondRecipient);

        CalendarEvent event = calendarService.createEvent(input(type, "Planning"));
        calendarService.updateEvent(event.getId(), input(type, "Updated planning"));
        calendarService.deleteEvent(event.getId());

        assertEquals(3, activities.count());
        assertEquals(6, notifications.count());
        assertTrue(notifications.findByUserOrderByCreatedAtDesc(actor).isEmpty());
        assertTrue(notifications.findByUserOrderByCreatedAtDesc(outsider).isEmpty());
        for (User target : List.of(recipient, secondRecipient)) {
            List<Notification> delivered = notifications.findByUserOrderByCreatedAtDesc(target);
            assertEquals(3, delivered.size());
            assertEquals(3L, notifications.countByUserAndReadFalse(target));
            assertEquals(List.of("CALENDAR_EVENT_DELETED", "CALENDAR_EVENT_UPDATED", "CALENDAR_EVENT_CREATED"),
                    delivered.stream().map(Notification::getType).toList());
            for (Notification notification : delivered) {
                assertEquals(actor.getId(), notification.getSenderId());
                assertEquals("Ada Lovelace", notification.getSenderName());
                assertEquals(type, notification.getCalendarEventType());
                assertEquals(event.getId(), notification.getEntityId());
                String operation = notification.getType().substring("CALENDAR_EVENT_".length());
                String title = operation.equals("CREATED") ? "Planning" : "Updated planning";
                assertEquals(title, notification.getCalendarEventTitle());
                assertEquals("Ada " + operation.toLowerCase(java.util.Locale.ROOT) + " calendar event: " + title,
                        notification.getContent());
                ActivityResponseDto dto = new ActivityResponseDto(notification, actor);
                assertEquals(prefix(type) + operation, dto.getType());
                assertEquals(operation.toLowerCase(java.util.Locale.ROOT)
                        + (type.equals("meeting") ? " meeting" : " custom event"), dto.getAction());
                assertEquals(title, dto.getContent());
                assertEquals(notification.getCreatedAt(), dto.getCreatedAt());
                assertEquals("CALENDAR_EVENT", dto.getEntity().getType());
            }
            verify(messagingTemplate, times(6)).convertAndSendToUser(eq(target.getId().toString()),
                    eq("/queue/notifications"), any(Object.class));
        }
        verify(messagingTemplate, times(6)).convertAndSendToUser(anyString(), eq("/queue/notifications"),
                argThat((Object payload) -> payload instanceof Map<?, ?> map
                        && "UNREAD_COUNT_UPDATE".equals(map.get("type"))));

        mvc.perform(get("/api/activity/recent"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        when(accountService.getCurrentUser()).thenReturn(recipient);
        for (int refresh = 0; refresh < 2; refresh++) {
            mvc.perform(get("/api/activity/recent"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(3))
                    .andExpect(jsonPath("$[0].type").value(prefix(type) + "DELETED"))
                    .andExpect(jsonPath("$[0].content").value("Updated planning"))
                    .andExpect(jsonPath("$[0].user.name").value("Ada Lovelace"));
        }
    }

    @ParameterizedTest
    @CsvSource({"meeting,CREATED", "meeting,UPDATED", "meeting,DELETED",
            "custom,CREATED", "custom,UPDATED", "custom,DELETED"})
    void outerRollbackRevertsEventHistoryAndNotifications(String type, String operation) {
        User recipient = user("recipient", "Grace", "Hopper");
        team("Team", actor, recipient);
        CalendarEvent existing = operation.equals("CREATED") ? null : calendarService.createEvent(input(type, "Before"));
        long activityCount = activities.count();
        long notificationCount = notifications.count();
        long eventCount = events.count();
        AtomicReference<Long> eventId = new AtomicReference<>();
        transaction.executeWithoutResult(status -> {
            eventId.set(mutate(type, operation, existing));
            entityManager.flush();
            status.setRollbackOnly();
        });
        assertRollback(existing, eventId.get(), activityCount, notificationCount, eventCount);
    }

    @ParameterizedTest
    @CsvSource({"meeting,CREATED", "meeting,UPDATED", "meeting,DELETED",
            "custom,CREATED", "custom,UPDATED", "custom,DELETED"})
    void failureAfterSnapshotSaveRollsBackTheEntireMutation(String type, String operation) {
        User recipient = user("recipient", "Grace", "Hopper");
        team("Team", actor, recipient);
        CalendarEvent existing = operation.equals("CREATED") ? null : calendarService.createEvent(input(type, "Before"));
        long activityCount = activities.count();
        long notificationCount = notifications.count();
        long eventCount = events.count();
        doThrow(new IllegalStateException("Delivery failure")).when(messagingTemplate)
                .convertAndSendToUser(anyString(), anyString(), any(Object.class));
        assertThrows(IllegalStateException.class, () -> mutate(type, operation, existing));
        assertRollback(existing, null, activityCount, notificationCount, eventCount);
    }

    @ParameterizedTest
    @ValueSource(strings = {"meeting", "custom"})
    void unauthorizedAndInvalidMutationsDoNotCreateHistory(String type) {
        CalendarEvent event = calendarService.createEvent(input(type, "Owned"));
        User other = user("other", "Other", "Actor");
        when(accountService.getCurrentUser()).thenReturn(other);
        assertThrows(RuntimeException.class, () -> calendarService.updateEvent(event.getId(), input(type, "Forbidden")));
        assertThrows(RuntimeException.class, () -> calendarService.deleteEvent(event.getId()));
        assertThrows(RuntimeException.class, () -> calendarService.createEvent(input(type, "")));
        assertEquals(1, activities.count());
        assertTrue(activities.findByActorIdOrderByCreatedAtDesc(other.getId()).isEmpty());
        assertEquals("Owned", events.findById(event.getId()).orElseThrow().getTitle());
        assertEquals(0, notifications.count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"project", "task"})
    void otherCalendarEventTypesDoNotCreateActorHistory(String type) {
        User recipient = user("recipient", "Grace", "Hopper");
        team("Team", actor, recipient);
        CalendarEvent event = calendarService.createEvent(input(type, "Other"));
        calendarService.updateEvent(event.getId(), input(type, "Updated"));
        calendarService.deleteEvent(event.getId());
        assertEquals(0, activities.count());
        assertEquals(3, notifications.count());
        assertEquals("CALENDAR_EVENT_DELETED", notifications.findByUserOrderByCreatedAtDesc(recipient).getFirst().getType());
    }

    @Test
    void projectTaskAndLegacyNotificationHistoryRemainsAlongsideCalendarHistory() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Project project = new Project();
        project.setId(501L);
        project.setName("Existing project");
        project.setCreatedBy(actor);
        project.setCreatedAt(now.minusDays(2));
        project.setUpdatedAt(now.minusDays(1));
        Task task = new Task();
        task.setId(502L);
        task.setTitle("Existing task");
        task.setAssignedUser(actor);
        task.setCreatedAt(now.minusDays(2));
        task.setUpdatedAt(now.minusHours(1));
        task.setStatus(Task.TaskStatus.DONE);
        when(projectService.getProjectsByUser()).thenReturn(List.of(project));
        when(taskService.getTasksByUser()).thenReturn(List.of(task));
        CalendarEvent event = calendarService.createEvent(input("meeting", "Meeting"));
        Notification legacy = notificationService.createNotification(actor, "Original legacy content",
                "CALENDAR_EVENT_UPDATED", event.getId(), "CALENDAR_EVENT", 999L, "Deleted Sender");
        assertNull(legacy.getCalendarEventType());
        assertNull(legacy.getCalendarEventTitle());
        ActivityResponseDto legacyDto = new ActivityResponseDto(legacy, null);
        assertEquals("CALENDAR_EVENT_UPDATED", legacyDto.getType());
        assertEquals("performed action", legacyDto.getAction());
        assertEquals("Original legacy content", legacyDto.getContent());
        List<ActivityResponseDto> feed = controller.getRecentActivity().getBody();
        assertNotNull(feed);
        assertEquals(List.of("CALENDAR_EVENT_UPDATED", "MEETING_CREATED", "TASK_COMPLETED", "PROJECT_UPDATED"),
                feed.stream().map(ActivityResponseDto::getType).toList());
        mvc.perform(get("/api/activity/recent/limit/3"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
    }

    private Long mutate(String type, String operation, CalendarEvent existing) {
        return switch (operation) {
            case "CREATED" -> calendarService.createEvent(input(type, "After")).getId();
            case "UPDATED" -> calendarService.updateEvent(existing.getId(), input(type, "After")).getId();
            case "DELETED" -> {
                calendarService.deleteEvent(existing.getId());
                yield existing.getId();
            }
            default -> throw new IllegalArgumentException(operation);
        };
    }

    private void assertRollback(CalendarEvent existing, Long newId, long historyCount, long notificationCount, long eventCount) {
        assertEquals(historyCount, activities.count());
        assertEquals(notificationCount, notifications.count());
        assertEquals(eventCount, events.count());
        if (existing != null) {
            assertEquals("Before", events.findById(existing.getId()).orElseThrow().getTitle());
        } else if (newId != null) {
            assertFalse(events.existsById(newId));
        }
    }

    private User user(String name, String firstName, String lastName) {
        return users.saveAndFlush(new User(name, name + "@example.com", "password", firstName, lastName, User.Role.ROLE_USER));
    }

    private void team(String name, User... members) {
        Team team = new Team(name, "Team", actor);
        team.setMembers(List.of(members));
        teams.saveAndFlush(team);
    }

    private CalendarEventDto input(String type, String title) {
        CalendarEventDto dto = new CalendarEventDto();
        dto.setType(type);
        dto.setTitle(title);
        dto.setPriority("MEDIUM");
        return dto;
    }

    private String prefix(String type) {
        return type.equals("meeting") ? "MEETING_" : "CUSTOM_EVENT_";
    }
}
