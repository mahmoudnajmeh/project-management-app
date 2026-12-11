package com.example.project_management_app.service;

import com.example.project_management_app.controller.CalendarEventController;
import com.example.project_management_app.controller.GlobalExceptionHandler;
import com.example.project_management_app.dto.CalendarEventDto;
import com.example.project_management_app.entity.CalendarEvent;
import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.CalendarEventRepository;
import com.example.project_management_app.repository.ProjectRepository;
import com.example.project_management_app.repository.TeamRepository;
import com.example.project_management_app.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@ContextConfiguration(classes = CalendarActivityIntegrationTest.JpaConfiguration.class)
@Import({CalendarEventServiceImpl.class, ProjectAssigneeService.class, UserService.class, NotificationService.class})
class CalendarAuthorizationIntegrationTest {
    @Autowired private CalendarEventService calendarService;
    @Autowired private CalendarEventRepository events;
    @Autowired private ProjectRepository projects;
    @Autowired private TeamRepository teams;
    @Autowired private UserRepository users;
    @MockBean private AccountService accountService;
    @MockBean private EmailService emailService;
    @MockBean private SimpMessagingTemplate messagingTemplate;

    private User creator;
    private User member;
    private User teamOwner;
    private User projectOwner;
    private User outsider;
    private Project project;
    private Project foreignProject;
    private CalendarEvent shared;
    private CalendarEvent personal;
    private CalendarEvent foreign;
    private final LocalDateTime date = LocalDateTime.of(2026, 12, 10, 12, 0);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        creator = user("creator");
        member = user("member");
        teamOwner = user("team-owner");
        projectOwner = user("project-owner");
        outsider = user("outsider");
        Team team = new Team("Team", "Team", teamOwner);
        team.setMembers(new ArrayList<>(List.of(creator, member)));
        teams.saveAndFlush(team);
        project = projects.saveAndFlush(new Project("Shared project", "Project", projectOwner, team));
        foreignProject = projects.saveAndFlush(new Project("Foreign project", "Project", outsider, null));
        shared = event("Shared", creator, project.getId());
        personal = event("Personal", creator, null);
        foreign = event("Foreign", outsider, foreignProject.getId());
        CalendarEventController controller = new CalendarEventController();
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "calendarEventService", calendarService);
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        when(accountService.getCurrentUser()).thenReturn(creator);
    }

    @ParameterizedTest
    @ValueSource(strings = {"creator", "member", "team-owner", "project-owner"})
    void projectParticipantsCanReadSharedEventsThroughEveryServiceView(String role) {
        User reader = switch (role) {
            case "creator" -> creator;
            case "member" -> member;
            case "team-owner" -> teamOwner;
            default -> projectOwner;
        };
        when(accountService.getCurrentUser()).thenReturn(reader);
        assertEquals(shared.getId(), calendarService.getEventById(shared.getId()).getId());
        assertEquals(List.of(shared), calendarService.getProjectEvents(project.getId()));
        for (List<CalendarEvent> visible : List.of(calendarService.getAllEvents(), calendarService.getUserEvents(),
                calendarService.getEventsBetween(date, date), calendarService.getEventsByType("meeting"))) {
            assertTrue(visible.contains(shared));
            assertFalse(visible.contains(foreign));
            assertEquals(role.equals("creator"), visible.contains(personal));
            assertEquals(visible.size(), visible.stream().map(CalendarEvent::getId).distinct().count());
        }
    }

    @Test
    void outsidersCannotReadAnotherProjectsEvents() {
        when(accountService.getCurrentUser()).thenReturn(outsider);
        assertThrows(AccessDeniedException.class, () -> calendarService.getEventById(shared.getId()));
        assertThrows(AccessDeniedException.class, () -> calendarService.getProjectEvents(project.getId()));
        for (List<CalendarEvent> visible : List.of(calendarService.getAllEvents(), calendarService.getUserEvents(),
                calendarService.getEventsBetween(date, date), calendarService.getEventsByType("meeting"))) {
            assertEquals(List.of(foreign), visible);
        }
    }

    @Test
    void personalEventsRemainPrivateEvenFromTeammates() {
        assertEquals(personal, calendarService.getEventById(personal.getId()));
        when(accountService.getCurrentUser()).thenReturn(member);
        assertThrows(AccessDeniedException.class, () -> calendarService.getEventById(personal.getId()));
    }

    @Test
    void teamReadAccessDoesNotGrantMutationPermission() {
        when(accountService.getCurrentUser()).thenReturn(member);
        assertThrows(AccessDeniedException.class, () -> calendarService.updateEvent(shared.getId(), input(project.getId())));
        assertThrows(AccessDeniedException.class, () -> calendarService.deleteEvent(shared.getId()));
        assertEquals("Shared", events.findById(shared.getId()).orElseThrow().getTitle());
    }

    @Test
    void outsidersCannotCreateEventsLinkedToAnUnauthorizedProject() {
        when(accountService.getCurrentUser()).thenReturn(outsider);
        long count = events.count();
        assertThrows(AccessDeniedException.class, () -> calendarService.createEvent(input(project.getId())));
        assertEquals(count, events.count());
    }

    @Test
    void creatorsCannotMoveEventsIntoUnauthorizedProjects() {
        assertThrows(AccessDeniedException.class,
                () -> calendarService.updateEvent(shared.getId(), input(foreignProject.getId())));
        assertEquals(project.getId(), events.findById(shared.getId()).orElseThrow().getProjectId());
    }

    @Test
    void assignmentsMustBelongToTheSelectedProject() {
        CalendarEventDto invalid = input(project.getId());
        invalid.setAssignedUserId(outsider.getId());
        assertThrows(AccessDeniedException.class, () -> calendarService.createEvent(invalid));
        assertThrows(AccessDeniedException.class, () -> calendarService.updateEvent(shared.getId(), invalid));
        assertNull(events.findById(shared.getId()).orElseThrow().getAssignedUserId());
    }

    @Test
    void validProjectAssignmentsAndCreatorMutationsStillWork() {
        CalendarEventDto input = input(project.getId());
        input.setAssignedUserId(member.getId());
        CalendarEvent created = calendarService.createEvent(input);
        assertEquals(member.getId(), created.getAssignedUserId());
        input.setTitle("Updated");
        assertEquals("Updated", calendarService.updateEvent(created.getId(), input).getTitle());
        calendarService.deleteEvent(created.getId());
        assertFalse(events.existsById(created.getId()));
    }

    @Test
    void standaloneAssignmentsCannotExposePersonalEventsToOtherUsers() {
        CalendarEventDto input = input(null);
        input.setAssignedUserId(outsider.getId());
        assertThrows(AccessDeniedException.class, () -> calendarService.createEvent(input));
        input.setAssignedUserId(creator.getId());
        assertEquals(creator.getId(), calendarService.createEvent(input).getAssignedUserId());
    }

    @Test
    void teamRangeQueriesIncludeTheEndDateBoundaryAndTypeFiltersRemainScoped() {
        shared.setEventDate(date.minusDays(1));
        shared.setEndDate(date);
        shared.setType("custom");
        events.saveAndFlush(shared);
        when(accountService.getCurrentUser()).thenReturn(member);
        assertEquals(List.of(shared), calendarService.getEventsBetween(date, date));
        assertEquals(List.of(shared), calendarService.getEventsByType("custom"));
        assertTrue(calendarService.getEventsByType("meeting").isEmpty());
    }

    @Test
    void removedTeamMembersLoseSharedCalendarAccess() {
        Team team = project.getTeam();
        team.getMembers().remove(member);
        teams.saveAndFlush(team);
        when(accountService.getCurrentUser()).thenReturn(member);
        assertThrows(AccessDeniedException.class, () -> calendarService.getEventById(shared.getId()));
        assertTrue(calendarService.getAllEvents().isEmpty());
    }

    @Test
    void unauthorizedCalendarRequestsReturnForbidden() throws Exception {
        when(accountService.getCurrentUser()).thenReturn(outsider);
        mvc.perform(get("/api/calendar/{id}", shared.getId())).andExpect(status().isForbidden());
        mvc.perform(get("/api/calendar/project/{id}", project.getId())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/calendar/{id}", shared.getId())).andExpect(status().isForbidden());
        mvc.perform(put("/api/calendar/{id}", shared.getId()).contentType("application/json").content("{\"title\":\"Forbidden\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void authenticatedCalendarListsDoNotExposeOtherUsersEvents() throws Exception {
        when(accountService.getCurrentUser()).thenReturn(member);
        for (String path : List.of("/api/calendar", "/api/calendar/my-events", "/api/calendar/type/meeting",
                "/api/calendar/project/" + project.getId(), "/api/calendar/month/2026/12",
                "/api/calendar/range?start=2026-12-10T12:00:00&end=2026-12-10T12:00:00")) {
            mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(shared.getId()));
        }
    }

    private User user(String name) {
        return users.saveAndFlush(new User(name, name + "@example.com", "password", name, "User", User.Role.ROLE_USER));
    }

    private CalendarEvent event(String title, User author, Long projectId) {
        CalendarEvent event = new CalendarEvent();
        event.setTitle(title);
        event.setType("meeting");
        event.setEventDate(date);
        event.setCreator(author);
        event.setProjectId(projectId);
        return events.saveAndFlush(event);
    }

    private CalendarEventDto input(Long projectId) {
        CalendarEventDto input = new CalendarEventDto();
        input.setTitle("New event");
        input.setType("meeting");
        input.setProjectId(projectId);
        input.setEventDate(date.toString());
        return input;
    }
}
